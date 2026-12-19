package com.elias.autosms.worker

import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.data.Recipient

/**
 * Pure Kotlin notification policy for post-send confirmations, failure/unconfirmed alerts,
 * progress notices, and reminder-mode notifications.
 */
enum class FinalNoticeKind {
    NONE,
    SENT_ALL,
    SENT_WITH_FAILURES,
    ALL_FAILED,
    UNCONFIRMED_ONLY,
    SENT_WITH_UNCONFIRMED
}

enum class SmsFailureReason {
    NO_SERVICE,
    RADIO_OFF,
    LIMIT_EXCEEDED,
    SHORT_CODE_BLOCKED,
    FDN_BLOCKED,
    GENERIC
}

sealed class DueNotificationPlan {
    data class Individual(
            val recipients: List<Recipient>,
            val useNotificationGroup: Boolean
    ) : DueNotificationPlan()

    data class IndividualWithOverflow(
            val individualRecipients: List<Recipient>,
            val overflowRecipients: List<Recipient>,
            val totalCount: Int,
            val overflowNamesSummary: String
    ) : DueNotificationPlan()
}

data class PostSendNotificationPlan(
        val cancelProgress: Boolean,
        val noticeKind: FinalNoticeKind,
        val sentChannelId: String,
        val sentTag: String,
        val sentNotificationId: Int,
        val progressTag: String,
        val progressNotificationId: Int
)

object SendNotificationPolicy {
    const val LEGACY_SENT_CHANNEL_ID = "sent_confirmations"
    const val SENT_CHANNEL_ID = "sent_confirmations_v2"
    const val FAILURE_CHANNEL_ID = "send_failures"
    const val PROGRESS_CHANNEL_ID = "send_progress"

    const val SENT_NOTIFICATION_ID = 1001
    const val PROGRESS_NOTIFICATION_ID = 1002
    const val SKIPPED_NOTIFICATION_ID = 1003
    const val INVALID_NUMBERS_NOTIFICATION_ID = 1004
    const val INEXACT_SKIP_NOTIFICATION_ID = 1005
    const val SUPERSEDED_RETRY_NOTIFICATION_ID = 1006

    /** Cap individual reminder-mode notifications below Android's 25/package limit. */
    const val MAX_INDIVIDUAL_DUE_NOTIFICATIONS = 20
    /** When > 20 recipients, post 19 individually + 1 summary opening the full in-app list. */
    const val MAX_INDIVIDUAL_WHEN_OVERFLOW = 19

    fun sentTagFor(scheduleId: Long): String = "sent_$scheduleId"

    fun progressTagFor(scheduleId: Long): String = "progress_$scheduleId"

    fun inexactSkipTagFor(scheduleId: Long): String = "inexact_skip_$scheduleId"

    fun supersededRetryTagFor(scheduleId: Long): String = "superseded_$scheduleId"

    fun dueGroupKeyFor(scheduleId: Long): String = "due_group_$scheduleId"

    fun planPostSend(
            scheduleId: Long,
            notifyOnSend: Boolean,
            showProgress: Boolean,
            sentCount: Int,
            failedCount: Int,
            unconfirmedCount: Int = 0
    ): PostSendNotificationPlan {
        val noticeKind =
                when {
                    failedCount > 0 && (sentCount > 0 || unconfirmedCount > 0) ->
                        FinalNoticeKind.SENT_WITH_FAILURES
                    failedCount > 0 -> FinalNoticeKind.ALL_FAILED
                    unconfirmedCount > 0 && sentCount > 0 -> FinalNoticeKind.SENT_WITH_UNCONFIRMED
                    unconfirmedCount > 0 -> FinalNoticeKind.UNCONFIRMED_ONLY
                    notifyOnSend && sentCount > 0 -> FinalNoticeKind.SENT_ALL
                    else -> FinalNoticeKind.NONE
                }
        val channelId =
                when (noticeKind) {
                    FinalNoticeKind.SENT_WITH_FAILURES,
                    FinalNoticeKind.ALL_FAILED,
                    FinalNoticeKind.UNCONFIRMED_ONLY,
                    FinalNoticeKind.SENT_WITH_UNCONFIRMED -> FAILURE_CHANNEL_ID
                    FinalNoticeKind.SENT_ALL,
                    FinalNoticeKind.NONE -> SENT_CHANNEL_ID
                }
        return PostSendNotificationPlan(
                cancelProgress = showProgress,
                noticeKind = noticeKind,
                sentChannelId = channelId,
                sentTag = sentTagFor(scheduleId),
                sentNotificationId = SENT_NOTIFICATION_ID,
                progressTag = progressTagFor(scheduleId),
                progressNotificationId = PROGRESS_NOTIFICATION_ID
        )
    }

    /** Maps a batch's SmsManager.RESULT_ERROR_* codes to the primary user-facing reason. */
    fun classifyFailureReason(failureCodes: Map<String, Set<Int>>): SmsFailureReason {
        val codes = failureCodes.values.flatten().toSet()
        return when {
            SmsDeliveryPolicy.RESULT_ERROR_LIMIT_EXCEEDED in codes -> SmsFailureReason.LIMIT_EXCEEDED
            SmsDeliveryPolicy.RESULT_ERROR_RADIO_OFF in codes -> SmsFailureReason.RADIO_OFF
            SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE in codes -> SmsFailureReason.NO_SERVICE
            SmsDeliveryPolicy.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED in codes ||
                    SmsDeliveryPolicy.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED in codes ->
                SmsFailureReason.SHORT_CODE_BLOCKED
            SmsDeliveryPolicy.RESULT_ERROR_FDN_CHECK_FAILURE in codes ->
                SmsFailureReason.FDN_BLOCKED
            else -> SmsFailureReason.GENERIC
        }
    }

    /**
     * Plans Reminder Mode notifications so large groups (> [MAX_INDIVIDUAL_DUE_NOTIFICATIONS])
     * post [MAX_INDIVIDUAL_WHEN_OVERFLOW] individual notifications plus a summary that opens the
     * in-app compose list for the rest, staying under Android's 25-notification cap.
     */
    fun planDueNotifications(recipients: List<Recipient>): DueNotificationPlan =
            if (recipients.size > MAX_INDIVIDUAL_DUE_NOTIFICATIONS) {
                val overflow = recipients.drop(MAX_INDIVIDUAL_WHEN_OVERFLOW)
                DueNotificationPlan.IndividualWithOverflow(
                        individualRecipients = recipients.take(MAX_INDIVIDUAL_WHEN_OVERFLOW),
                        overflowRecipients = overflow,
                        totalCount = recipients.size,
                        overflowNamesSummary = formatNamesSummary(overflow.map { it.name })
                )
            } else {
                DueNotificationPlan.Individual(
                        recipients = recipients,
                        useNotificationGroup = recipients.size > 1
                )
            }

    /**
     * Builds an `smsto:` URI string without percent-encoding `+` or leaving spaces/BiDi/DTMF.
     */
    fun buildSmsToUriString(phoneNumber: String): String {
        val cleaned = PhoneNumbers.sanitizeForStorage(phoneNumber)
        return "smsto:$cleaned"
    }

    /** Formats e.g. "Ann, Bob, Cy +12" so big groups stay readable. */
    fun formatNamesSummary(names: List<String>, maxShown: Int = 3): String {
        val limit = maxShown.coerceAtLeast(1)
        val shown = names.take(limit).joinToString(", ")
        return if (names.size > limit) "$shown +${names.size - limit}" else shown
    }
}
