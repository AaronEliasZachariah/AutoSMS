package com.elias.autosms.worker

import com.elias.autosms.data.SmsSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        // Inexact alarm + sendIfMissed=false still sends within cutoff
        assertEquals(
                LatenessDecision.SEND,
                SmsDeliveryPolicy.evaluateLateness(base, base + 12 * min, false, 120, true)
        )
        // Inexact alarm past cutoff skips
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
    fun computeEffectiveLastSentAtSnapsOnTimeAndFloorsDelayed() {
        val scheduled = 120 * 60_000L
        assertEquals(scheduled, SmsDeliveryPolicy.computeEffectiveLastSentAt(scheduled, scheduled + 12_345L))
        assertEquals(scheduled, SmsDeliveryPolicy.computeEffectiveLastSentAt(scheduled, scheduled - 5_000L))
        val delayed = scheduled + 15 * 60_000L + 42_123L
        assertEquals(scheduled + 15 * 60_000L, SmsDeliveryPolicy.computeEffectiveLastSentAt(scheduled, delayed))
        assertEquals(scheduled + 15 * 60_000L, SmsDeliveryPolicy.computeEffectiveLastSentAt(0L, delayed))
    }
}
