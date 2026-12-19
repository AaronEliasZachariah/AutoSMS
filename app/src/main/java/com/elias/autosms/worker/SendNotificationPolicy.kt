package com.elias.autosms.worker

/**
 * Pure Kotlin notification policy for post-send confirmations and progress notices.
 *
 * Ensures:
 * - Sent confirmations use a dedicated channel ID ([SENT_CHANNEL_ID]) created with
 *   DEFAULT importance (migrated off the legacy LOW-importance channel, since Android 8+
 *   never raises the importance of an existing channel).
 * - Ongoing progress notices and final sent confirmations use distinct tags and
 *   notification IDs so cancelling or updating progress never wipes or silences the
 *   final "Sent to X" confirmation.
 */
enum class FinalNoticeKind {
    NONE,
    SENT_ALL,
    SENT_WITH_FAILURES,
    ALL_FAILED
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
    const val PROGRESS_CHANNEL_ID = "send_progress"

    const val SENT_NOTIFICATION_ID = 1001
    const val PROGRESS_NOTIFICATION_ID = 1002
    const val SKIPPED_NOTIFICATION_ID = 1003

    fun sentTagFor(scheduleId: Long): String = "sent_$scheduleId"

    fun progressTagFor(scheduleId: Long): String = "progress_$scheduleId"

    fun planPostSend(
            scheduleId: Long,
            notifyOnSend: Boolean,
            showProgress: Boolean,
            sentCount: Int,
            failedCount: Int
    ): PostSendNotificationPlan {
        val noticeKind =
                when {
                    failedCount > 0 && sentCount > 0 -> FinalNoticeKind.SENT_WITH_FAILURES
                    failedCount > 0 -> FinalNoticeKind.ALL_FAILED
                    notifyOnSend && sentCount > 0 -> FinalNoticeKind.SENT_ALL
                    else -> FinalNoticeKind.NONE
                }
        return PostSendNotificationPlan(
                cancelProgress = showProgress,
                noticeKind = noticeKind,
                sentChannelId = SENT_CHANNEL_ID,
                sentTag = sentTagFor(scheduleId),
                sentNotificationId = SENT_NOTIFICATION_ID,
                progressTag = progressTagFor(scheduleId),
                progressNotificationId = PROGRESS_NOTIFICATION_ID
        )
    }

    /** Formats e.g. "Ann, Bob, Cy +12" so big groups stay readable. */
    fun formatNamesSummary(names: List<String>, maxShown: Int = 3): String {
        val limit = maxShown.coerceAtLeast(1)
        val shown = names.take(limit).joinToString(", ")
        return if (names.size > limit) "$shown +${names.size - limit}" else shown
    }
}
