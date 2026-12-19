package com.elias.autosms.worker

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

        val multi = SendNotificationPolicy.planPostSend(
                scheduleId = 13L,
                notifyOnSend = true,
                showProgress = true,
                sentCount = 0,
                failedCount = 3
        )
        assertTrue(multi.cancelProgress)
        assertEquals(FinalNoticeKind.ALL_FAILED, multi.noticeKind)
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
