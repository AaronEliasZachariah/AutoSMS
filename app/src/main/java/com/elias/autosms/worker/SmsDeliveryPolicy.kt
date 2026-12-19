package com.elias.autosms.worker

import com.elias.autosms.data.SmsSchedule
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

enum class LatenessDecision {
    SEND,
    SKIP_STRICT_LATE,
    SKIP_PAST_CUTOFF
}

sealed class RetryDecision {
    data class RetryAfter(val delayMs: Long, val isTransient: Boolean) : RetryDecision()
    object GiveUp : RetryDecision()
}

enum class SendRunOutcome {
    SENT,
    UNCONFIRMED,
    FALLBACK_NOTIFIED,
    SKIPPED_LATE,
    SKIPPED_GROUP_MISSING,
    RETRY_SCHEDULED,
    CANCELLED,
    PERMANENT_FAILURE
}

enum class RescheduleAction {
    NO_OP,
    REARM_ONLY,
    CATCH_UP_AND_REARM,
    CATCH_UP_ONE_OFF,
    DISABLE_ONE_OFF
}

data class ActiveWorkSummary(
        val isRunning: Boolean,
        val runId: String?
)

enum class ExistingWorkDecision {
    PROCEED,
    SKIP_SAME_RUN_RUNNING,
    NOTIFY_SUPERSEDED_AND_PROCEED
}

/**
 * Pure Kotlin policy for alarm-to-send dispatch, inexact-alarm lateness checks,
 * transient radio retry backoff across the cutoff window, and post-run state updates.
 */
object SmsDeliveryPolicy {
    /** Mirrors Activity.RESULT_OK and SmsManager.RESULT_ERROR_* without Android framework imports. */
    const val RESULT_OK = -1
    const val RESULT_ERROR_GENERIC_FAILURE = 1
    const val RESULT_ERROR_RADIO_OFF = 2
    const val RESULT_ERROR_NULL_PDU = 3
    const val RESULT_ERROR_NO_SERVICE = 4
    const val RESULT_ERROR_LIMIT_EXCEEDED = 5
    const val RESULT_ERROR_FDN_CHECK_FAILURE = 6
    const val RESULT_ERROR_SHORT_CODE_NOT_ALLOWED = 7
    const val RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED = 8
    val TRANSIENT_RADIO_ERRORS = setOf(RESULT_ERROR_NO_SERVICE, RESULT_ERROR_RADIO_OFF)
    val PERMANENT_ERRORS = setOf(
            RESULT_ERROR_FDN_CHECK_FAILURE,
            RESULT_ERROR_SHORT_CODE_NOT_ALLOWED,
            RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED
    )

    const val DIRECT_SEND_MAX_RECIPIENTS = 3
    const val DIRECT_SEND_CALLBACK_TIMEOUT_MS = 20_000L
    const val DIRECT_SEND_WAKE_LOCK_TIMEOUT_MS = 30_000L
    const val DIRECT_BACKSTOP_DELAY_MS = 90_000L
    const val WORK_MANAGER_AWAIT_TIMEOUT_MS = 5_000L
    const val RUN_ID_TAG_PREFIX = "run_id:"

    const val EXACT_ALARM_STRICT_TOLERANCE_MINUTES = 1L
    const val INEXACT_ALARM_TOLERANCE_MINUTES = 120L
    const val NEXT_OCCURRENCE_RETRY_BUFFER_MS = 60_000L

    const val NON_TRANSIENT_MAX_ATTEMPTS = 3
    val NON_TRANSIENT_BACKOFF_MS = longArrayOf(30_000L, 60_000L)

    /** 1m, 2m, 4m, 5m, 10m (repeating) across the user's cutoff window. */
    val TRANSIENT_BACKOFF_MS = longArrayOf(60_000L, 120_000L, 240_000L, 300_000L, 600_000L)
    /** Cooldowns after SmsManager.RESULT_ERROR_LIMIT_EXCEEDED (must wait out the 60s window). */
    val RATE_LIMIT_BACKOFF_MS = longArrayOf(65_000L, 120_000L, 300_000L, 600_000L)
    const val MIN_RATE_LIMIT_COOLDOWN_MS = 60_000L
    const val MAX_RATE_LIMIT_ATTEMPTS = 6
    const val NO_LIMIT_MAX_RETRY_WINDOW_MS = 6 * 60 * 60_000L
    const val MAX_TRANSIENT_ATTEMPTS = 40
    const val MIN_FINAL_RETRY_DELAY_MS = 15_000L

    /** Android 12 (API 31) skips foreground-service promotion for expedited WorkManager jobs. */
    const val API_EXPEDITED_WITHOUT_FGS = 31

    fun shouldUseExpeditedWork(sdkInt: Int, initialDelayMs: Long): Boolean =
            sdkInt >= API_EXPEDITED_WITHOUT_FGS && initialDelayMs <= 0L

    fun shouldSendDirectlyInReceiver(recipientCount: Int): Boolean =
            recipientCount in 1..DIRECT_SEND_MAX_RECIPIENTS

    fun occurrenceRunId(
            scheduleId: Long,
            scheduledTimeMillis: Long,
            fallbackId: String = ""
    ): String =
            if (scheduledTimeMillis > 0L) "$scheduleId@$scheduledTimeMillis" else fallbackId

    fun runIdTag(sendRunId: String): String = "$RUN_ID_TAG_PREFIX$sendRunId"

    fun parseRunIdTag(tag: String): String? =
            if (tag.startsWith(RUN_ID_TAG_PREFIX) && tag.length > RUN_ID_TAG_PREFIX.length) {
                tag.removePrefix(RUN_ID_TAG_PREFIX)
            } else {
                null
            }

    fun inspectExistingWork(
            currentRunId: String,
            activeWorks: List<ActiveWorkSummary>
    ): ExistingWorkDecision =
            when {
                activeWorks.any { it.isRunning && it.runId == currentRunId } ->
                    ExistingWorkDecision.SKIP_SAME_RUN_RUNNING
                activeWorks.any { it.runId != currentRunId } ->
                    ExistingWorkDecision.NOTIFY_SUPERSEDED_AND_PROCEED
                else -> ExistingWorkDecision.PROCEED
            }

    fun staleRun(slot: Long, stored: Long, fired: Long, recurring: Boolean): Boolean =
            slot > 0 && (if (recurring) fired > slot else stored != slot)

    fun shouldCancelDirectBackstop(outcome: SendRunOutcome): Boolean =
            outcome != SendRunOutcome.RETRY_SCHEDULED && outcome != SendRunOutcome.CANCELLED

    fun shouldNotifyInexactLateSkip(decision: LatenessDecision, wasInexactAlarm: Boolean): Boolean =
            decision != LatenessDecision.SEND && wasInexactAlarm

    fun isOneOffRearmedByEdit(scheduledTimeMillis: Long, storedAlarmTimeMillis: Long): Boolean =
            scheduledTimeMillis > 0L &&
                    storedAlarmTimeMillis > 0L &&
                    storedAlarmTimeMillis != scheduledTimeMillis

    suspend fun <T> awaitBounded(
            timeoutMs: Long = WORK_MANAGER_AWAIT_TIMEOUT_MS,
            onError: (String, Throwable?) -> Unit = { _, _ -> },
            block: suspend () -> T
    ): T? =
            try {
                val result = withTimeoutOrNull(timeoutMs) { block() }
                if (result == null) {
                    onError("Timed out after ${timeoutMs}ms awaiting WorkManager", null)
                }
                result
            } catch (e: CancellationException) {
                coroutineContext.ensureActive()
                onError("WorkManager operation future was cancelled", e)
                null
            } catch (e: Exception) {
                onError("Could not await WorkManager operation", e)
                null
            }

    fun decideRescheduleAction(
            isRecurring: Boolean,
            storedAlarmTimeMillis: Long,
            firedAlarmTimeMillis: Long,
            nowMillis: Long,
            hasPendingWork: Boolean,
            isInFlightInProcess: Boolean,
            sendIfMissed: Boolean,
            missedCutoffMinutes: Int,
            wasInexactAlarm: Boolean
    ): RescheduleAction {
        if (hasPendingWork) {
            return if (isRecurring) RescheduleAction.REARM_ONLY else RescheduleAction.NO_OP
        }
        if (isInFlightInProcess) {
            return RescheduleAction.NO_OP
        }
        if (storedAlarmTimeMillis > 0L && storedAlarmTimeMillis < nowMillis) {
            if (firedAlarmTimeMillis == storedAlarmTimeMillis) {
                return if (isRecurring) RescheduleAction.REARM_ONLY else RescheduleAction.DISABLE_ONE_OFF
            }
            val shouldCatchUp =
                    shouldCatchUpMissedAlarm(
                            missedTimeMillis = storedAlarmTimeMillis,
                            nowMillis = nowMillis,
                            sendIfMissed = sendIfMissed,
                            missedCutoffMinutes = missedCutoffMinutes,
                            wasInexactAlarm = wasInexactAlarm
                    )
            return when {
                shouldCatchUp && isRecurring -> RescheduleAction.CATCH_UP_AND_REARM
                shouldCatchUp -> RescheduleAction.CATCH_UP_ONE_OFF
                isRecurring -> RescheduleAction.REARM_ONLY
                else -> RescheduleAction.DISABLE_ONE_OFF
            }
        }
        return RescheduleAction.REARM_ONLY
    }

    fun evaluateLateness(
            scheduledTimeMillis: Long,
            nowMillis: Long,
            sendIfMissed: Boolean,
            missedCutoffMinutes: Int,
            wasInexactAlarm: Boolean
    ): LatenessDecision {
        if (scheduledTimeMillis <= 0L) return LatenessDecision.SEND
        val diffMinutes = (nowMillis - scheduledTimeMillis).coerceAtLeast(0L) / 60_000L
        if (missedCutoffMinutes != SmsSchedule.CUTOFF_NO_LIMIT && diffMinutes > missedCutoffMinutes) {
            return LatenessDecision.SKIP_PAST_CUTOFF
        }
        if (!sendIfMissed) {
            val tolerance =
                    if (wasInexactAlarm) INEXACT_ALARM_TOLERANCE_MINUTES
                    else EXACT_ALARM_STRICT_TOLERANCE_MINUTES
            if (diffMinutes > tolerance) {
                return LatenessDecision.SKIP_STRICT_LATE
            }
        }
        return LatenessDecision.SEND
    }

    fun shouldCatchUpMissedAlarm(
            missedTimeMillis: Long,
            nowMillis: Long,
            sendIfMissed: Boolean,
            missedCutoffMinutes: Int,
            wasInexactAlarm: Boolean
    ): Boolean {
        if (!sendIfMissed && !wasInexactAlarm) return false
        val diffMinutes = (nowMillis - missedTimeMillis).coerceAtLeast(0L) / 60_000L
        if (missedCutoffMinutes != SmsSchedule.CUTOFF_NO_LIMIT && diffMinutes > missedCutoffMinutes) {
            return false
        }
        if (!sendIfMissed && wasInexactAlarm) {
            return diffMinutes <= INEXACT_ALARM_TOLERANCE_MINUTES
        }
        return true
    }

    fun isTransientRadioFailure(failureCodes: Map<String, Set<Int>>): Boolean =
            failureCodes.values.any { codes -> codes.any { it in TRANSIENT_RADIO_ERRORS } }

    fun isRateLimitFailure(failureCodes: Map<String, Set<Int>>): Boolean =
            failureCodes.values.any { codes -> RESULT_ERROR_LIMIT_EXCEEDED in codes }

    fun isPermanentFailureOnly(failureCodes: Map<String, Set<Int>>): Boolean {
        val allCodes = failureCodes.values.flatten()
        return allCodes.isNotEmpty() && allCodes.all { it in PERMANENT_ERRORS }
    }

    fun planRetry(
            failedCount: Int,
            unsentCount: Int,
            failureCodes: Map<String, Set<Int>>,
            attemptIndex: Int,
            anchorTimeMillis: Long,
            nowMillis: Long,
            sendIfMissed: Boolean,
            missedCutoffMinutes: Int,
            wasInexactAlarm: Boolean,
            nextOccurrenceMillis: Long = 0L
    ): RetryDecision {
        if (failedCount <= 0 || unsentCount > 0) return RetryDecision.GiveUp

        val strictExactWindow = !sendIfMissed && !wasInexactAlarm
        val baseDeadlineMillis =
                when {
                    strictExactWindow ->
                        anchorTimeMillis + EXACT_ALARM_STRICT_TOLERANCE_MINUTES * 60_000L
                    !sendIfMissed && wasInexactAlarm -> {
                        val inexactDeadline =
                                anchorTimeMillis + INEXACT_ALARM_TOLERANCE_MINUTES * 60_000L
                        if (missedCutoffMinutes == SmsSchedule.CUTOFF_NO_LIMIT) inexactDeadline
                        else minOf(inexactDeadline, anchorTimeMillis + missedCutoffMinutes.coerceAtLeast(1) * 60_000L)
                    }
                    missedCutoffMinutes == SmsSchedule.CUTOFF_NO_LIMIT ->
                        anchorTimeMillis + NO_LIMIT_MAX_RETRY_WINDOW_MS
                    else ->
                        anchorTimeMillis + missedCutoffMinutes.coerceAtLeast(1) * 60_000L
                }
        val deadlineMillis =
                if (nextOccurrenceMillis > 0L) {
                    minOf(baseDeadlineMillis, nextOccurrenceMillis - NEXT_OCCURRENCE_RETRY_BUFFER_MS)
                } else {
                    baseDeadlineMillis
                }

        if (isRateLimitFailure(failureCodes)) {
            if (attemptIndex >= MAX_RATE_LIMIT_ATTEMPTS) return RetryDecision.GiveUp
            // Ignore the strict 1-minute exact window here: rate-limit cooldowns come from
            // app pacing rather than a late alarm.
            val rateLimitBaseDeadline =
                    if (missedCutoffMinutes == SmsSchedule.CUTOFF_NO_LIMIT) {
                        anchorTimeMillis + NO_LIMIT_MAX_RETRY_WINDOW_MS
                    } else {
                        anchorTimeMillis + missedCutoffMinutes.coerceAtLeast(1) * 60_000L
                    }
            val rateLimitDeadline =
                    if (nextOccurrenceMillis > 0L) {
                        minOf(rateLimitBaseDeadline, nextOccurrenceMillis - NEXT_OCCURRENCE_RETRY_BUFFER_MS)
                    } else {
                        rateLimitBaseDeadline
                    }
            val remainingMillis = rateLimitDeadline - nowMillis
            if (remainingMillis < MIN_RATE_LIMIT_COOLDOWN_MS) return RetryDecision.GiveUp
            val baseDelayMs =
                    RATE_LIMIT_BACKOFF_MS[attemptIndex.coerceAtMost(RATE_LIMIT_BACKOFF_MS.lastIndex)]
            return RetryDecision.RetryAfter(minOf(baseDelayMs, remainingMillis), isTransient = true)
        }

        if (isTransientRadioFailure(failureCodes)) {
            if (attemptIndex >= MAX_TRANSIENT_ATTEMPTS) return RetryDecision.GiveUp
            val remainingMillis = deadlineMillis - nowMillis
            if (remainingMillis < MIN_FINAL_RETRY_DELAY_MS) return RetryDecision.GiveUp
            val baseDelayMs =
                    if (strictExactWindow) {
                        30_000L
                    } else {
                        TRANSIENT_BACKOFF_MS[attemptIndex.coerceAtMost(TRANSIENT_BACKOFF_MS.lastIndex)]
                    }
            return RetryDecision.RetryAfter(minOf(baseDelayMs, remainingMillis), isTransient = true)
        }

        if (isPermanentFailureOnly(failureCodes)) return RetryDecision.GiveUp

        if (attemptIndex >= NON_TRANSIENT_MAX_ATTEMPTS - 1) return RetryDecision.GiveUp
        val delayMs = NON_TRANSIENT_BACKOFF_MS[attemptIndex.coerceAtMost(NON_TRANSIENT_BACKOFF_MS.lastIndex)]
        return if (nextOccurrenceMillis > 0L) {
            val remainingMillis = deadlineMillis - nowMillis
            if (remainingMillis < MIN_FINAL_RETRY_DELAY_MS) RetryDecision.GiveUp
            else RetryDecision.RetryAfter(minOf(delayMs, remainingMillis), isTransient = false)
        } else {
            RetryDecision.RetryAfter(delayMs, isTransient = false)
        }
    }

    fun shouldDisableOneOffAfterRun(
            isRecurring: Boolean,
            outcome: SendRunOutcome,
            scheduledTimeMillis: Long = 0L,
            storedAlarmTimeMillis: Long = 0L
    ): Boolean =
            !isRecurring &&
                    outcome != SendRunOutcome.RETRY_SCHEDULED &&
                    outcome != SendRunOutcome.CANCELLED &&
                    !isOneOffRearmedByEdit(scheduledTimeMillis, storedAlarmTimeMillis)

    fun computeEffectiveLastSentAt(scheduledTimeMillis: Long, actualSendMillis: Long): Long =
            if (scheduledTimeMillis > 0L) {
                scheduledTimeMillis
            } else {
                actualSendMillis - (actualSendMillis % 60_000L)
            }
}
