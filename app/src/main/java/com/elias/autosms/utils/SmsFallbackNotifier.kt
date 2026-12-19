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
import com.elias.autosms.worker.BatchSmsSender
import com.elias.autosms.worker.SendProgressOutcome

/**
 * Permission-free fallback used when SEND_SMS is not granted: when a schedule is
 * due we post a notification that opens the user's default SMS app with the
 * recipient and message already filled in, so sending is one tap.
 */
object SmsFallbackNotifier {
    private const val TAG = "SmsFallbackNotifier"
    const val CHANNEL_ID = "tap_to_send"
    const val SENT_CHANNEL_ID = "sent_confirmations"
    const val PROGRESS_CHANNEL_ID = "send_progress"
    private const val GUIDE_REQUEST_CODE = 0x5A5001

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.fallback_channel_name),
                NotificationManager.IMPORTANCE_HIGH
        ).apply { description = context.getString(R.string.fallback_channel_description) }
        val sentChannel = NotificationChannel(
                SENT_CHANNEL_ID,
                context.getString(R.string.sent_channel_name),
                NotificationManager.IMPORTANCE_LOW
        ).apply { description = context.getString(R.string.sent_channel_description) }
        val progressChannel = NotificationChannel(
                PROGRESS_CHANNEL_ID,
                context.getString(R.string.send_progress_channel_name),
                NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.send_progress_channel_description)
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java)
                ?.createNotificationChannels(listOf(channel, sentChannel, progressChannel))
    }

    fun buildComposeIntent(phoneNumber: String, message: String): Intent =
            Intent(Intent.ACTION_SENDTO, ("smsto:" + Uri.encode(phoneNumber)).toUri()).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
     * Posts one "tap to send" notification per recipient, so each person still gets
     * an individual message. @return true if at least one notification was posted.
     */
    fun notifyDue(
            context: Context,
            schedule: SmsSchedule,
            recipients: List<Recipient> = schedule.recipients(),
            all: List<Recipient> = schedule.recipients()
    ): Boolean {
        if (!canPostNotifications(context)) {
            Log.w(TAG, "Notifications not allowed; can't show tap-to-send for ${schedule.id}")
            return false
        }
        var posted = false
        recipients.forEach { r ->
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
            val turnOnTextingIntent = PendingIntent.getActivity(
                    context,
                    GUIDE_REQUEST_CODE,
                    buildOpenPermissionGuideIntent(context),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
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
                    .build()
            posted = post(context, tagFor(schedule.id), index, notification) || posted
        }
        return posted
    }

    /** Optional confirmation after an automated send (per-schedule "Notify me when sent"). */
    fun notifySent(context: Context, schedule: SmsSchedule, sent: List<Recipient>, failed: List<Recipient>) {
        if (!canPostNotifications(context)) return
        val failedNames = namesSummary(failed)
        val title = if (sent.isEmpty()) context.getString(R.string.send_failed_notification_title, failedNames)
                    else context.getString(R.string.sent_notification_title, namesSummary(sent))
        val text = if (failed.isEmpty()) schedule.message
                   else context.getString(R.string.sent_notification_failed, failedNames)
        val open = openMainIntent(context)
        val notification = NotificationCompat.Builder(context, SENT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        post(context, "sent_${schedule.id}", 0, notification)
    }

    /** Quiet ongoing progress notification while dispatching a multi-recipient/group schedule. */
    fun notifySendProgress(context: Context, scheduleId: Long, handedOff: Int, total: Int) {
        if (!canPostNotifications(context) || total < 2) return
        val progress = handedOff.coerceIn(0, total)
        val notification = NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(context.getString(R.string.send_progress_title, total))
                .setContentText(context.getString(R.string.send_progress_text, progress, total))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(total, progress, false)
                .setContentIntent(openMainIntent(context))
                .build()
        post(context, progressTagFor(scheduleId), 0, notification)
    }

    /** Replaces the ongoing multi-recipient progress notification with the final summary. */
    fun notifySendFinished(
            context: Context,
            schedule: SmsSchedule,
            sent: List<Recipient>,
            failed: List<Recipient>,
            total: Int
    ) {
        if (!canPostNotifications(context)) return
        val title = when (BatchSmsSender.classifySendOutcome(sent.size, failed.size, total)) {
            SendProgressOutcome.CANCEL_ONLY -> {
                cancelSendProgress(context, schedule.id)
                return
            }
            SendProgressOutcome.ALL_SENT -> context.getString(R.string.send_progress_done_all, total)
            SendProgressOutcome.PARTIAL_FAILED ->
                context.getString(R.string.send_progress_done_partial, sent.size, total, failed.size)
            SendProgressOutcome.PARTIAL_NO_FAILURES ->
                context.getString(R.string.send_progress_done_some, sent.size, total)
        }
        val text = if (failed.isEmpty()) schedule.message
                   else context.getString(R.string.sent_notification_failed, namesSummary(failed))
        val notification = NotificationCompat.Builder(context, SENT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setOngoing(false)
                .setProgress(0, 0, false)
                .setAutoCancel(true)
                .setContentIntent(openMainIntent(context))
                .build()
        post(context, progressTagFor(schedule.id), 0, notification)
    }

    /** Removes any active ongoing send-progress notification for [scheduleId]. */
    fun cancelSendProgress(context: Context, scheduleId: Long) {
        NotificationManagerCompat.from(context).cancel(progressTagFor(scheduleId), 0)
    }

    /**
     * Posted when a group schedule fires but its group is empty or gone. Always shown
     * (not gated by "Notify me when sent"): nothing was sent and the user should know.
     */
    fun notifyGroupSkipped(context: Context, schedule: SmsSchedule, groupName: String, deleted: Boolean) {
        if (!canPostNotifications(context)) return
        val title = context.getString(
                if (deleted) R.string.group_skipped_deleted_title else R.string.group_skipped_empty_title,
                groupName
        )
        val text = context.getString(
                if (deleted) R.string.group_skipped_deleted_text else R.string.group_skipped_empty_text
        )
        val open = openMainIntent(context)
        val notification = NotificationCompat.Builder(context, SENT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_send)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        post(context, "skipped_${schedule.id}", 0, notification)
    }

    /** "Ann, Bob, Cy +12" so big groups don't produce a wall of text. */
    private fun namesSummary(list: List<Recipient>): String {
        val shown = list.take(3).joinToString(", ") { it.name }
        return if (list.size > 3) "$shown +${list.size - 3}" else shown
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

    private fun progressTagFor(scheduleId: Long) = "progress_$scheduleId"

    // Unique per (schedule, recipient) so PendingIntents don't overwrite each other.
    private fun requestCode(scheduleId: Long, index: Int) = (scheduleId.toInt() shl 12) + index
}
