package com.elias.autosms.utils

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.elias.autosms.R
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.ui.MainActivity
import com.elias.autosms.worker.DueNotificationPlan
import com.elias.autosms.worker.FinalNoticeKind
import com.elias.autosms.worker.SendNotificationPolicy
import com.elias.autosms.worker.SmsFailureReason

/**
 * Permission-free fallback used when SEND_SMS is not granted: when a schedule is
 * due we post a notification that opens the user's default SMS app with the
 * recipient and message already filled in, so sending is one tap.
 */
object SmsFallbackNotifier {
    private const val TAG = "SmsFallbackNotifier"
    const val CHANNEL_ID = "tap_to_send"
    const val SENT_CHANNEL_ID = SendNotificationPolicy.SENT_CHANNEL_ID
    const val FAILURE_CHANNEL_ID = SendNotificationPolicy.FAILURE_CHANNEL_ID
    const val PROGRESS_CHANNEL_ID = SendNotificationPolicy.PROGRESS_CHANNEL_ID
    private const val GUIDE_REQUEST_CODE = 0x5A5001
    private const val DEFAULT_PROGRESS_TIMEOUT_MS = 120_000L
    private const val SUMMARY_NOTIFICATION_OFFSET = 999

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        // Android 8+ ignores importance upgrades on existing channels, so remove the
        // old IMPORTANCE_LOW channel and recreate under SENT_CHANNEL_ID (IMPORTANCE_DEFAULT).
        nm.deleteNotificationChannel(SendNotificationPolicy.LEGACY_SENT_CHANNEL_ID)
        val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.fallback_channel_name),
                NotificationManager.IMPORTANCE_HIGH
        ).apply { description = context.getString(R.string.fallback_channel_description) }
        val sentChannel = NotificationChannel(
                SENT_CHANNEL_ID,
                context.getString(R.string.sent_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = context.getString(R.string.sent_channel_description) }
        val failureChannel = NotificationChannel(
                FAILURE_CHANNEL_ID,
                context.getString(R.string.failure_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = context.getString(R.string.failure_channel_description) }
        val progressChannel = NotificationChannel(
                PROGRESS_CHANNEL_ID,
                context.getString(R.string.send_progress_channel_name),
                NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.send_progress_channel_description)
            setShowBadge(false)
        }
        nm.createNotificationChannels(listOf(channel, sentChannel, failureChannel, progressChannel))
    }

    fun buildComposeIntent(phoneNumber: String, message: String): Intent {
        val raw = SendNotificationPolicy.buildSmsToUriString(phoneNumber)
        val encoded = "smsto:" + Uri.encode(raw.removePrefix("smsto:"), "+")
        return Intent(Intent.ACTION_SENDTO, encoded.toUri()).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildOpenPermissionGuideIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_PERMISSION_GUIDE, true)
                addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Posts Reminder Mode "tap to send" notifications. Large groups (>20) collapse to a single
     * summary notification so Android's 25-notification-per-app cap never drops recipients.
     *
     * @return true if at least one notification was posted.
     */
    fun notifyDue(
            context: Context,
            schedule: SmsSchedule,
            recipients: List<Recipient> = schedule.recipients(),
            all: List<Recipient> = schedule.recipients()
    ): Boolean {
        createChannel(context)
        if (!canPostNotifications(context)) {
            Log.w(TAG, "Notifications not allowed; can't show tap-to-send for ${schedule.id}")
            return false
        }
        val turnOnTextingIntent = PendingIntent.getActivity(
                context,
                GUIDE_REQUEST_CODE,
                buildOpenPermissionGuideIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return when (val plan = SendNotificationPolicy.planDueNotifications(recipients)) {
            is DueNotificationPlan.SummaryOnly -> {
                val title = context.getString(R.string.fallback_summary_only_title, plan.totalCount)
                val body = context.getString(R.string.fallback_summary_only_text, plan.namesSummary)
                val open = openMainIntent(context)
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_notification_send)
                        .setContentTitle(title)
                        .setContentText(body)
                        .setSubText(context.getString(R.string.fallback_notification_subtext))
                        .setStyle(NotificationCompat.BigTextStyle().bigText("$body\n\n${schedule.message}"))
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setCategory(NotificationCompat.CATEGORY_REMINDER)
                        .setContentIntent(open)
                        .addAction(
                                0,
                                context.getString(R.string.fallback_notification_turn_on_texting),
                                turnOnTextingIntent
                        )
                        .setAutoCancel(true)
                        .build()
                post(context, tagFor(schedule.id), 0, notification)
            }
            is DueNotificationPlan.Individual -> {
                val groupKey = SendNotificationPolicy.dueGroupKeyFor(schedule.id)
                var posted = false
                plan.recipients.forEach { r ->
                    // Index in the full list, so ids/request codes stay stable across partial runs.
                    val index = all.indexOf(r).let { if (it < 0) all.size else it }
                    val text = schedule.messageFor(r.name)
                    val compose = buildComposeIntent(r.number, text)
                    // Direct activity PendingIntent (no trampoline) — required on Android 12+.
                    val contentIntent = PendingIntent.getActivity(
                            context,
                            requestCode(schedule.id, index),
                            compose,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                            .setSmallIcon(R.drawable.ic_notification_send)
                            .setContentTitle(context.getString(R.string.fallback_notification_title, r.name))
                            .setContentText(text)
                            .setSubText(context.getString(R.string.fallback_notification_subtext))
                            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                            .setPriority(NotificationCompat.PRIORITY_HIGH)
                            .setCategory(NotificationCompat.CATEGORY_REMINDER)
                            .setContentIntent(contentIntent)
                            .addAction(0, context.getString(R.string.fallback_notification_action), contentIntent)
                            .addAction(
                                    0,
                                    context.getString(R.string.fallback_notification_turn_on_texting),
                                    turnOnTextingIntent
                            )
                            .setAutoCancel(true)
                    if (plan.useNotificationGroup) {
                        builder.setGroup(groupKey)
                                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
                    }
                    posted = post(context, tagFor(schedule.id), index, builder.build()) || posted
                }
                if (plan.useNotificationGroup && posted) {
                    val summary = NotificationCompat.Builder(context, CHANNEL_ID)
                            .setSmallIcon(R.drawable.ic_notification_send)
                            .setContentTitle(
                                    context.getString(R.string.fallback_group_summary_title, plan.recipients.size)
                            )
                            .setContentText(
                                    SendNotificationPolicy.formatNamesSummary(plan.recipients.map { it.name })
                            )
                            .setSubText(context.getString(R.string.fallback_notification_subtext))
                            .setPriority(NotificationCompat.PRIORITY_HIGH)
                            .setCategory(NotificationCompat.CATEGORY_REMINDER)
                            .setContentIntent(openMainIntent(context))
                            .setGroup(groupKey)
                            .setGroupSummary(true)
                            .setAutoCancel(true)
                            .build()
                    post(context, tagFor(schedule.id), SUMMARY_NOTIFICATION_OFFSET, summary)
                }
                posted
            }
        }
    }

    /** Confirmation after an automated send, unconfirmed timeout warning, or failure alert. */
    fun notifySent(
            context: Context,
            schedule: SmsSchedule,
            sent: List<Recipient>,
            failed: List<Recipient>,
            unconfirmed: List<Recipient> = emptyList(),
            failureCodes: Map<String, Set<Int>> = emptyMap()
    ) {
        createChannel(context)
        if (!canPostNotifications(context)) {
            Log.w(TAG, "Notifications not allowed; can't show sent confirmation for ${schedule.id}")
            return
        }
        val plan = SendNotificationPolicy.planPostSend(
                scheduleId = schedule.id,
                notifyOnSend = true,
                showProgress = false,
                sentCount = sent.size,
                failedCount = failed.size,
                unconfirmedCount = unconfirmed.size
        )
        val sentNames = SendNotificationPolicy.formatNamesSummary(sent.map { it.name })
        val failedNames = SendNotificationPolicy.formatNamesSummary(failed.map { it.name })
        val unconfirmedNames = SendNotificationPolicy.formatNamesSummary(unconfirmed.map { it.name })

        val (title, text) = when (plan.noticeKind) {
            FinalNoticeKind.ALL_FAILED -> {
                context.getString(R.string.send_failed_notification_title, failedNames) to
                        failureTextFor(context, failedNames, failureCodes)
            }
            FinalNoticeKind.SENT_WITH_FAILURES -> {
                val heading = if (sent.isNotEmpty()) {
                    context.getString(R.string.sent_notification_title, sentNames)
                } else {
                    context.getString(R.string.send_unconfirmed_notification_title, unconfirmedNames)
                }
                val failBody = failureTextFor(context, failedNames, failureCodes)
                val body = if (unconfirmed.isNotEmpty() && sent.isNotEmpty()) {
                    "$failBody\n" +
                            context.getString(
                                    R.string.sent_with_unconfirmed_notification_text,
                                    unconfirmedNames
                            )
                } else {
                    failBody
                }
                heading to body
            }
            FinalNoticeKind.UNCONFIRMED_ONLY -> {
                context.getString(R.string.send_unconfirmed_notification_title, unconfirmedNames) to
                        context.getString(R.string.send_unconfirmed_notification_text)
            }
            FinalNoticeKind.SENT_WITH_UNCONFIRMED -> {
                context.getString(R.string.sent_with_unconfirmed_notification_title, sentNames) to
                        context.getString(
                                R.string.sent_with_unconfirmed_notification_text,
                                unconfirmedNames
                        )
            }
            FinalNoticeKind.SENT_ALL -> {
                context.getString(R.string.sent_notification_title, sentNames) to schedule.message
            }
            FinalNoticeKind.NONE -> return
        }

        val open = openMainIntent(context)
        val notification = NotificationCompat.Builder(context, plan.sentChannelId)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setOngoing(false)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        post(context, plan.sentTag, plan.sentNotificationId, notification)
    }

    private fun failureTextFor(
            context: Context,
            failedNames: String,
            failureCodes: Map<String, Set<Int>>
    ): String = when (SendNotificationPolicy.classifyFailureReason(failureCodes)) {
        SmsFailureReason.NO_SERVICE ->
            context.getString(R.string.sent_notification_failed_no_service, failedNames)
        SmsFailureReason.RADIO_OFF ->
            context.getString(R.string.sent_notification_failed_radio_off, failedNames)
        SmsFailureReason.LIMIT_EXCEEDED ->
            context.getString(R.string.sent_notification_failed_limit, failedNames)
        SmsFailureReason.SHORT_CODE_BLOCKED ->
            context.getString(R.string.sent_notification_failed_short_code, failedNames)
        SmsFailureReason.FDN_BLOCKED ->
            context.getString(R.string.sent_notification_failed_fdn, failedNames)
        SmsFailureReason.GENERIC ->
            context.getString(R.string.sent_notification_failed, failedNames)
    }

    /** Posted when SMS capability is unavailable (e.g. Wi-Fi-only tablet or no active SIM). */
    fun notifySendUnavailable(context: Context, schedule: SmsSchedule) {
        createChannel(context)
        if (!canPostNotifications(context)) return
        val notification = NotificationCompat.Builder(context, FAILURE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(context.getString(R.string.send_unavailable_title))
                .setContentText(context.getString(R.string.send_unavailable_text))
                .setStyle(
                        NotificationCompat.BigTextStyle()
                                .bigText(context.getString(R.string.send_unavailable_text))
                )
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setContentIntent(openMainIntent(context))
                .setAutoCancel(true)
                .build()
        post(
                context,
                SendNotificationPolicy.sentTagFor(schedule.id),
                SendNotificationPolicy.SENT_NOTIFICATION_ID,
                notification
        )
    }

    /**
     * Quiet dismissible progress notification while dispatching a multi-recipient/group schedule.
     * Uses `setOngoing(false)` and `setTimeoutAfter(...)` so it can never stay stuck if the
     * process is killed mid-batch.
     */
    fun notifySendProgress(
            context: Context,
            scheduleId: Long,
            handedOff: Int,
            total: Int,
            estimatedMinutes: Int = 0,
            timeoutMs: Long = DEFAULT_PROGRESS_TIMEOUT_MS
    ) {
        createChannel(context)
        if (!canPostNotifications(context) || total < 2) return
        val progress = handedOff.coerceIn(0, total)
        val title = if (estimatedMinutes > 0) {
            context.getString(R.string.send_progress_title_eta, total, estimatedMinutes)
        } else {
            context.getString(R.string.send_progress_title, total)
        }
        val notification = NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(title)
                .setContentText(context.getString(R.string.send_progress_text, progress, total))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setOngoing(false)
                .setTimeoutAfter(timeoutMs.coerceAtLeast(DEFAULT_PROGRESS_TIMEOUT_MS))
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(total, progress, false)
                .setContentIntent(openMainIntent(context))
                .build()
        post(
                context,
                SendNotificationPolicy.progressTagFor(scheduleId),
                SendNotificationPolicy.PROGRESS_NOTIFICATION_ID,
                notification
        )
    }

    /** Removes any active send-progress notification for [scheduleId]. */
    fun cancelSendProgress(context: Context, scheduleId: Long) {
        NotificationManagerCompat.from(context).cancel(
                SendNotificationPolicy.progressTagFor(scheduleId),
                SendNotificationPolicy.PROGRESS_NOTIFICATION_ID
        )
    }

    /**
     * Posted when a group schedule fires but its group is empty or gone. Always shown
     * (not gated by "Notify me when sent"): nothing was sent and the user should know.
     */
    fun notifyGroupSkipped(context: Context, schedule: SmsSchedule, groupName: String, deleted: Boolean) {
        createChannel(context)
        if (!canPostNotifications(context)) return
        val title = context.getString(
                if (deleted) R.string.group_skipped_deleted_title else R.string.group_skipped_empty_title,
                groupName
        )
        val text = context.getString(
                if (deleted) R.string.group_skipped_deleted_text else R.string.group_skipped_empty_text
        )
        val open = openMainIntent(context)
        val notification = NotificationCompat.Builder(context, FAILURE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        post(context, "skipped_${schedule.id}", SendNotificationPolicy.SKIPPED_NOTIFICATION_ID, notification)
    }

    private fun post(context: Context, tag: String, id: Int, notification: android.app.Notification): Boolean =
            try {
                NotificationManagerCompat.from(context).notify(tag, id, notification)
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification permission revoked", e)
                false
            }

    private fun openMainIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

    private fun tagFor(scheduleId: Long) = "due_$scheduleId"

    // Unique per (schedule, recipient) so PendingIntents don't overwrite each other.
    private fun requestCode(scheduleId: Long, index: Int) = (scheduleId.toInt() shl 12) + index
}
