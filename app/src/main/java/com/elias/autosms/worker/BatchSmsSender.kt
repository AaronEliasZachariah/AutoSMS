package com.elias.autosms.worker

import com.elias.autosms.data.Recipient
import java.util.ArrayDeque
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Outcome category for finalizing the multi-recipient send progress notification. */
enum class SendProgressOutcome {
    ALL_SENT,
    PARTIAL_FAILED,
    PARTIAL_NO_FAILURES,
    CANCEL_ONLY
}

/** Outcome of a batched multi-recipient SMS handoff + callback wait. */
data class BatchSendResult(
        val sent: List<Recipient>,
        val failed: List<Recipient>,
        val unsent: List<Recipient>,
        val timedOut: List<Recipient>,
        val failureCodes: Map<String, Set<Int>> = emptyMap()
)

/**
 * Pure Kotlin batch sender used by [SmsSendRunner] for both group and multi-recipient schedules.
 *
 * Phase 1 hands every recipient's message to the radio paced under Android's per-app SMS rate
 * limit (~25 parts per 65s rolling window, staying safely under the 30/min limit) and persists
 * progress immediately after each handoff so process death never causes duplicates.
 * Phase 2 awaits all SENT callbacks together under one overall timeout instead of blocking per
 * recipient. Recipients whose SENT callback timed out are reported in [BatchSendResult.timedOut]
 * and never in [BatchSendResult.sent].
 */
object BatchSmsSender {
    /** Brief carrier-friendly spacing between handing consecutive recipients to SmsManager. */
    const val DEFAULT_DISPATCH_DELAY_MS = 350L
    /** Single overall timeout while waiting for all handed-off SENT callbacks. */
    const val DEFAULT_OVERALL_TIMEOUT_MS = 30_000L
    /** Keep total dispatched SMS parts safely under Android's ~30/min SmsUsageMonitor limit. */
    const val DEFAULT_MAX_PARTS_PER_WINDOW = 25
    const val DEFAULT_RATE_LIMIT_WINDOW_MS = 65_000L
    /** Mirrors [android.app.Activity.RESULT_OK] without pulling Android framework classes in. */
    const val RESULT_OK = -1
    /** Mirrors [android.telephony.SmsManager.RESULT_ERROR_LIMIT_EXCEEDED]. */
    const val RESULT_ERROR_LIMIT_EXCEEDED = 5

    /** Estimates total wall-clock milliseconds to pace [totalParts] across [recipientCount]. */
    fun estimateDurationMs(
            totalParts: Int,
            recipientCount: Int,
            maxPartsPerWindow: Int = DEFAULT_MAX_PARTS_PER_WINDOW,
            windowMs: Long = DEFAULT_RATE_LIMIT_WINDOW_MS,
            dispatchDelayMs: Long = DEFAULT_DISPATCH_DELAY_MS
    ): Long {
        if (recipientCount <= 0 || totalParts <= 0) return 0L
        val safeMax = maxPartsPerWindow.coerceAtLeast(1)
        val extraWindows = ((totalParts - 1) / safeMax).toLong()
        val spacingMs = (recipientCount - 1).coerceAtLeast(0).toLong() * dispatchDelayMs.coerceAtLeast(0L)
        return extraWindows * windowMs.coerceAtLeast(0L) + spacingMs
    }

    /**
     * Estimates send duration in whole minutes for the progress notification.
     * Returns 0 when the batch fits in a single rate-limit window.
     */
    fun estimateDurationMinutes(
            totalParts: Int,
            recipientCount: Int,
            maxPartsPerWindow: Int = DEFAULT_MAX_PARTS_PER_WINDOW,
            windowMs: Long = DEFAULT_RATE_LIMIT_WINDOW_MS,
            dispatchDelayMs: Long = DEFAULT_DISPATCH_DELAY_MS
    ): Int {
        if (totalParts <= maxPartsPerWindow.coerceAtLeast(1)) return 0
        val totalMs = estimateDurationMs(totalParts, recipientCount, maxPartsPerWindow, windowMs, dispatchDelayMs)
        return ((totalMs + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
    }

    /**
     * Splits [pending] into a leading chunk whose total parts fit within [maxParts] and the
     * remaining recipients. Always takes at least the first recipient so a single oversized
     * message can still make progress.
     */
    fun selectChunk(
            pending: List<Recipient>,
            partsFor: (Recipient) -> Int,
            maxParts: Int = DEFAULT_MAX_PARTS_PER_WINDOW
    ): Pair<List<Recipient>, List<Recipient>> {
        if (pending.isEmpty()) return emptyList<Recipient>() to emptyList()
        val safeMax = maxParts.coerceAtLeast(1)
        val chunk = ArrayList<Recipient>()
        var usedParts = 0
        for (recipient in pending) {
            val parts = partsFor(recipient).coerceAtLeast(1)
            if (chunk.isNotEmpty() && usedParts + parts > safeMax) break
            chunk += recipient
            usedParts += parts
        }
        return chunk to pending.drop(chunk.size)
    }

    /** Classifies the final send state for the multi-recipient progress/completion notice. */
    fun classifySendOutcome(sentCount: Int, failedCount: Int, totalCount: Int): SendProgressOutcome =
            when {
                failedCount > 0 -> SendProgressOutcome.PARTIAL_FAILED
                sentCount == 0 -> SendProgressOutcome.CANCEL_ONLY
                sentCount >= totalCount -> SendProgressOutcome.ALL_SENT
                else -> SendProgressOutcome.PARTIAL_NO_FAILURES
            }

    private class Tracker(val index: Int, val recipient: Recipient) {
        val results = LinkedHashMap<Int, Int>()
        var expectedParts: Int = 0
        var handedOff: Boolean = false
    }

    suspend fun sendBatch(
            pending: List<Recipient>,
            messageFor: (Recipient) -> String,
            markSent: (number: String, sent: Boolean) -> Unit,
            sendToRadio: (
                    recipientIndex: Int,
                    recipient: Recipient,
                    message: String,
                    onPartResult: (partIndex: Int, resultCode: Int) -> Unit
            ) -> Int,
            cleanupRecipient: (recipientIndex: Int) -> Unit = {},
            dispatchDelayMs: Long = DEFAULT_DISPATCH_DELAY_MS,
            overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
            onHandoffProgress: (handedOffCount: Int, pendingTotal: Int) -> Unit = { _, _ -> },
            onLog: (String) -> Unit = {},
            estimateParts: (Recipient, String) -> Int = { _, _ -> 1 },
            maxPartsPerWindow: Int = DEFAULT_MAX_PARTS_PER_WINDOW,
            rateLimitWindowMs: Long = DEFAULT_RATE_LIMIT_WINDOW_MS,
            clockMs: () -> Long = { System.currentTimeMillis() },
            sleepMs: suspend (Long) -> Unit = { delay(it) },
            acquireRateLimit: (suspend (parts: Int) -> Boolean)? = null
    ): BatchSendResult {
        if (pending.isEmpty()) {
            return BatchSendResult(emptyList(), emptyList(), emptyList(), emptyList())
        }

        val lock = Any()
        val trackers = ArrayList<Tracker>(pending.size)
        val attemptedIndices = ArrayList<Int>(pending.size)
        val failed = mutableListOf<Recipient>()
        val unsent = mutableListOf<Recipient>()
        val failureCodes = LinkedHashMap<String, Set<Int>>()
        val allDone = CompletableDeferred<Unit>()
        var handoffFinished = false
        var handedOffCount = 0
        var limitExceeded = false
        val windowHistory = ArrayDeque<Pair<Long, Int>>()
        var usedPartsInWindow = 0
        val safeMaxParts = maxPartsPerWindow.coerceAtLeast(1)

        fun allTrackersCompleteLocked(): Boolean =
                trackers.all { !it.handedOff || it.results.size >= it.expectedParts }

        fun abortForRateLimit(startIndex: Int) {
            val remaining = pending.drop(startIndex)
            onLog(
                    "Rate limit exceeded (code $RESULT_ERROR_LIMIT_EXCEEDED); " +
                            "stopping dispatch for remaining ${remaining.size} recipient(s)"
            )
            for (r in remaining) {
                failed += r
                failureCodes[r.number] = setOf(RESULT_ERROR_LIMIT_EXCEEDED)
            }
        }

        try {
            // Phase 1: hand recipients to the radio, paced under the rolling part limit.
            for ((index, recipient) in pending.withIndex()) {
                if (synchronized(lock) { limitExceeded }) {
                    abortForRateLimit(index)
                    break
                }

                val message = messageFor(recipient)
                val estimatedParts = estimateParts(recipient, message).coerceAtLeast(1)
                var waitedForRateLimit = false

                if (acquireRateLimit != null) {
                    waitedForRateLimit = acquireRateLimit(estimatedParts)
                    if (synchronized(lock) { limitExceeded }) {
                        abortForRateLimit(index)
                        break
                    }
                } else if (rateLimitWindowMs > 0L) {
                    while (true) {
                        val now = clockMs()
                        while (windowHistory.isNotEmpty() && now - windowHistory.first().first >= rateLimitWindowMs) {
                            usedPartsInWindow -= windowHistory.removeFirst().second
                        }
                        if (usedPartsInWindow > 0 && usedPartsInWindow + estimatedParts > safeMaxParts) {
                            val waitMs = (windowHistory.first().first + rateLimitWindowMs - now).coerceAtLeast(1L)
                            onLog("Pacing batch: waiting ${waitMs}ms to stay under $safeMaxParts parts/${rateLimitWindowMs}ms")
                            waitedForRateLimit = true
                            sleepMs(waitMs)
                            if (synchronized(lock) { limitExceeded }) break
                        } else {
                            break
                        }
                    }
                    if (synchronized(lock) { limitExceeded }) {
                        abortForRateLimit(index)
                        break
                    }
                }

                if (!waitedForRateLimit && index > 0 && dispatchDelayMs > 0L) {
                    sleepMs(dispatchDelayMs)
                    if (synchronized(lock) { limitExceeded }) {
                        abortForRateLimit(index)
                        break
                    }
                }

                coroutineContext.ensureActive()
                val tracker = Tracker(index, recipient)
                synchronized(lock) { trackers += tracker }
                attemptedIndices += index

                val partCount = try {
                    sendToRadio(index, recipient, message) { partIndex, resultCode ->
                        synchronized(lock) {
                            tracker.results[partIndex] = resultCode
                            if (resultCode == RESULT_ERROR_LIMIT_EXCEEDED) {
                                limitExceeded = true
                            }
                            if (handoffFinished && allTrackersCompleteLocked()) {
                                allDone.complete(Unit)
                            }
                        }
                    }
                } catch (e: SecurityException) {
                    onLog("Recipient[$index] hit SecurityException; falling back for remaining ${pending.size - index}")
                    unsent += pending.drop(index)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onLog("Recipient[$index] handoff failed: ${e.javaClass.simpleName}: ${e.message}")
                    failed += recipient
                    continue
                }

                val actualParts = partCount.coerceAtLeast(1)
                synchronized(lock) {
                    tracker.expectedParts = actualParts
                    tracker.handedOff = true
                }
                if (acquireRateLimit == null && rateLimitWindowMs > 0L) {
                    windowHistory.addLast(clockMs() to actualParts)
                    usedPartsInWindow += actualParts
                }
                // Record as handed off immediately so a crash/kill never duplicates.
                markSent(recipient.number, true)
                handedOffCount++
                onHandoffProgress(handedOffCount, pending.size)
                onLog("Recipient[$index] handed off ($actualParts part(s))")
            }

            val handedOffTrackers = synchronized(lock) {
                handoffFinished = true
                if (allTrackersCompleteLocked()) allDone.complete(Unit)
                trackers.filter { it.handedOff }
            }

            // Phase 2: await all SENT callbacks together under a single overall timeout.
            if (handedOffTrackers.isNotEmpty()) {
                val completedAll = withTimeoutOrNull(overallTimeoutMs) { allDone.await() } != null
                if (!completedAll) {
                    onLog("Overall SENT callback timeout (${overallTimeoutMs}ms) reached for batch of ${handedOffTrackers.size}")
                }
            }

            val sent = mutableListOf<Recipient>()
            val timedOut = mutableListOf<Recipient>()

            for (tracker in handedOffTrackers) {
                val (expected, snapshot) = synchronized(lock) {
                    tracker.expectedParts to LinkedHashMap(tracker.results)
                }
                val hasError = snapshot.values.any { it != RESULT_OK }
                when {
                    // A partial multipart result is ambiguous. Never resend a part
                    // already accepted by the carrier, or one with no callback.
                    hasError && (snapshot.size < expected || RESULT_OK in snapshot.values) -> {
                        timedOut += tracker.recipient
                        onLog("Recipient[${tracker.index}] mixed or incomplete part results; not retrying")
                    }
                    hasError -> {
                        val errorCodes = snapshot.values.filter { it != RESULT_OK }.toSet()
                        if (errorCodes.isNotEmpty()) {
                            failureCodes[tracker.recipient.number] = errorCodes
                        }
                        markSent(tracker.recipient.number, false)
                        failed += tracker.recipient
                        onLog("Recipient[${tracker.index}] failed: resultCodes=${snapshot.values}")
                    }
                    snapshot.size >= expected -> {
                        sent += tracker.recipient
                        onLog("Recipient[${tracker.index}] confirmed sent ($expected/$expected parts)")
                    }
                    else -> {
                        // Never report a timed-out callback as confirmed "Sent"; keep markSent(true)
                        // on disk so partial retries do not double-send if the radio did send it.
                        timedOut += tracker.recipient
                        onLog(
                                "Recipient[${tracker.index}] callback timed out " +
                                        "(${snapshot.size}/$expected parts received); marking unconfirmed"
                        )
                    }
                }
            }

            return BatchSendResult(
                    sent = sent,
                    failed = pending.filter { it in failed },
                    unsent = unsent,
                    timedOut = timedOut,
                    failureCodes = failureCodes
            )
        } finally {
            for (index in attemptedIndices) {
                cleanupRecipient(index)
            }
        }
    }
}
