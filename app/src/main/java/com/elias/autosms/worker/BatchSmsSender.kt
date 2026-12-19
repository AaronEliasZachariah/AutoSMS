package com.elias.autosms.worker

import com.elias.autosms.data.Recipient
import kotlin.coroutines.cancellation.CancellationException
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
 * Pure Kotlin batch sender used by [SmsWorker] for both group and multi-recipient schedules.
 *
 * Phase 1 hands every recipient's message to the radio back-to-back (small spacing only) and
 * persists progress immediately after each handoff so process death never causes duplicates.
 * Phase 2 awaits all SENT callbacks together under one overall timeout instead of blocking per
 * recipient.
 */
object BatchSmsSender {
    /** Brief carrier-friendly spacing between handing consecutive recipients to SmsManager. */
    const val DEFAULT_DISPATCH_DELAY_MS = 350L
    /** Single overall timeout while waiting for all handed-off SENT callbacks. */
    const val DEFAULT_OVERALL_TIMEOUT_MS = 30_000L
    /** Mirrors [android.app.Activity.RESULT_OK] without pulling Android framework classes in. */
    const val RESULT_OK = -1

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
            onLog: (String) -> Unit = {}
    ): BatchSendResult {
        if (pending.isEmpty()) {
            return BatchSendResult(emptyList(), emptyList(), emptyList(), emptyList())
        }

        val lock = Any()
        val trackers = ArrayList<Tracker>(pending.size)
        val attemptedIndices = ArrayList<Int>(pending.size)
        val failed = mutableListOf<Recipient>()
        val unsent = mutableListOf<Recipient>()
        val allDone = CompletableDeferred<Unit>()
        var handoffFinished = false
        var handedOffCount = 0

        fun allTrackersCompleteLocked(): Boolean =
                trackers.all { !it.handedOff || it.results.size >= it.expectedParts }

        try {
            // Phase 1: hand every recipient to the radio back-to-back.
            for ((index, recipient) in pending.withIndex()) {
                if (index > 0 && dispatchDelayMs > 0L) {
                    delay(dispatchDelayMs)
                }

                val tracker = Tracker(index, recipient)
                synchronized(lock) { trackers += tracker }
                attemptedIndices += index

                val partCount = try {
                    sendToRadio(index, recipient, messageFor(recipient)) { partIndex, resultCode ->
                        synchronized(lock) {
                            tracker.results[partIndex] = resultCode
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

                synchronized(lock) {
                    tracker.expectedParts = partCount.coerceAtLeast(1)
                    tracker.handedOff = true
                }
                // Record as sent immediately after radio handoff so a crash/kill never duplicates.
                markSent(recipient.number, true)
                handedOffCount++
                onHandoffProgress(handedOffCount, pending.size)
                onLog("Recipient[$index] handed off ($partCount part(s))")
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
            val failureCodes = LinkedHashMap<String, Set<Int>>()

            for (tracker in handedOffTrackers) {
                val (expected, snapshot) = synchronized(lock) {
                    tracker.expectedParts to LinkedHashMap(tracker.results)
                }
                val hasError = snapshot.values.any { it != RESULT_OK }
                when {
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
                        // Timed out without an error code: keep marked sent (prefer miss over duplicate).
                        sent += tracker.recipient
                        timedOut += tracker.recipient
                        onLog(
                                "Recipient[${tracker.index}] callback timed out " +
                                        "(${snapshot.size}/$expected parts received); assuming handed off"
                        )
                    }
                }
            }

            return BatchSendResult(
                    sent = sent,
                    failed = failed,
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
