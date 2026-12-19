package com.elias.autosms.worker

import com.elias.autosms.data.SmsSchedule
import java.util.concurrent.CancellationException as JavaCancellationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SmsDeliveryPolicyTest {

    @Test
    fun shouldUseExpeditedWorkOnlyOnApi31PlusWithoutDelay() {
        assertFalse(SmsDeliveryPolicy.shouldUseExpeditedWork(sdkInt = 24, initialDelayMs = 0L))
        assertFalse(SmsDeliveryPolicy.shouldUseExpeditedWork(sdkInt = 30, initialDelayMs = 0L))
        assertTrue(SmsDeliveryPolicy.shouldUseExpeditedWork(sdkInt = 31, initialDelayMs = 0L))
        assertTrue(SmsDeliveryPolicy.shouldUseExpeditedWork(sdkInt = 36, initialDelayMs = 0L))
        assertFalse(SmsDeliveryPolicy.shouldUseExpeditedWork(sdkInt = 34, initialDelayMs = 1L))
        assertFalse(SmsDeliveryPolicy.shouldUseExpeditedWork(sdkInt = 36, initialDelayMs = 60_000L))
    }

    @Test
    fun shouldSendDirectlyInReceiverRespectsRecipientCap() {
        assertFalse(SmsDeliveryPolicy.shouldSendDirectlyInReceiver(0))
        assertTrue(SmsDeliveryPolicy.shouldSendDirectlyInReceiver(1))
        assertTrue(SmsDeliveryPolicy.shouldSendDirectlyInReceiver(3))
        assertFalse(SmsDeliveryPolicy.shouldSendDirectlyInReceiver(4))
        assertFalse(SmsDeliveryPolicy.shouldSendDirectlyInReceiver(25))
    }

    @Test
    fun evaluateLatenessHandlesExactVsInexactAndCutoffs() {
        val base = 1_000_000_000L
        val min = 60_000L

        // No scheduled time -> always send
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(0L, base + 999 * min, false, 120, false)
        )
        // Exact alarm + sendIfMissed=false skips after 1 min
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(base, base + 1 * min, false, 120, false)
        )
        assertEquals(
                LatenessDecision.SKIP_STRICT_LATE,
                SmsDeliveryPolicy.evaluateLateness(base, base + 2 * min, false, 120, false)
        )
        // Inexact alarm + sendIfMissed=false sends within bounded 120-min tolerance, then skips
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(base, base + 20 * min, false, 120, true)
        )
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(base, base + 120 * min, false, 120, true)
        )
        assertEquals(
                LatenessDecision.SKIP_STRICT_LATE,
                SmsDeliveryPolicy.evaluateLateness(
                        base,
                        base + 121 * min,
                        false,
                        SmsSchedule.CUTOFF_NO_LIMIT,
                        true
                )
        )
        assertEquals(
                LatenessDecision.SKIP_STRICT_LATE,
                SmsDeliveryPolicy.evaluateLateness(
                        base,
                        base + 2 * 24 * 60 * min,
                        false,
                        SmsSchedule.CUTOFF_NO_LIMIT,
                        true
                )
        )
        // Inexact alarm past smaller finite cutoff skips
        assertEquals(
                LatenessDecision.SKIP_PAST_CUTOFF,
                SmsDeliveryPolicy.evaluateLateness(base, base + 11 * min, false, 10, true)
        )
        assertEquals(
                LatenessDecision.SKIP_PAST_CUTOFF,
                SmsDeliveryPolicy.evaluateLateness(base, base + 121 * min, false, 120, true)
        )
        // sendIfMissed=true respects cutoff
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(base, base + 120 * min, true, 120, false)
        )
        assertEquals(
                LatenessDecision.SKIP_PAST_CUTOFF,
                SmsDeliveryPolicy.evaluateLateness(base, base + 121 * min, true, 120, false)
        )
        // CUTOFF_NO_LIMIT allows late sends
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(
                        base,
                        base + 500 * min,
                        true,
                        SmsSchedule.CUTOFF_NO_LIMIT,
                        false
                )
        )
    }

    @Test
    fun shouldCatchUpMissedAlarmHandlesInexactAndExact() {
        val base = 1_000_000_000L
        val min = 60_000L

        assertFalse(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 5 * min, false, 120, false))
        assertTrue(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 5 * min, false, 120, true))
        assertTrue(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 120 * min, false, 120, true))
        assertFalse(
                SmsDeliveryPolicy.shouldCatchUpMissedAlarm(
                        base,
                        base + 121 * min,
                        false,
                        SmsSchedule.CUTOFF_NO_LIMIT,
                        true
                )
        )
        assertFalse(
                SmsDeliveryPolicy.shouldCatchUpMissedAlarm(
                        base,
                        base + 2 * 24 * 60 * min,
                        false,
                        SmsSchedule.CUTOFF_NO_LIMIT,
                        true
                )
        )
        assertFalse(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 11 * min, false, 10, true))
        assertFalse(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 121 * min, false, 120, true))
        assertTrue(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 120 * min, true, 120, false))
        assertFalse(SmsDeliveryPolicy.shouldCatchUpMissedAlarm(base, base + 121 * min, true, 120, false))
        assertTrue(
                SmsDeliveryPolicy.shouldCatchUpMissedAlarm(
                        base,
                        base + 999 * min,
                        true,
                        SmsSchedule.CUTOFF_NO_LIMIT,
                        false
                )
        )
    }

    @Test
    fun planRetryUsesTransientBackoffAcrossCutoffWindowAndClampsNearDeadline() {
        val anchor = 1_000_000_000L
        val noService = mapOf("0400000001" to setOf(SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE))
        val radioOff = mapOf("0400000001" to setOf(SmsDeliveryPolicy.RESULT_ERROR_RADIO_OFF))

        // Backoff progression: 1m, 2m, 4m, 5m, 10m, 10m...
        val expected = longArrayOf(60_000L, 120_000L, 240_000L, 300_000L, 600_000L, 600_000L)
        expected.forEachIndexed { attempt, expectedDelay ->
            val decision =
                    SmsDeliveryPolicy.planRetry(
                            failedCount = 1,
                            unsentCount = 0,
                            failureCodes = if (attempt % 2 == 0) noService else radioOff,
                            attemptIndex = attempt,
                            anchorTimeMillis = anchor,
                            nowMillis = anchor + attempt * 60_000L,
                            sendIfMissed = true,
                            missedCutoffMinutes = 120,
                            wasInexactAlarm = false
                    )
            assertTrue("Expected RetryAfter at attempt $attempt", decision is RetryDecision.RetryAfter)
            val retry = decision as RetryDecision.RetryAfter
            assertTrue(retry.isTransient)
            assertEquals(expectedDelay, retry.delayMs)
        }

        // Clamped when remaining window < base backoff (but >= 15s)
        val clamped =
                SmsDeliveryPolicy.planRetry(
                        failedCount = 1,
                        unsentCount = 0,
                        failureCodes = noService,
                        attemptIndex = 5,
                        anchorTimeMillis = anchor,
                        nowMillis = anchor + 120 * 60_000L - 45_000L,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                ) as RetryDecision.RetryAfter
        assertEquals(45_000L, clamped.delayMs)

        // Gives up when < 15s remain before cutoff
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        failedCount = 1,
                        unsentCount = 0,
                        failureCodes = noService,
                        attemptIndex = 5,
                        anchorTimeMillis = anchor,
                        nowMillis = anchor + 120 * 60_000L - 10_000L,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
    }

    @Test
    fun planRetryRespectsNoLimitCapStrictWindowAndNonTransientLimit() {
        val anchor = 1_000_000_000L
        val noService = mapOf("0400000001" to setOf(SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE))
        val genericFailure = mapOf("0400000001" to setOf(1))

        // CUTOFF_NO_LIMIT capped at 6h
        assertTrue(
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 4, anchor, anchor + 5 * 60 * 60_000L,
                        true, SmsSchedule.CUTOFF_NO_LIMIT, false
                ) is RetryDecision.RetryAfter
        )
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 4, anchor, anchor + 6 * 60 * 60_000L - 5_000L,
                        true, SmsSchedule.CUTOFF_NO_LIMIT, false
                )
        )

        // Exact + sendIfMissed=false uses strict 1-min window with 30s retry
        val strictRetry =
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 0, anchor, anchor,
                        false, 120, false
                ) as RetryDecision.RetryAfter
        assertEquals(30_000L, strictRetry.delayMs)
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 1, anchor, anchor + 50_000L,
                        false, 120, false
                )
        )

        // Non-transient stops after 3 total attempts (attemptIndex 0, 1 retry; 2 gives up)
        assertEquals(
                RetryDecision.RetryAfter(30_000L, isTransient = false),
                SmsDeliveryPolicy.planRetry(1, 0, genericFailure, 0, anchor, anchor, true, 120, false)
        )
        assertEquals(
                RetryDecision.RetryAfter(60_000L, isTransient = false),
                SmsDeliveryPolicy.planRetry(1, 0, genericFailure, 1, anchor, anchor, true, 120, false)
        )
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(1, 0, genericFailure, 2, anchor, anchor, true, 120, false)
        )

        // unsentCount > 0 or failedCount == 0 always gives up
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(1, 1, noService, 0, anchor, anchor, true, 120, false)
        )
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(0, 0, emptyMap(), 0, anchor, anchor, true, 120, false)
        )
    }

    @Test
    fun shouldDisableOneOffAfterRunCoversAllOutcomes() {
        SendRunOutcome.values().forEach { outcome ->
            assertFalse(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = true, outcome = outcome))
        }
        assertFalse(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.RETRY_SCHEDULED))
        assertFalse(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.CANCELLED))
        assertTrue(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.SENT))
        assertTrue(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.UNCONFIRMED))
        assertTrue(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.FALLBACK_NOTIFIED))
        assertTrue(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.SKIPPED_LATE))
        assertTrue(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.SKIPPED_GROUP_MISSING))
        assertTrue(SmsDeliveryPolicy.shouldDisableOneOffAfterRun(isRecurring = false, outcome = SendRunOutcome.PERMANENT_FAILURE))
    }

    @Test
    fun planRetryHandlesRateLimitCooldownAndPermanentErrors() {
        val anchor = 1_000_000_000L
        val limitExceeded = mapOf("0400000001" to setOf(SmsDeliveryPolicy.RESULT_ERROR_LIMIT_EXCEEDED))

        val first =
                SmsDeliveryPolicy.planRetry(1, 0, limitExceeded, 0, anchor, anchor, true, 120, false)
                        as RetryDecision.RetryAfter
        assertTrue(first.isTransient)
        assertEquals(65_000L, first.delayMs)

        // Strict exact schedule (sendIfMissed = false) still retries rate-limit cooldowns.
        val strictRateLimit =
                SmsDeliveryPolicy.planRetry(
                        failedCount = 1,
                        unsentCount = 0,
                        failureCodes = limitExceeded,
                        attemptIndex = 0,
                        anchorTimeMillis = anchor,
                        nowMillis = anchor,
                        sendIfMissed = false,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                ) as RetryDecision.RetryAfter
        assertTrue(strictRateLimit.isTransient)
        assertEquals(65_000L, strictRateLimit.delayMs)

        // Strict rate-limit retry still respects MAX_RATE_LIMIT_ATTEMPTS and nextOccurrenceMillis.
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        failedCount = 1,
                        unsentCount = 0,
                        failureCodes = limitExceeded,
                        attemptIndex = SmsDeliveryPolicy.MAX_RATE_LIMIT_ATTEMPTS,
                        anchorTimeMillis = anchor,
                        nowMillis = anchor,
                        sendIfMissed = false,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        failedCount = 1,
                        unsentCount = 0,
                        failureCodes = limitExceeded,
                        attemptIndex = 0,
                        anchorTimeMillis = anchor,
                        nowMillis = anchor,
                        sendIfMissed = false,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false,
                        nextOccurrenceMillis = anchor + 90_000L
                )
        )

        // Stops when remaining window is shorter than minimum 60s rate-limit cooldown.
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, limitExceeded, 1, anchor, anchor + 120 * 60_000L - 30_000L, true, 120, false
                )
        )

        // Permanent errors give up immediately on attempt 0.
        for (code in listOf(
                SmsDeliveryPolicy.RESULT_ERROR_FDN_CHECK_FAILURE,
                SmsDeliveryPolicy.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED,
                SmsDeliveryPolicy.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED
        )) {
            assertEquals(
                    RetryDecision.GiveUp,
                    SmsDeliveryPolicy.planRetry(
                            1, 0, mapOf("12345" to setOf(code)), 0, anchor, anchor, true, 120, false
                    )
            )
        }
    }

    @Test
    fun computeEffectiveLastSentAtAlwaysAnchorsToScheduledSlot() {
        val scheduled = 120 * 60_000L
        assertEquals(scheduled, SmsDeliveryPolicy.computeEffectiveLastSentAt(scheduled, scheduled + 12_345L))
        assertEquals(scheduled, SmsDeliveryPolicy.computeEffectiveLastSentAt(scheduled, scheduled - 5_000L))
        val delayed = scheduled + 15 * 60_000L + 42_123L
        assertEquals(scheduled, SmsDeliveryPolicy.computeEffectiveLastSentAt(scheduled, delayed))
        assertEquals(scheduled + 15 * 60_000L, SmsDeliveryPolicy.computeEffectiveLastSentAt(0L, delayed))
    }

    @Test
    fun occurrenceRunIdUsesScheduleAndTimestampOrFallback() {
        assertEquals("42@1700000000000", SmsDeliveryPolicy.occurrenceRunId(42L, 1_700_000_000_000L, "fb"))
        assertEquals("fb", SmsDeliveryPolicy.occurrenceRunId(42L, 0L, "fb"))
        assertEquals("fb", SmsDeliveryPolicy.occurrenceRunId(42L, -10L, "fb"))
    }

    @Test
    fun directSendTimeoutsGiveRadioRoomBeforeWakeLockExpires() {
        assertEquals(20_000L, SmsDeliveryPolicy.DIRECT_SEND_CALLBACK_TIMEOUT_MS)
        assertEquals(30_000L, SmsDeliveryPolicy.DIRECT_SEND_WAKE_LOCK_TIMEOUT_MS)
        assertTrue(SmsDeliveryPolicy.DIRECT_SEND_WAKE_LOCK_TIMEOUT_MS > SmsDeliveryPolicy.DIRECT_SEND_CALLBACK_TIMEOUT_MS)
    }

    @Test
    fun decideRescheduleActionProtectsFiredInFlightAndRebootPendingRetry() {
        val now = 1_000_000_000L
        val past = now - 5 * 60_000L
        val future = now + 50 * 60_000L

        // Pending retry on recurring schedule after reboot always re-arms next alarm, even if stored > now.
        assertEquals(
                RescheduleAction.REARM_ONLY,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = true,
                        storedAlarmTimeMillis = future,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = true,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.NO_OP,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = false,
                        storedAlarmTimeMillis = future,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = true,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )

        // Direct send currently in flight in this process -> do nothing (never double-send).
        assertEquals(
                RescheduleAction.NO_OP,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = true,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = past,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = true,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.NO_OP,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = false,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = past,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = true,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )

        // Already fired occurrence (e.g. killed after fired marker committed) never catches up again.
        assertEquals(
                RescheduleAction.REARM_ONLY,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = true,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = past,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.DISABLE_ONE_OFF,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = false,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = past,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )

        // Genuinely missed alarm (fired marker != stored alarm time) catches up or skips.
        assertEquals(
                RescheduleAction.CATCH_UP_AND_REARM,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = true,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = past - 3_600_000L,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.CATCH_UP_ONE_OFF,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = false,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.REARM_ONLY,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = true,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = false,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.DISABLE_ONE_OFF,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = false,
                        storedAlarmTimeMillis = past,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = false,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )

        // Future or unset alarm simply re-arms.
        assertEquals(
                RescheduleAction.REARM_ONLY,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = true,
                        storedAlarmTimeMillis = future,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
        assertEquals(
                RescheduleAction.REARM_ONLY,
                SmsDeliveryPolicy.decideRescheduleAction(
                        isRecurring = false,
                        storedAlarmTimeMillis = 0L,
                        firedAlarmTimeMillis = 0L,
                        nowMillis = now,
                        hasPendingWork = false,
                        isInFlightInProcess = false,
                        sendIfMissed = true,
                        missedCutoffMinutes = 120,
                        wasInexactAlarm = false
                )
        )
    }

    @Test
    fun planRetryBoundsInexactStrictToleranceAndCapsBeforeNextOccurrence() {
        val anchor = 1_000_000_000L
        val min = 60_000L
        val noService = mapOf("0400000001" to setOf(SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE))
        val genericFailure = mapOf("0400000001" to setOf(SmsDeliveryPolicy.RESULT_ERROR_GENERIC_FAILURE))

        // !sendIfMissed + wasInexactAlarm is bounded to 120 min even when cutoff is NO_LIMIT.
        val clampedInexact =
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 0, anchor, anchor + 119 * min + 20_000L,
                        sendIfMissed = false,
                        missedCutoffMinutes = SmsSchedule.CUTOFF_NO_LIMIT,
                        wasInexactAlarm = true
                ) as RetryDecision.RetryAfter
        assertEquals(40_000L, clampedInexact.delayMs)
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 0, anchor, anchor + 120 * min - 10_000L,
                        sendIfMissed = false,
                        missedCutoffMinutes = SmsSchedule.CUTOFF_NO_LIMIT,
                        wasInexactAlarm = true
                )
        )

        // Smaller finite cutoff still wins over 120 min inexact tolerance.
        val smallerCutoff =
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 0, anchor, anchor + 9 * min + 30_000L,
                        sendIfMissed = false,
                        missedCutoffMinutes = 10,
                        wasInexactAlarm = true
                ) as RetryDecision.RetryAfter
        assertEquals(30_000L, smallerCutoff.delayMs)

        // Hourly schedule with NO_LIMIT caps retries at nextOccurrence - 60s.
        val nextHourly = anchor + 60 * min
        val clampedHourly =
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 4, anchor, anchor + 58 * min + 20_000L,
                        sendIfMissed = true,
                        missedCutoffMinutes = SmsSchedule.CUTOFF_NO_LIMIT,
                        wasInexactAlarm = false,
                        nextOccurrenceMillis = nextHourly
                ) as RetryDecision.RetryAfter
        assertEquals(40_000L, clampedHourly.delayMs)
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 4, anchor, anchor + 59 * min - 10_000L,
                        sendIfMissed = true,
                        missedCutoffMinutes = SmsSchedule.CUTOFF_NO_LIMIT,
                        wasInexactAlarm = false,
                        nextOccurrenceMillis = nextHourly
                )
        )

        // Non-transient retry also gives up when nextOccurrence - 60s is too close.
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, genericFailure, 0, anchor, anchor + 59 * min - 5_000L,
                        sendIfMissed = true,
                        missedCutoffMinutes = SmsSchedule.CUTOFF_NO_LIMIT,
                        wasInexactAlarm = false,
                        nextOccurrenceMillis = nextHourly
                )
        )

        // Daily schedule with NO_LIMIT still hits the 6h cap before next occurrence.
        val nextDaily = anchor + 24 * 60 * min
        assertEquals(
                RetryDecision.GiveUp,
                SmsDeliveryPolicy.planRetry(
                        1, 0, noService, 4, anchor, anchor + 6 * 60 * min - 5_000L,
                        sendIfMissed = true,
                        missedCutoffMinutes = SmsSchedule.CUTOFF_NO_LIMIT,
                        wasInexactAlarm = false,
                        nextOccurrenceMillis = nextDaily
                )
        )
    }

    @Test
    fun directBackstopDelayAndCancellationCoverAllOutcomes() {
        assertEquals(90_000L, SmsDeliveryPolicy.DIRECT_BACKSTOP_DELAY_MS)
        assertTrue(
                SmsDeliveryPolicy.DIRECT_BACKSTOP_DELAY_MS >
                        SmsDeliveryPolicy.DIRECT_SEND_WAKE_LOCK_TIMEOUT_MS
        )
        assertFalse(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.RETRY_SCHEDULED))
        assertFalse(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.CANCELLED))
        assertTrue(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.SENT))
        assertTrue(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.UNCONFIRMED))
        assertTrue(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.FALLBACK_NOTIFIED))
        assertTrue(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.SKIPPED_LATE))
        assertTrue(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.SKIPPED_GROUP_MISSING))
        assertTrue(SmsDeliveryPolicy.shouldCancelDirectBackstop(SendRunOutcome.PERMANENT_FAILURE))
    }

    @Test
    fun oneOffEditGuardPreventsDisablingRearmedSchedule() {
        val scheduled = 1_000_000_000L
        val tomorrow = scheduled + 24 * 60 * 60_000L
        val earlier = scheduled - 60 * 60_000L

        assertFalse(SmsDeliveryPolicy.isOneOffRearmedByEdit(scheduled, scheduled))
        assertFalse(SmsDeliveryPolicy.isOneOffRearmedByEdit(scheduled, 0L))
        assertFalse(SmsDeliveryPolicy.isOneOffRearmedByEdit(0L, tomorrow))
        assertTrue(SmsDeliveryPolicy.isOneOffRearmedByEdit(scheduled, tomorrow))
        assertTrue(SmsDeliveryPolicy.isOneOffRearmedByEdit(scheduled, earlier))

        assertTrue(
                SmsDeliveryPolicy.shouldDisableOneOffAfterRun(
                        isRecurring = false,
                        outcome = SendRunOutcome.SENT,
                        scheduledTimeMillis = scheduled,
                        storedAlarmTimeMillis = scheduled
                )
        )
        assertTrue(
                SmsDeliveryPolicy.shouldDisableOneOffAfterRun(
                        isRecurring = false,
                        outcome = SendRunOutcome.SKIPPED_LATE,
                        scheduledTimeMillis = scheduled,
                        storedAlarmTimeMillis = 0L
                )
        )
        assertFalse(
                SmsDeliveryPolicy.shouldDisableOneOffAfterRun(
                        isRecurring = false,
                        outcome = SendRunOutcome.SENT,
                        scheduledTimeMillis = scheduled,
                        storedAlarmTimeMillis = tomorrow
                )
        )
        assertFalse(
                SmsDeliveryPolicy.shouldDisableOneOffAfterRun(
                        isRecurring = false,
                        outcome = SendRunOutcome.SKIPPED_LATE,
                        scheduledTimeMillis = scheduled,
                        storedAlarmTimeMillis = earlier
                )
        )
    }

    @Test
    fun shouldNotifyInexactLateSkipCoversAllCombinations() {
        assertFalse(SmsDeliveryPolicy.shouldNotifyInexactLateSkip(LatenessDecision.SEND, false))
        assertFalse(SmsDeliveryPolicy.shouldNotifyInexactLateSkip(LatenessDecision.SEND, true))
        assertFalse(SmsDeliveryPolicy.shouldNotifyInexactLateSkip(LatenessDecision.SKIP_STRICT_LATE, false))
        assertFalse(SmsDeliveryPolicy.shouldNotifyInexactLateSkip(LatenessDecision.SKIP_PAST_CUTOFF, false))
        assertTrue(SmsDeliveryPolicy.shouldNotifyInexactLateSkip(LatenessDecision.SKIP_STRICT_LATE, true))
        assertTrue(SmsDeliveryPolicy.shouldNotifyInexactLateSkip(LatenessDecision.SKIP_PAST_CUTOFF, true))
    }

    @Test
    fun runIdTagRoundTripAndInspectExistingWorkDecisions() {
        val tag = SmsDeliveryPolicy.runIdTag("7@1700000000000")
        assertEquals("run_id:7@1700000000000", tag)
        assertEquals("7@1700000000000", SmsDeliveryPolicy.parseRunIdTag(tag))
        assertNull(SmsDeliveryPolicy.parseRunIdTag("run_id:"))
        assertNull(SmsDeliveryPolicy.parseRunIdTag("other:123"))

        assertEquals(
                ExistingWorkDecision.PROCEED,
                SmsDeliveryPolicy.inspectExistingWork("7@200", emptyList())
        )
        assertEquals(
                ExistingWorkDecision.PROCEED,
                SmsDeliveryPolicy.inspectExistingWork(
                        "7@200",
                        listOf(ActiveWorkSummary(isRunning = false, runId = "7@200"))
                )
        )
        assertEquals(
                ExistingWorkDecision.SKIP_SAME_RUN_RUNNING,
                SmsDeliveryPolicy.inspectExistingWork(
                        "7@200",
                        listOf(ActiveWorkSummary(isRunning = true, runId = "7@200"))
                )
        )
        assertEquals(
                ExistingWorkDecision.NOTIFY_SUPERSEDED_AND_PROCEED,
                SmsDeliveryPolicy.inspectExistingWork(
                        "7@200",
                        listOf(ActiveWorkSummary(isRunning = false, runId = "7@100"))
                )
        )
        assertEquals(
                ExistingWorkDecision.NOTIFY_SUPERSEDED_AND_PROCEED,
                SmsDeliveryPolicy.inspectExistingWork(
                        "7@200",
                        listOf(ActiveWorkSummary(isRunning = true, runId = "7@100"))
                )
        )
        assertEquals(
                ExistingWorkDecision.NOTIFY_SUPERSEDED_AND_PROCEED,
                SmsDeliveryPolicy.inspectExistingWork(
                        "7@200",
                        listOf(ActiveWorkSummary(isRunning = false, runId = null))
                )
        )
    }

    @Test
    fun awaitBoundedHandlesSuccessTimeoutFutureCancelCallerCancelAndErrors() = runBlocking {
        val errors = mutableListOf<String>()
        val ok =
                SmsDeliveryPolicy.awaitBounded(timeoutMs = 500L, onError = { msg, _ -> errors += msg }) {
                    "done"
                }
        assertEquals("done", ok)
        assertTrue(errors.isEmpty())

        val timedOut =
                SmsDeliveryPolicy.awaitBounded(timeoutMs = 30L, onError = { msg, _ -> errors += msg }) {
                    delay(500L)
                    "late"
                }
        assertNull(timedOut)
        assertEquals(1, errors.size)

        val futureCancelled =
                SmsDeliveryPolicy.awaitBounded<String>(
                        timeoutMs = 500L,
                        onError = { msg, _ -> errors += msg }
                ) {
                    throw JavaCancellationException("operation future cancelled")
                }
        assertNull(futureCancelled)
        assertEquals(2, errors.size)

        val failed =
                SmsDeliveryPolicy.awaitBounded<String>(
                        timeoutMs = 500L,
                        onError = { msg, _ -> errors += msg }
                ) {
                    throw IllegalStateException("db busy")
                }
        assertNull(failed)
        assertEquals(3, errors.size)

        val started = CompletableDeferred<Unit>()
        val deferred =
                async {
                    try {
                        SmsDeliveryPolicy.awaitBounded<String>(timeoutMs = 5_000L) {
                            started.complete(Unit)
                            delay(5_000L)
                            "never"
                        }
                        fail("Expected CancellationException when caller coroutine is cancelled")
                    } catch (e: CancellationException) {
                        "cancelled"
                    }
                }
        started.await()
        deferred.cancel()
        try {
            deferred.await()
            fail("Expected deferred to be cancelled")
        } catch (_: CancellationException) {
            // Expected
        }
    }

    @Test fun delayedWorkCannotSendEditedOneOffOrOvertakeNewerRun() {
        assertTrue(SmsDeliveryPolicy.staleRun(100, 200, 100, false))
        assertTrue(SmsDeliveryPolicy.staleRun(100, 0, 0, false))
        assertFalse(SmsDeliveryPolicy.staleRun(100, 100, 100, false))
        assertFalse(SmsDeliveryPolicy.staleRun(100, 200, 100, true))
        assertTrue(SmsDeliveryPolicy.staleRun(100, 300, 200, true))
    }
}
