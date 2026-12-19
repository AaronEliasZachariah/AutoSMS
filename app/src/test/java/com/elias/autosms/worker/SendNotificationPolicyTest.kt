package com.elias.autosms.worker

import com.elias.autosms.data.Recipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendNotificationPolicyTest {

    @Test
    fun singleRecipientNotifyOnPostsSentNoticeWithoutCancellingProgress() {
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = 42L,
                notifyOnSend = true,
                showProgress = false,
                sentCount = 1,
                failedCount = 0
        )
        assertFalse(plan.cancelProgress)
        assertEquals(FinalNoticeKind.SENT_ALL, plan.noticeKind)
        assertEquals(SendNotificationPolicy.SENT_CHANNEL_ID, plan.sentChannelId)
        assertEquals("sent_42", plan.sentTag)
        assertEquals(SendNotificationPolicy.SENT_NOTIFICATION_ID, plan.sentNotificationId)
    }

    @Test
    fun singleRecipientNotifyOffPostsNothingWhenAllSent() {
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = 7L,
                notifyOnSend = false,
                showProgress = false,
                sentCount = 1,
                failedCount = 0
        )
        assertFalse(plan.cancelProgress)
        assertEquals(FinalNoticeKind.NONE, plan.noticeKind)
    }

    @Test
    fun multiRecipientNotifyOnCancelsProgressAndPostsSeparateSentNotice() {
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = 9L,
                notifyOnSend = true,
                showProgress = true,
                sentCount = 4,
                failedCount = 0
        )
        assertTrue(plan.cancelProgress)
        assertEquals(FinalNoticeKind.SENT_ALL, plan.noticeKind)
        assertNotEquals(plan.sentTag, plan.progressTag)
        assertNotEquals(plan.sentNotificationId, plan.progressNotificationId)
        assertNotEquals(SendNotificationPolicy.LEGACY_SENT_CHANNEL_ID, plan.sentChannelId)
        assertNotEquals(SendNotificationPolicy.PROGRESS_CHANNEL_ID, plan.sentChannelId)
    }

    @Test
    fun multiRecipientNotifyOffCancelsProgressAndPostsNothingWhenAllSent() {
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = 10L,
                notifyOnSend = false,
                showProgress = true,
                sentCount = 3,
                failedCount = 0
        )
        assertTrue(plan.cancelProgress)
        assertEquals(FinalNoticeKind.NONE, plan.noticeKind)
    }

    @Test
    fun partialFailureAlwaysNotifiesEvenWhenNotifyOnSendIsOff() {
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = 11L,
                notifyOnSend = false,
                showProgress = true,
                sentCount = 2,
                failedCount = 1
        )
        assertTrue(plan.cancelProgress)
        assertEquals(FinalNoticeKind.SENT_WITH_FAILURES, plan.noticeKind)
        assertEquals(SendNotificationPolicy.FAILURE_CHANNEL_ID, plan.sentChannelId)
    }

    @Test
    fun allFailedAlwaysNotifiesEvenWhenNotifyOnSendIsOff() {
        val single = SendNotificationPolicy.planPostSend(
                scheduleId = 12L,
                notifyOnSend = false,
                showProgress = false,
                sentCount = 0,
                failedCount = 1
        )
        assertFalse(single.cancelProgress)
        assertEquals(FinalNoticeKind.ALL_FAILED, single.noticeKind)
        assertEquals(SendNotificationPolicy.FAILURE_CHANNEL_ID, single.sentChannelId)

        val multi = SendNotificationPolicy.planPostSend(
                scheduleId = 13L,
                notifyOnSend = true,
                showProgress = true,
                sentCount = 0,
                failedCount = 3
        )
        assertTrue(multi.cancelProgress)
        assertEquals(FinalNoticeKind.ALL_FAILED, multi.noticeKind)
        assertEquals(SendNotificationPolicy.FAILURE_CHANNEL_ID, multi.sentChannelId)
    }

    @Test
    fun unconfirmedAlwaysNotifiesOnFailureChannelEvenWhenNotifyOnSendIsOff() {
        val onlyUnconfirmed = SendNotificationPolicy.planPostSend(
                scheduleId = 15L,
                notifyOnSend = false,
                showProgress = true,
                sentCount = 0,
                failedCount = 0,
                unconfirmedCount = 2
        )
        assertTrue(onlyUnconfirmed.cancelProgress)
        assertEquals(FinalNoticeKind.UNCONFIRMED_ONLY, onlyUnconfirmed.noticeKind)
        assertEquals(SendNotificationPolicy.FAILURE_CHANNEL_ID, onlyUnconfirmed.sentChannelId)

        val mixed = SendNotificationPolicy.planPostSend(
                scheduleId = 16L,
                notifyOnSend = false,
                showProgress = true,
                sentCount = 3,
                failedCount = 0,
                unconfirmedCount = 1
        )
        assertTrue(mixed.cancelProgress)
        assertEquals(FinalNoticeKind.SENT_WITH_UNCONFIRMED, mixed.noticeKind)
        assertEquals(SendNotificationPolicy.FAILURE_CHANNEL_ID, mixed.sentChannelId)
    }

    @Test
    fun classifyFailureReasonCoversAllSmsManagerCodes() {
        assertEquals(
                SmsFailureReason.NO_SERVICE,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE))
                )
        )
        assertEquals(
                SmsFailureReason.RADIO_OFF,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_RADIO_OFF))
                )
        )
        assertEquals(
                SmsFailureReason.LIMIT_EXCEEDED,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_LIMIT_EXCEEDED))
                )
        )
        assertEquals(
                SmsFailureReason.SHORT_CODE_BLOCKED,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED))
                )
        )
        assertEquals(
                SmsFailureReason.SHORT_CODE_BLOCKED,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED))
                )
        )
        assertEquals(
                SmsFailureReason.FDN_BLOCKED,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_FDN_CHECK_FAILURE))
                )
        )
        assertEquals(
                SmsFailureReason.GENERIC,
                SendNotificationPolicy.classifyFailureReason(
                        mapOf("1" to setOf(SmsDeliveryPolicy.RESULT_ERROR_GENERIC_FAILURE))
                )
        )
    }

    @Test
    fun buildSmsToUriStringPreservesPlusAndStripsBidiSpacesAndDtmf() {
        assertEquals(
                "smsto:+61412345678",
                SendNotificationPolicy.buildSmsToUriString("\u202A+61\u00A0412 345 678;123\u202C")
        )
        assertEquals(
                "smsto:0412345678",
                SendNotificationPolicy.buildSmsToUriString("0412-345-678")
        )
    }

    @Test
    fun planDueNotificationsPostsNineteenPlusOverflowAndGroupsMultiRecipient() {
        val one = listOf(Recipient("A", "1"))
        val p1 = SendNotificationPolicy.planDueNotifications(one) as DueNotificationPlan.Individual
        assertEquals(1, p1.recipients.size)
        assertFalse(p1.useNotificationGroup)

        val twenty = (1..20).map { Recipient("P$it", "04000000${it.toString().padStart(2, '0')}") }
        val p20 = SendNotificationPolicy.planDueNotifications(twenty) as DueNotificationPlan.Individual
        assertEquals(20, p20.recipients.size)
        assertTrue(p20.useNotificationGroup)

        val twentyOne = twenty + Recipient("P21", "0400000021")
        val p21 =
                SendNotificationPolicy.planDueNotifications(twentyOne)
                        as DueNotificationPlan.IndividualWithOverflow
        assertEquals(19, p21.individualRecipients.size)
        assertEquals(2, p21.overflowRecipients.size)
        assertEquals(21, p21.totalCount)
        assertEquals("P20, P21", p21.overflowNamesSummary)

        val thirtyFive = (1..35).map { Recipient("P$it", "04000000${it.toString().padStart(2, '0')}") }
        val p35 =
                SendNotificationPolicy.planDueNotifications(thirtyFive)
                        as DueNotificationPlan.IndividualWithOverflow
        assertEquals(19, p35.individualRecipients.size)
        assertEquals(16, p35.overflowRecipients.size)
        assertEquals(35, p35.totalCount)
        assertEquals("P20, P21, P22 +13", p35.overflowNamesSummary)
    }

    @Test
    fun zeroSentAndZeroFailedCancelsProgressWithoutSentNotice() {
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = 14L,
                notifyOnSend = true,
                showProgress = true,
                sentCount = 0,
                failedCount = 0
        )
        assertTrue(plan.cancelProgress)
        assertEquals(FinalNoticeKind.NONE, plan.noticeKind)
    }

    @Test
    fun channelAndNotificationIdsAreDistinct() {
        assertNotEquals(
                SendNotificationPolicy.LEGACY_SENT_CHANNEL_ID,
                SendNotificationPolicy.SENT_CHANNEL_ID
        )
        assertNotEquals(
                SendNotificationPolicy.PROGRESS_CHANNEL_ID,
                SendNotificationPolicy.SENT_CHANNEL_ID
        )
        assertNotEquals(
                SendNotificationPolicy.FAILURE_CHANNEL_ID,
                SendNotificationPolicy.SENT_CHANNEL_ID
        )
        assertNotEquals(
                SendNotificationPolicy.FAILURE_CHANNEL_ID,
                SendNotificationPolicy.PROGRESS_CHANNEL_ID
        )
        assertNotEquals(
                SendNotificationPolicy.SENT_NOTIFICATION_ID,
                SendNotificationPolicy.PROGRESS_NOTIFICATION_ID
        )
        assertNotEquals(
                SendNotificationPolicy.SENT_NOTIFICATION_ID,
                SendNotificationPolicy.SKIPPED_NOTIFICATION_ID
        )
        assertNotEquals(
                SendNotificationPolicy.PROGRESS_NOTIFICATION_ID,
                SendNotificationPolicy.SKIPPED_NOTIFICATION_ID
        )
        assertNotEquals(
                SendNotificationPolicy.INVALID_NUMBERS_NOTIFICATION_ID,
                SendNotificationPolicy.SENT_NOTIFICATION_ID
        )
        assertNotEquals(
                SendNotificationPolicy.INVALID_NUMBERS_NOTIFICATION_ID,
                SendNotificationPolicy.PROGRESS_NOTIFICATION_ID
        )
        assertNotEquals(
                SendNotificationPolicy.INVALID_NUMBERS_NOTIFICATION_ID,
                SendNotificationPolicy.SKIPPED_NOTIFICATION_ID
        )
        val allIds = listOf(
                SendNotificationPolicy.SENT_NOTIFICATION_ID,
                SendNotificationPolicy.PROGRESS_NOTIFICATION_ID,
                SendNotificationPolicy.SKIPPED_NOTIFICATION_ID,
                SendNotificationPolicy.INVALID_NUMBERS_NOTIFICATION_ID,
                SendNotificationPolicy.INEXACT_SKIP_NOTIFICATION_ID,
                SendNotificationPolicy.SUPERSEDED_RETRY_NOTIFICATION_ID
        )
        assertEquals(allIds.size, allIds.toSet().size)
        assertEquals("inexact_skip_42", SendNotificationPolicy.inexactSkipTagFor(42L))
        assertEquals("superseded_42", SendNotificationPolicy.supersededRetryTagFor(42L))
        assertNotEquals(
                SendNotificationPolicy.inexactSkipTagFor(42L),
                SendNotificationPolicy.supersededRetryTagFor(42L)
        )
        assertNotEquals(
                SendNotificationPolicy.inexactSkipTagFor(42L),
                SendNotificationPolicy.sentTagFor(42L)
        )
        assertNotEquals(
                SendNotificationPolicy.supersededRetryTagFor(42L),
                SendNotificationPolicy.sentTagFor(42L)
        )
    }

    @Test
    fun formatNamesSummaryHandlesEmptySmallAndLargeLists() {
        assertEquals("", SendNotificationPolicy.formatNamesSummary(emptyList()))
        assertEquals("Ann", SendNotificationPolicy.formatNamesSummary(listOf("Ann")))
        assertEquals("Ann, Bob, Cy", SendNotificationPolicy.formatNamesSummary(listOf("Ann", "Bob", "Cy")))
        assertEquals(
                "Ann, Bob, Cy +2",
                SendNotificationPolicy.formatNamesSummary(listOf("Ann", "Bob", "Cy", "Dan", "Eve"))
        )
    }
}
