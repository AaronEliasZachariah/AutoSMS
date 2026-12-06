package com.elias.autosms.worker

import android.content.Context
import android.telephony.SmsManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.SmsFallbackNotifier
import com.elias.autosms.utils.SmsPermission

class SmsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getLong("scheduleId", -1)
        var smsSentSuccessfully = false

        // 1. Read the input (default to 0 if missing)
        val scheduledTime = inputData.getLong("scheduled_time", 0)

        val database = SmsScheduleDatabase.getDatabase(applicationContext)

        return try {
            Log.d("SmsWorker", "Running schedule $scheduleId")

            // Verify the schedule is still enabled
            val schedule = database.smsScheduleDao().getScheduleById(scheduleId)

            if (schedule == null || !schedule.isEnabled) {
                Log.d("SmsWorker", "Schedule $scheduleId is disabled or deleted, skipping")
                return Result.success()
            }

            // check if we're past the user's "send late" window
            if (scheduledTime > 0) {
                val currentTime = System.currentTimeMillis()
                val diffMinutes = (currentTime - scheduledTime) / 60000

                if (!schedule.sendIfMissed && diffMinutes > 1) {
                    // user said "don't send late" — skip if we're more than a minute past
                    Log.w("SmsWorker", "Skipping SMS. sendIfMissed=false, ${diffMinutes}min late")
                    return Result.success()
                }

                val cutoff = schedule.missedCutoffMinutes
                if (cutoff != com.elias.autosms.data.SmsSchedule.CUTOFF_NO_LIMIT && diffMinutes > cutoff) {
                    // past the cutoff window — skip this one, but the finally block will schedule the next
                    Log.w("SmsWorker", "Skipping SMS. ${diffMinutes}min late, cutoff=${cutoff}min")
                    return Result.success()
                }
            }

            // Always read recipients from the DB (not the alarm extras) so edits apply.
            val recipients = schedule.recipients()
            if (recipients.isEmpty()) {
                Log.e("SmsWorker", "Schedule $scheduleId has no recipients")
                return Result.failure()
            }

            // Get the message to send
            val messageToSend = schedule.message

            if (messageToSend.isEmpty()) {
                Log.e("SmsWorker", "Empty message")
                return Result.failure()
            }

            if (!SmsPermission.isGranted(applicationContext)) {
                // Permission-free fallback: notification that opens the SMS app prefilled.
                smsSentSuccessfully = deliverViaNotification(schedule)
                return Result.success()
            }

            // Send one individual SMS per recipient (never a group MMS). A failure for one
            // number doesn't stop the others.
            val sent = mutableListOf<Recipient>()
            val failed = mutableListOf<Recipient>()
            for (r in recipients) {
                try {
                    sendSms(r.number, messageToSend)
                    sent += r
                } catch (e: SecurityException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SmsWorker", "Send failed for one recipient of $scheduleId", e)
                    failed += r
                }
            }

            if (sent.isEmpty()) {
                // Nothing went out, so retrying can't duplicate anything.
                return Result.retry()
            }

            Log.d("SmsWorker", "Schedule $scheduleId sent to ${sent.size}/${recipients.size}")
            smsSentSuccessfully = true
            AppPrefs.recordSuccessfulSend(applicationContext)
            if (schedule.notifyOnSend) {
                SmsFallbackNotifier.notifySent(applicationContext, schedule, sent, failed)
            }
            // Partial failure: report it rather than retrying (a retry would re-send to
            // the people who already got the message).
            Result.success()
        } catch (e: SecurityException) {
            // Permission revoked between the check and the send (or OEM restriction).
            Log.e("SmsWorker", "SMS permission denied, falling back to notification", e)
            val schedule = database.smsScheduleDao().getScheduleById(scheduleId)
            if (schedule != null) smsSentSuccessfully = deliverViaNotification(schedule)
            Result.success()
        } catch (e: Exception) {
            Log.e("SmsWorker", "Error sending SMS, will retry", e)
            Result.retry() // Transient error (network, etc), so we retry
        } finally {
            // Re-fetch the schedule from DB to get the LATEST state
            // This prevents race conditions where the user changed isRecurring between
            // when we first fetched and now (e.g. recurring -> non-recurring edit)
            try {
                val currentSchedule = database.smsScheduleDao().getScheduleById(scheduleId)

                if (currentSchedule != null && currentSchedule.isEnabled) {
                    if (currentSchedule.isRecurring) {
                        // Recurring: schedule the next execution
                        Log.d("SmsWorker", "Rescheduling next execution for schedule $scheduleId")
                        val smsScheduleManager =
                                com.elias.autosms.utils.SmsScheduleManager(applicationContext)
                        smsScheduleManager.scheduleRepeatingWork(
                                currentSchedule,
                                isRescheduleForNextInterval = true
                        )
                    } else if (smsSentSuccessfully) {
                        // Non-recurring and sent successfully: disable to prevent re-sends
                        Log.d(
                                "SmsWorker",
                                "Disabling non-recurring schedule $scheduleId after successful send"
                        )
                        database.smsScheduleDao().updateEnabled(scheduleId, false)
                    }
                }
            } catch (e: Exception) {
                Log.e("SmsWorker", "Failed to handle post-send schedule update", e)
            }
        }
    }

    // Posts the "tap to send" notification. Counts as delivered for one-off schedules
    // (so they're disabled and don't fire again) but never towards the review prompt.
    private fun deliverViaNotification(schedule: SmsSchedule): Boolean {
        val posted = SmsFallbackNotifier.notifyDue(applicationContext, schedule)
        Log.d("SmsWorker", "Fallback notification for ${schedule.id} posted=$posted")
        return posted
    }

    // Sends an SMS, handling both single and multipart messages
    private fun sendSms(phoneNumber: String, message: String) {
        try {
            val smsManager =
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                        applicationContext.getSystemService(SmsManager::class.java)
                    } else {
                        @Suppress("DEPRECATION") SmsManager.getDefault()
                    }

            val parts = smsManager.divideMessage(message)

            if (parts.size == 1) {
                smsManager.sendTextMessage(phoneNumber, null, message, null, null)
            } else {
                smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null)
            }
        } catch (e: Exception) {
            Log.e("SmsWorker", "Failed to send SMS to $phoneNumber", e)
            throw e
        }
    }
}
