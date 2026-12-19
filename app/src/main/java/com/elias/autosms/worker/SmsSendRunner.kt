package com.elias.autosms.worker

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.edit
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import com.elias.autosms.R
import com.elias.autosms.data.GroupResolution
import com.elias.autosms.data.GroupResolver
import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.receiver.SmsSentCallbackRegistry
import com.elias.autosms.receiver.SmsSentReceiver
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.SmsFallbackNotifier
import com.elias.autosms.utils.SmsPermission
import com.elias.autosms.utils.SmsScheduleManager
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Shared execution pipeline for both direct sends from [com.elias.autosms.receiver.AlarmReceiver]
 * and background/retry/large-batch sends from [SmsWorker].
 */
object SmsSendRunner {
    private const val TAG = "SmsSendRunner"
    private const val PROGRESS_PREFS = "sms_send_progress"

    data class SendExecutionResult(
            val workerResult: ListenableWorker.Result,
            val outcome: SendRunOutcome
    )

    // Direct alarms and WorkManager can cross between inspection and REPLACE.
    // Serialize progress reads and radio dispatch for each schedule in this process.
    private val dispatchLocks = Array(64) { Mutex() }

    suspend fun execute(
            context: Context,
            scheduleId: Long,
            scheduledTime: Long,
            wasInexactAlarm: Boolean,
            sendRunId: String,
            attemptIndex: Int,
            firstAttemptTime: Long,
            skipInitialLatenessCheck: Boolean,
            callbackTimeoutMs: Long,
            fromWorker: Boolean
    ): SendExecutionResult = dispatchLocks[scheduleId.toInt() and 63].withLock {
        executeLocked(context, scheduleId, scheduledTime, wasInexactAlarm, sendRunId,
                attemptIndex, firstAttemptTime, skipInitialLatenessCheck, callbackTimeoutMs, fromWorker)
    }

    private suspend fun executeLocked(
            context: Context,
            scheduleId: Long,
            scheduledTime: Long,
            wasInexactAlarm: Boolean,
            sendRunId: String,
            attemptIndex: Int,
            firstAttemptTime: Long,
            skipInitialLatenessCheck: Boolean,
            callbackTimeoutMs: Long,
            fromWorker: Boolean
    ): SendExecutionResult {
        val appContext = context.applicationContext
        val database = SmsScheduleDatabase.getDatabase(appContext)
        val smsScheduleManager = SmsScheduleManager(appContext)
        var outcome = SendRunOutcome.PERMANENT_FAILURE
        val effectiveFirstAttemptTime =
                if (firstAttemptTime > 0L) firstAttemptTime else System.currentTimeMillis()
        val anchorTimeMillis =
                if (scheduledTime > 0L) scheduledTime else effectiveFirstAttemptTime
        val effectiveInexact = wasInexactAlarm || !smsScheduleManager.canScheduleExact()

        return try {
            Log.d(
                    TAG,
                    "Running schedule $scheduleId (run=$sendRunId, attempt=${attemptIndex + 1}, " +
                            "fromWorker=$fromWorker, inexact=$effectiveInexact)"
            )

            // Verify the schedule is still enabled
            val schedule = database.smsScheduleDao().getScheduleById(scheduleId)

            if (schedule == null || !schedule.isEnabled) {
                Log.d(TAG, "Schedule $scheduleId is disabled or deleted, skipping")
                clearProgress(appContext, scheduleId)
                outcome = SendRunOutcome.SKIPPED_LATE
                return SendExecutionResult(ListenableWorker.Result.success(), outcome)
            }

            if (SmsDeliveryPolicy.staleRun(scheduledTime,
                            smsScheduleManager.getStoredAlarmTime(scheduleId),
                            smsScheduleManager.getFiredAlarmTime(scheduleId), schedule.isRecurring)) {
                outcome = SendRunOutcome.CANCELLED
                return SendExecutionResult(ListenableWorker.Result.success(), outcome)
            }

            // Check if we're past the user's "send late" window (first attempt only:
            // retries are late by design and are bounded by SmsDeliveryPolicy.planRetry).
            if (scheduledTime > 0L && attemptIndex == 0 && !skipInitialLatenessCheck) {
                val now = System.currentTimeMillis()
                val diffMinutes = (now - scheduledTime).coerceAtLeast(0L) / 60_000L
                val decision =
                        SmsDeliveryPolicy.evaluateLateness(
                                scheduledTimeMillis = scheduledTime,
                                nowMillis = now,
                                sendIfMissed = schedule.sendIfMissed,
                                missedCutoffMinutes = schedule.missedCutoffMinutes,
                                wasInexactAlarm = effectiveInexact
                        )
                when (decision) {
                    LatenessDecision.SKIP_STRICT_LATE -> {
                        Log.w(
                                TAG,
                                "Skipping SMS. sendIfMissed=false, ${diffMinutes}min late (inexact=$effectiveInexact)"
                        )
                        if (SmsDeliveryPolicy.shouldNotifyInexactLateSkip(decision, effectiveInexact)) {
                            SmsFallbackNotifier.notifySkippedLateInexact(appContext, schedule, diffMinutes)
                        }
                        clearProgress(appContext, scheduleId)
                        outcome = SendRunOutcome.SKIPPED_LATE
                        return SendExecutionResult(ListenableWorker.Result.success(), outcome)
                    }
                    LatenessDecision.SKIP_PAST_CUTOFF -> {
                        Log.w(
                                TAG,
                                "Skipping SMS. ${diffMinutes}min late, cutoff=${schedule.missedCutoffMinutes}min " +
                                        "(inexact=$effectiveInexact)"
                        )
                        if (SmsDeliveryPolicy.shouldNotifyInexactLateSkip(decision, effectiveInexact)) {
                            SmsFallbackNotifier.notifySkippedLateInexact(appContext, schedule, diffMinutes)
                        }
                        clearProgress(appContext, scheduleId)
                        outcome = SendRunOutcome.SKIPPED_LATE
                        return SendExecutionResult(ListenableWorker.Result.success(), outcome)
                    }
                    LatenessDecision.SEND -> Unit
                }
            }

            // Always read recipients from the DB (not the alarm extras) so edits apply.
            // Group schedules resolve the group's members right now.
            val countryIso = PhoneNumbers.deviceCountryIso(appContext)
            var invalidNumberCount = 0
            val recipients =
                    if (schedule.groupId != null) {
                        val groupRes = resolveGroupRecipients(appContext, database, schedule, countryIso)
                        if (groupRes == null) {
                            clearProgress(appContext, scheduleId)
                            outcome = SendRunOutcome.SKIPPED_GROUP_MISSING
                            return SendExecutionResult(ListenableWorker.Result.success(), outcome)
                        }
                        invalidNumberCount = groupRes.second
                        groupRes.first
                    } else {
                        val seen = HashSet<String>()
                        schedule.recipients().mapNotNull { r ->
                            val clean = PhoneNumbers.sanitize(r.number)
                            if (clean == null) {
                                if (r.number.isNotBlank()) invalidNumberCount++
                                return@mapNotNull null
                            }
                            val key = PhoneNumbers.dedupeKey(clean, countryIso)
                            if (key.isEmpty() || !seen.add(key)) null
                            else Recipient(r.name.trim().ifBlank { clean }, clean)
                        }
                    }
            if (invalidNumberCount > 0) {
                Log.w(TAG, "Schedule $scheduleId: skipped $invalidNumberCount invalid phone number(s)")
                SmsFallbackNotifier.notifyInvalidNumbers(appContext, schedule, invalidNumberCount)
            }
            if (recipients.isEmpty()) {
                Log.e(TAG, "Schedule $scheduleId has no valid recipients (invalid=$invalidNumberCount)")
                clearProgress(appContext, scheduleId)
                outcome = SendRunOutcome.PERMANENT_FAILURE
                return SendExecutionResult(ListenableWorker.Result.failure(), outcome)
            }

            if (schedule.message.isEmpty()) {
                Log.e(TAG, "Empty message")
                clearProgress(appContext, scheduleId)
                outcome = SendRunOutcome.PERMANENT_FAILURE
                return SendExecutionResult(ListenableWorker.Result.failure(), outcome)
            }

            // Recipients already handed to the radio during an earlier attempt of THIS sendRunId
            // (a retry, chunked continuation, handoff, or rerun after kill). Never double-send.
            val alreadySent = loadProgress(appContext, scheduleId, sendRunId, countryIso)
            val storedUnconfirmed = loadUnconfirmed(appContext, scheduleId, sendRunId, countryIso)
            val storedFailed = loadFailed(appContext, scheduleId, sendRunId, countryIso)
            val pending =
                    recipients.filter { r ->
                        val key = SendProgressCodec.recipientKey(r.number, countryIso)
                        key !in alreadySent && key !in storedFailed
                    }
            if (pending.isEmpty()) {
                Log.d(
                        TAG,
                        "Schedule $scheduleId (run=$sendRunId) has no pending recipients left " +
                                "(alreadySent=${alreadySent.size}, unconfirmed=${storedUnconfirmed.size}, failed=${storedFailed.size})"
                )
                val tally =
                        SendProgressCodec.reconcileFinal(
                                recipients = recipients,
                                countryIso = countryIso,
                                alreadySentKeys = alreadySent,
                                storedUnconfirmedKeys = storedUnconfirmed,
                                storedFailedKeys = storedFailed,
                                batchSent = emptyList(),
                                batchTimedOut = emptyList(),
                                batchFailed = emptyList()
                        )
                outcome =
                        when {
                            tally.confirmedSent.isNotEmpty() -> SendRunOutcome.SENT
                            tally.unconfirmed.isNotEmpty() -> SendRunOutcome.UNCONFIRMED
                            else -> SendRunOutcome.PERMANENT_FAILURE
                        }
                val noticePlan =
                        SendNotificationPolicy.planPostSend(
                                scheduleId = schedule.id,
                                notifyOnSend = schedule.notifyOnSend,
                                showProgress = recipients.size >= 2,
                                sentCount = tally.confirmedSent.size,
                                failedCount = tally.failed.size,
                                unconfirmedCount = tally.unconfirmed.size
                        )
                if (noticePlan.cancelProgress) {
                    SmsFallbackNotifier.cancelSendProgress(appContext, schedule.id)
                }
                if (noticePlan.noticeKind != FinalNoticeKind.NONE &&
                        (storedUnconfirmed.isNotEmpty() || storedFailed.isNotEmpty())
                ) {
                    SmsFallbackNotifier.notifySent(
                            appContext,
                            schedule,
                            tally.confirmedSent,
                            tally.failed,
                            unconfirmed = tally.unconfirmed
                    )
                }
                return SendExecutionResult(
                        if (outcome == SendRunOutcome.PERMANENT_FAILURE) {
                            ListenableWorker.Result.failure()
                        } else {
                            ListenableWorker.Result.success()
                        },
                        outcome
                )
            }

            if (!SmsPermission.isGranted(appContext)) {
                val posted = deliverViaNotification(appContext, schedule, pending, recipients)
                if (alreadySent.isEmpty()) clearProgress(appContext, scheduleId)
                outcome =
                        if (alreadySent.isNotEmpty()) SendRunOutcome.SENT
                        else if (posted) SendRunOutcome.FALLBACK_NOTIFIED
                        else SendRunOutcome.PERMANENT_FAILURE
                return SendExecutionResult(ListenableWorker.Result.success(), outcome)
            }

            val smsResolution = SmsManagerProvider.resolveWithDetails(appContext)
            val readySms =
                    when (smsResolution) {
                        is SmsManagerResolution.Ready -> smsResolution
                        SmsManagerResolution.NeedsDefaultSmsSim -> {
                            Log.w(TAG, "Dual-SIM default SMS SIM not set for schedule $scheduleId")
                            clearProgress(appContext, scheduleId)
                            SmsFallbackNotifier.notifyDefaultSmsSimRequired(appContext, schedule)
                            outcome = SendRunOutcome.PERMANENT_FAILURE
                            return SendExecutionResult(ListenableWorker.Result.failure(), outcome)
                        }
                        SmsManagerResolution.Unavailable -> {
                            Log.e(TAG, "SmsManager unavailable on this device for schedule $scheduleId")
                            clearProgress(appContext, scheduleId)
                            SmsFallbackNotifier.notifySendUnavailable(appContext, schedule)
                            outcome = SendRunOutcome.PERMANENT_FAILURE
                            return SendExecutionResult(ListenableWorker.Result.failure(), outcome)
                        }
                    }
            val smsManager = readySms.smsManager
            val fallbackSimName =
                    if (readySms.usedFallback) {
                        readySms.simDisplayName ?: appContext.getString(R.string.default_sim_label)
                    } else {
                        null
                    }

            val partCountsByRecipient =
                    pending.associate { r ->
                        val msg = schedule.messageFor(r.name)
                        r.number to smsManager.divideMessage(msg).size.coerceAtLeast(1)
                    }
            val totalParts = partCountsByRecipient.values.sum()
            if (!fromWorker &&
                    (totalParts > BatchSmsSender.DEFAULT_MAX_PARTS_PER_WINDOW ||
                            SmsRateLimiter.wouldWait(appContext, totalParts))
            ) {
                Log.d(
                        TAG,
                        "Schedule $scheduleId has $totalParts SMS parts (or rate limiter active); handing off to SmsWorker"
                )
                val op =
                        SmsWorker.enqueueImmediate(
                                context = appContext,
                                scheduleId = scheduleId,
                                contactName = schedule.contactName,
                                phoneNumber = schedule.phoneNumber,
                                scheduledTime = scheduledTime,
                                wasInexactAlarm = effectiveInexact,
                                sendRunId = sendRunId,
                                existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                                skipLatenessCheck = true
                        )
                check(SmsWorker.awaitOperation(op))
                outcome = SendRunOutcome.RETRY_SCHEDULED
                return SendExecutionResult(ListenableWorker.Result.success(), outcome)
            }

            // Cap each worker execution to one rate-limit window so large groups never hit
            // WorkManager's 10-minute execution limit; the rest chains via enqueueRetry.
            val (chunk, remainingAfterChunk) =
                    BatchSmsSender.selectChunk(
                            pending = pending,
                            partsFor = { r -> partCountsByRecipient[r.number] ?: 1 },
                            maxParts = BatchSmsSender.DEFAULT_MAX_PARTS_PER_WINDOW
                    )

            // Per-attempt nonce ensures a delayed SENT callback or PendingIntent from an earlier
            // attempt or pre-process-death run cannot collide with this run's shifted indices.
            val runNonce = "${attemptIndex}_${UUID.randomUUID().toString().take(8)}"

            // Send one individual SMS per recipient (never a group MMS), paced under Android's
            // per-app SMS rate limit, then await all SENT callbacks together under one timeout.
            val showProgress = recipients.size >= 2
            val estimatedMinutes =
                    BatchSmsSender.estimateDurationMinutes(totalParts, pending.size)
            val progressTimeoutMs =
                    maxOf(
                            120_000L,
                            BatchSmsSender.estimateDurationMs(totalParts, pending.size) + 90_000L
                    )
            val alreadyProcessedCount =
                    recipients.count { r ->
                        val key = SendProgressCodec.recipientKey(r.number, countryIso)
                        key in alreadySent || key in storedFailed
                    }
            if (showProgress) {
                SmsFallbackNotifier.notifySendProgress(
                        appContext,
                        scheduleId,
                        alreadyProcessedCount,
                        recipients.size,
                        estimatedMinutes = estimatedMinutes,
                        timeoutMs = progressTimeoutMs
                )
            }
            val batchResult =
                    BatchSmsSender.sendBatch(
                            pending = chunk,
                            messageFor = { r -> schedule.messageFor(r.name) },
                            markSent = { number, sent ->
                                if (!sent) markSent(appContext, scheduleId, sendRunId, countryIso, number, false)
                            },
                            sendToRadio = { recipientIndex, recipient, message, onPartResult ->
                                dispatchToRadio(
                                        scheduleId, countryIso,
                                        appContext,
                                        smsManager,
                                        sendRunId,
                                        runNonce,
                                        recipientIndex,
                                        recipient,
                                        message,
                                        onPartResult
                                )
                            },
                            cleanupRecipient = { recipientIndex ->
                                SmsSentCallbackRegistry.unregister(
                                        callbackToken(sendRunId, runNonce, recipientIndex)
                                )
                            },
                            dispatchDelayMs = SmsWorker.SEND_DELAY_MS,
                            overallTimeoutMs = callbackTimeoutMs,
                            onHandoffProgress = { handedOffNow, _ ->
                                if (showProgress) {
                                    SmsFallbackNotifier.notifySendProgress(
                                            appContext,
                                            scheduleId,
                                            alreadyProcessedCount + handedOffNow,
                                            recipients.size,
                                            estimatedMinutes = estimatedMinutes,
                                            timeoutMs = progressTimeoutMs
                                    )
                                }
                            },
                            onLog = { msg -> Log.d(TAG, "Schedule $scheduleId: $msg") },
                            estimateParts = { r, _ -> partCountsByRecipient[r.number] ?: 1 },
                            acquireRateLimit = { parts -> SmsRateLimiter.acquire(appContext, parts) }
                    )

            batchResult.sent.forEach {
                markSent(appContext, scheduleId, sendRunId, countryIso, it.number, true)
            }
            val failed = batchResult.failed
            val unsent = batchResult.unsent
            val unconfirmed = batchResult.timedOut

            if (unconfirmed.isNotEmpty()) {
                recordUnconfirmed(
                        appContext,
                        scheduleId,
                        sendRunId,
                        countryIso,
                        unconfirmed.map { it.number }
                )
            }

            val nextOccurrenceMillis =
                    if (schedule.isRecurring) {
                        val stored = smsScheduleManager.getStoredAlarmTime(scheduleId)
                        if (stored > anchorTimeMillis) stored
                        else
                                SmsScheduleManager.nextTriggerAt(
                                        schedule,
                                        anchorTimeMillis,
                                        lastSentAtMillis = anchorTimeMillis
                                )
                    } else {
                        0L
                    }

            val retryDecision =
                    SmsDeliveryPolicy.planRetry(
                            failedCount = failed.size,
                            unsentCount = unsent.size,
                            failureCodes = batchResult.failureCodes,
                            attemptIndex = attemptIndex,
                            anchorTimeMillis = anchorTimeMillis,
                            nowMillis = System.currentTimeMillis(),
                            sendIfMissed = schedule.sendIfMissed,
                            missedCutoffMinutes = schedule.missedCutoffMinutes,
                            wasInexactAlarm = effectiveInexact,
                            nextOccurrenceMillis = nextOccurrenceMillis
                    )

            // If more recipients remain beyond this window chunk, chain the next worker run
            // after one rate-limit window instead of holding a single worker past 10 minutes.
            if (remainingAfterChunk.isNotEmpty() && unsent.isEmpty()) {
                val (nextAttempt, nextDelayMs) =
                        when {
                            failed.isEmpty() ->
                                attemptIndex to BatchSmsSender.DEFAULT_RATE_LIMIT_WINDOW_MS
                            retryDecision is RetryDecision.RetryAfter ->
                                (attemptIndex + 1) to maxOf(
                                        retryDecision.delayMs,
                                        BatchSmsSender.DEFAULT_RATE_LIMIT_WINDOW_MS
                                )
                            else -> {
                                recordTerminallyFailed(
                                        appContext,
                                        scheduleId,
                                        sendRunId,
                                        countryIso,
                                        failed.map { it.number }
                                )
                                0 to BatchSmsSender.DEFAULT_RATE_LIMIT_WINDOW_MS
                            }
                        }
                val op =
                        SmsWorker.enqueueRetry(
                                context = appContext,
                                scheduleId = scheduleId,
                                contactName = schedule.contactName,
                                phoneNumber = schedule.phoneNumber,
                                scheduledTime = scheduledTime,
                                wasInexactAlarm = effectiveInexact,
                                sendRunId = sendRunId,
                                retryAttempt = nextAttempt,
                                firstAttemptTime = effectiveFirstAttemptTime,
                                delayMs = nextDelayMs,
                                existingWorkPolicy =
                                        if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE
                                        else ExistingWorkPolicy.REPLACE
                        )
                check(SmsWorker.awaitOperation(op))
                Log.d(
                        TAG,
                        "Schedule $scheduleId: chunk done (${chunk.size} sent/attempted, " +
                                "${remainingAfterChunk.size} remaining); scheduling next chunk in ${nextDelayMs / 1000}s"
                )
                outcome = SendRunOutcome.RETRY_SCHEDULED
                return SendExecutionResult(ListenableWorker.Result.success(), outcome)
            }

            if (retryDecision is RetryDecision.RetryAfter) {
                if (showProgress) SmsFallbackNotifier.cancelSendProgress(appContext, scheduleId)
                val op =
                        SmsWorker.enqueueRetry(
                                context = appContext,
                                scheduleId = scheduleId,
                                contactName = schedule.contactName,
                                phoneNumber = schedule.phoneNumber,
                                scheduledTime = scheduledTime,
                                wasInexactAlarm = effectiveInexact,
                                sendRunId = sendRunId,
                                retryAttempt = attemptIndex + 1,
                                firstAttemptTime = effectiveFirstAttemptTime,
                                delayMs = retryDecision.delayMs,
                                existingWorkPolicy =
                                        if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE
                                        else ExistingWorkPolicy.REPLACE
                        )
                check(SmsWorker.awaitOperation(op))
                Log.w(
                        TAG,
                        "Schedule $scheduleId: ${failed.size} recipient(s) failed " +
                                "(transient=${retryDecision.isTransient}), retrying in " +
                                "${retryDecision.delayMs / 1000}s (next attempt ${attemptIndex + 2})"
                )
                outcome = SendRunOutcome.RETRY_SCHEDULED
                return SendExecutionResult(ListenableWorker.Result.success(), outcome)
            }

            val fallbackRecipients =
                    if (unsent.isNotEmpty()) unsent + remainingAfterChunk else emptyList()
            val fallbackPosted =
                    if (fallbackRecipients.isNotEmpty()) {
                        deliverViaNotification(appContext, schedule, fallbackRecipients, recipients)
                    } else {
                        false
                    }

            val finalTally =
                    SendProgressCodec.reconcileFinal(
                            recipients = recipients,
                            countryIso = countryIso,
                            alreadySentKeys = alreadySent,
                            storedUnconfirmedKeys = storedUnconfirmed,
                            storedFailedKeys = storedFailed,
                            batchSent = batchResult.sent,
                            batchTimedOut = unconfirmed,
                            batchFailed = failed
                    )
            val confirmedSent = finalTally.confirmedSent
            val allUnconfirmed = finalTally.unconfirmed
            val allFailed = finalTally.failed

            Log.d(
                    TAG,
                    "Schedule $scheduleId finished: sent=${confirmedSent.size}/${recipients.size}, " +
                            "failed=${allFailed.size}, unsent=${fallbackRecipients.size}, " +
                            "unconfirmed=${allUnconfirmed.size}"
            )

            if (confirmedSent.isNotEmpty() || allUnconfirmed.isNotEmpty()) {
                val effectiveLastSent =
                        SmsDeliveryPolicy.computeEffectiveLastSentAt(
                                scheduledTimeMillis = scheduledTime,
                                actualSendMillis = System.currentTimeMillis()
                        )
                smsScheduleManager.recordLastSentTime(scheduleId, effectiveLastSent)
            }
            if (confirmedSent.size == recipients.size) smsScheduleManager.markConfirmed(scheduleId)
            if (confirmedSent.isNotEmpty()) {
                AppPrefs.recordSuccessfulSend(appContext)
            }

            outcome =
                    when {
                        confirmedSent.isNotEmpty() -> SendRunOutcome.SENT
                        allUnconfirmed.isNotEmpty() -> SendRunOutcome.UNCONFIRMED
                        fallbackPosted -> SendRunOutcome.FALLBACK_NOTIFIED
                        else -> SendRunOutcome.PERMANENT_FAILURE
                    }

            val noticePlan =
                    SendNotificationPolicy.planPostSend(
                            scheduleId = schedule.id,
                            notifyOnSend = schedule.notifyOnSend,
                            showProgress = showProgress,
                            sentCount = confirmedSent.size,
                            failedCount = allFailed.size,
                            unconfirmedCount = allUnconfirmed.size
                    )
            if (noticePlan.cancelProgress) {
                SmsFallbackNotifier.cancelSendProgress(appContext, schedule.id)
            }
            if (noticePlan.noticeKind != FinalNoticeKind.NONE) {
                SmsFallbackNotifier.notifySent(
                        appContext,
                        schedule,
                        confirmedSent,
                        allFailed,
                        unconfirmed = allUnconfirmed,
                        failureCodes = batchResult.failureCodes,
                        fallbackSimName = fallbackSimName
                )
            }
            val workerResult =
                    if (confirmedSent.isEmpty() && allUnconfirmed.isEmpty() && fallbackRecipients.isEmpty()) {
                        ListenableWorker.Result.failure()
                    } else {
                        ListenableWorker.Result.success()
                    }
            SendExecutionResult(workerResult, outcome)
        } catch (e: CancellationException) {
            outcome = SendRunOutcome.CANCELLED
            if (scheduleId != -1L) SmsFallbackNotifier.cancelSendProgress(appContext, scheduleId)
            throw e
        } catch (e: Exception) {
            if (scheduleId != -1L) SmsFallbackNotifier.cancelSendProgress(appContext, scheduleId)
            Log.e(TAG, "Error running schedule $scheduleId", e)
            if (attemptIndex < SmsDeliveryPolicy.NON_TRANSIENT_MAX_ATTEMPTS - 1) {
                val delayMs =
                        SmsDeliveryPolicy.NON_TRANSIENT_BACKOFF_MS[
                                attemptIndex.coerceAtMost(
                                        SmsDeliveryPolicy.NON_TRANSIENT_BACKOFF_MS.lastIndex
                                )
                        ]
                val schedule =
                        try {
                            database.smsScheduleDao().getScheduleById(scheduleId)
                        } catch (_: Exception) {
                            null
                        }
                val op =
                        SmsWorker.enqueueRetry(
                                context = appContext,
                                scheduleId = scheduleId,
                                contactName = schedule?.contactName ?: "",
                                phoneNumber = schedule?.phoneNumber ?: "",
                                scheduledTime = scheduledTime,
                                wasInexactAlarm = effectiveInexact,
                                sendRunId = sendRunId,
                                retryAttempt = attemptIndex + 1,
                                firstAttemptTime = effectiveFirstAttemptTime,
                                delayMs = delayMs,
                                existingWorkPolicy =
                                        if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE
                                        else ExistingWorkPolicy.REPLACE
                        )
                if (!SmsWorker.awaitOperation(op)) {
                    outcome = SendRunOutcome.RETRY_SCHEDULED
                    return SendExecutionResult(ListenableWorker.Result.retry(), outcome)
                }
                outcome = SendRunOutcome.RETRY_SCHEDULED
                SendExecutionResult(ListenableWorker.Result.success(), outcome)
            } else {
                val countryIso = PhoneNumbers.deviceCountryIso(appContext)
                if (loadProgress(appContext, scheduleId, sendRunId, countryIso).isEmpty()) {
                    clearProgress(appContext, scheduleId)
                }
                outcome = SendRunOutcome.PERMANENT_FAILURE
                SendExecutionResult(ListenableWorker.Result.failure(), outcome)
            }
        } finally {
            withContext(NonCancellable) {
                if (outcome == SendRunOutcome.CANCELLED) return@withContext
                // Re-fetch the schedule from DB to get the LATEST state
                // This prevents race conditions where the user changed isRecurring between
                // when we first fetched and now (e.g. recurring -> non-recurring edit)
                try {
                    val currentSchedule = database.smsScheduleDao().getScheduleById(scheduleId)

                    if (currentSchedule != null && currentSchedule.isEnabled) {
                        if (currentSchedule.isRecurring) {
                            smsScheduleManager.scheduleRepeatingWork(
                                    currentSchedule,
                                    isRescheduleForNextInterval = true,
                                    previousScheduledTime = scheduledTime
                            )
                        } else {
                            val storedAlarmTime = smsScheduleManager.getStoredAlarmTime(scheduleId)
                            if (SmsDeliveryPolicy.shouldDisableOneOffAfterRun(
                                            isRecurring = false,
                                            outcome = outcome,
                                            scheduledTimeMillis = scheduledTime,
                                            storedAlarmTimeMillis = storedAlarmTime
                                    )
                            ) {
                                database.smsScheduleDao().updateEnabled(scheduleId, false)
                                smsScheduleManager.cancelAlarm(scheduleId)
                                smsScheduleManager.clearStoredAlarm(scheduleId)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to handle post-send schedule update", e)
                }
            }
        }
    }

    /**
     * Members of the schedule's group as they are now paired with invalid-number count,
     * or null (after notifying) if there are no valid members.
     */
    private suspend fun resolveGroupRecipients(
            context: Context,
            database: SmsScheduleDatabase,
            schedule: SmsSchedule,
            countryIso: String?
    ): Pair<List<Recipient>, Int>? {
        val dao = database.groupDao()
        return when (
                val res =
                        GroupResolver.resolve(
                                schedule.groupId!!,
                                dao::getGroup,
                                dao::getMembers,
                                countryIso = countryIso
                        )
        ) {
            is GroupResolution.Ready -> res.recipients to res.invalidCount
            is GroupResolution.Empty -> {
                if (res.invalidCount > 0) {
                    Log.w(
                            TAG,
                            "Group for schedule ${schedule.id} has ${res.invalidCount} invalid number(s), skipping"
                    )
                    SmsFallbackNotifier.notifyInvalidNumbers(context, schedule, res.invalidCount)
                } else {
                    Log.w(TAG, "Group for schedule ${schedule.id} is empty, skipping")
                    SmsFallbackNotifier.notifyGroupSkipped(context, schedule, res.groupName, deleted = false)
                }
                null
            }
            GroupResolution.Deleted -> {
                Log.w(TAG, "Group for schedule ${schedule.id} was deleted, skipping")
                SmsFallbackNotifier.notifyGroupSkipped(context, schedule, schedule.contactName, deleted = true)
                null
            }
        }
    }

    // Posts the "tap to send" notification. Counts as delivered for one-off schedules
    // (so they're disabled and don't fire again) but never towards the review prompt.
    private fun deliverViaNotification(
            context: Context,
            schedule: SmsSchedule,
            recipients: List<Recipient>,
            all: List<Recipient>
    ): Boolean {
        if (recipients.isEmpty()) return false
        val posted = SmsFallbackNotifier.notifyDue(context, schedule, recipients, all)
        Log.d(TAG, "Fallback notification for ${schedule.id} posted=$posted")
        return posted
    }

    // ---- send progress (survives retries, handoff, and process death) ----

    private fun progressPrefs(context: Context) =
            context.getSharedPreferences(PROGRESS_PREFS, Context.MODE_PRIVATE)

    private fun progressKey(scheduleId: Long) = "s_$scheduleId"
    private fun unconfirmedKey(scheduleId: Long) = "u_$scheduleId"
    private fun failedKey(scheduleId: Long) = "f_$scheduleId"

    /** Canonical recipient keys already handed to the radio during [sendRunId]. */
    internal fun loadProgress(
            context: Context,
            scheduleId: Long,
            sendRunId: String,
            countryIso: String?
    ): Set<String> =
            SendProgressCodec.decode(
                    progressPrefs(context).getString(progressKey(scheduleId), null),
                    sendRunId,
                    countryIso
            )

    private fun loadUnconfirmed(
            context: Context,
            scheduleId: Long,
            sendRunId: String,
            countryIso: String?
    ): Set<String> =
            SendProgressCodec.decode(
                    progressPrefs(context).getString(unconfirmedKey(scheduleId), null),
                    sendRunId,
                    countryIso
            )

    private fun loadFailed(
            context: Context,
            scheduleId: Long,
            sendRunId: String,
            countryIso: String?
    ): Set<String> =
            SendProgressCodec.decode(
                    progressPrefs(context).getString(failedKey(scheduleId), null),
                    sendRunId,
                    countryIso
            )

    private fun markSent(
            context: Context,
            scheduleId: Long,
            sendRunId: String,
            countryIso: String?,
            number: String,
            sent: Boolean,
            uncertain: Boolean = false
    ) {
        val key = SendProgressCodec.recipientKey(number, countryIso)
        val current = loadProgress(context, scheduleId, sendRunId, countryIso).toMutableSet()
        if (sent) current += key else current -= key
        val uncertainKeys = loadUnconfirmed(context, scheduleId, sendRunId, countryIso).toMutableSet()
        if (uncertain) uncertainKeys += key else uncertainKeys -= key
        check(progressPrefs(context).edit()
                .putString(progressKey(scheduleId), SendProgressCodec.encode(sendRunId, current))
                .putString(unconfirmedKey(scheduleId), SendProgressCodec.encode(sendRunId, uncertainKeys))
                .commit()) { "Could not persist SMS progress" }
    }

    private fun recordUnconfirmed(
            context: Context,
            scheduleId: Long,
            sendRunId: String,
            countryIso: String?,
            numbers: List<String>
    ) {
        if (numbers.isEmpty()) return
        val current = loadUnconfirmed(context, scheduleId, sendRunId, countryIso).toMutableSet()
        numbers.forEach { current += SendProgressCodec.recipientKey(it, countryIso) }
        progressPrefs(context).edit(commit = true) {
            putString(unconfirmedKey(scheduleId), SendProgressCodec.encode(sendRunId, current))
        }
    }

    private fun recordTerminallyFailed(
            context: Context,
            scheduleId: Long,
            sendRunId: String,
            countryIso: String?,
            numbers: List<String>
    ) {
        if (numbers.isEmpty()) return
        val current = loadFailed(context, scheduleId, sendRunId, countryIso).toMutableSet()
        numbers.forEach { current += SendProgressCodec.recipientKey(it, countryIso) }
        progressPrefs(context).edit(commit = true) {
            putString(failedKey(scheduleId), SendProgressCodec.encode(sendRunId, current))
        }
    }

    internal fun clearProgress(context: Context, scheduleId: Long) =
            progressPrefs(context).edit(commit = true) {
                remove(progressKey(scheduleId))
                remove(unconfirmedKey(scheduleId))
                remove(failedKey(scheduleId))
            }

    private fun callbackToken(sendRunId: String, runNonce: String, recipientIndex: Int) =
            "$sendRunId:$runNonce:$recipientIndex"

    /**
     * Registers a callback for [recipientIndex] in [SmsSentCallbackRegistry] and hands one SMS
     * (single or multipart) to [SmsManager] using an explicit manifest-declared receiver and a
     * unique PendingIntent requestCode per recipient+part.
     *
     * @return the number of message parts handed to the radio.
     */
    private fun dispatchToRadio(
            scheduleId: Long,
            countryIso: String?,
            context: Context,
            smsManager: SmsManager,
            sendRunId: String,
            runNonce: String,
            recipientIndex: Int,
            r: Recipient,
            message: String,
            onPartResult: (partIndex: Int, resultCode: Int) -> Unit
    ): Int {
        val destination = PhoneNumbers.sanitize(r.number)
                ?: throw IllegalArgumentException("Invalid phone number")
        val parts = smsManager.divideMessage(message)
        val partCount = parts.size.coerceAtLeast(1)

        val token = callbackToken(sendRunId, runNonce, recipientIndex)
        SmsSentCallbackRegistry.register(token, onPartResult)

        val sentIntents = ArrayList<PendingIntent>(partCount)
        for (part in 0 until partCount) {
            val intent =
                    Intent(context, SmsSentReceiver::class.java).apply {
                        addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                        action = "${SmsSentReceiver.ACTION_SMS_SENT}.$sendRunId.$runNonce.$recipientIndex.$part"
                        putExtra(SmsSentReceiver.EXTRA_TOKEN, token)
                        putExtra(SmsSentReceiver.EXTRA_PART, part)
                    }
            sentIntents += PendingIntent.getBroadcast(
                    context,
                    SmsSentCallbackRegistry.nextRequestCode(),
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        // Reserve durably before crossing the non-transactional telephony boundary.
        // If killed here a backstop reports uncertainty instead of duplicating an SMS.
        markSent(context, scheduleId, sendRunId, countryIso, r.number, true, uncertain = true)
        try {
            if (parts.size <= 1) {
                smsManager.sendTextMessage(destination, null, message, sentIntents[0], null)
            } else {
                smsManager.sendMultipartTextMessage(destination, null, parts, sentIntents, null)
            }
        } catch (e: Exception) {
            markSent(context, scheduleId, sendRunId, countryIso, r.number, false)
            throw e
        }
        return partCount
    }
}
