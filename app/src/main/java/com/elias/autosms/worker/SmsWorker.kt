package com.elias.autosms.worker

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.elias.autosms.data.GroupResolution
import com.elias.autosms.data.GroupResolver
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.receiver.SmsSentCallbackRegistry
import com.elias.autosms.receiver.SmsSentReceiver
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.SmsFallbackNotifier
import com.elias.autosms.utils.SmsPermission
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class SmsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "SmsWorker"
        /** Total runs (first + retries) before we give up on recipients that failed. */
        const val MAX_ATTEMPTS = 3
        /** Brief gap between handing consecutive recipients to SmsManager (carrier throttling). */
        const val SEND_DELAY_MS = BatchSmsSender.DEFAULT_DISPATCH_DELAY_MS
        /** Overall timeout waiting for the radio's SENT callbacks across the whole batch. */
        const val SENT_CALLBACK_TIMEOUT_MS = BatchSmsSender.DEFAULT_OVERALL_TIMEOUT_MS
        private const val PROGRESS_PREFS = "sms_send_progress"
    }

    private val progressPrefs by lazy {
        applicationContext.getSharedPreferences(PROGRESS_PREFS, Context.MODE_PRIVATE)
    }

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getLong("scheduleId", -1)
        var smsSentSuccessfully = false

        // 1. Read the input (default to 0 if missing)
        val scheduledTime = inputData.getLong("scheduled_time", 0)

        val database = SmsScheduleDatabase.getDatabase(applicationContext)

        return try {
            Log.d(TAG, "Running schedule $scheduleId (attempt ${runAttemptCount + 1})")

            // Verify the schedule is still enabled
            val schedule = database.smsScheduleDao().getScheduleById(scheduleId)

            if (schedule == null || !schedule.isEnabled) {
                Log.d(TAG, "Schedule $scheduleId is disabled or deleted, skipping")
                clearProgress(scheduleId)
                return Result.success()
            }

            // check if we're past the user's "send late" window (first attempt only:
            // a retry is late by design and must not be dropped half-way through a send)
            if (scheduledTime > 0 && runAttemptCount == 0) {
                val currentTime = System.currentTimeMillis()
                val diffMinutes = (currentTime - scheduledTime) / 60000

                if (!schedule.sendIfMissed && diffMinutes > 1) {
                    // user said "don't send late" — skip if we're more than a minute past
                    Log.w(TAG, "Skipping SMS. sendIfMissed=false, ${diffMinutes}min late")
                    return Result.success()
                }

                val cutoff = schedule.missedCutoffMinutes
                if (cutoff != SmsSchedule.CUTOFF_NO_LIMIT && diffMinutes > cutoff) {
                    // past the cutoff window — skip this one, but the finally block will schedule the next
                    Log.w(TAG, "Skipping SMS. ${diffMinutes}min late, cutoff=${cutoff}min")
                    return Result.success()
                }
            }

            // Always read recipients from the DB (not the alarm extras) so edits apply.
            // Group schedules resolve the group's members right now.
            val recipients = if (schedule.groupId != null) {
                resolveGroupRecipients(database, schedule)
                        ?: run {
                            // Group deleted or empty: tell the user, never send blind.
                            clearProgress(scheduleId)
                            if (!schedule.isRecurring) database.smsScheduleDao().updateEnabled(scheduleId, false)
                            return Result.success()
                        }
            } else {
                schedule.recipients()
            }
            if (recipients.isEmpty()) {
                Log.e(TAG, "Schedule $scheduleId has no recipients")
                return Result.failure()
            }

            if (schedule.message.isEmpty()) {
                Log.e(TAG, "Empty message")
                return Result.failure()
            }

            // Recipients already handed to the radio by an earlier run of THIS job
            // (a retry, or a rerun after the process was killed). Never send to them twice.
            val alreadySent = loadProgress(scheduleId)
            val pending = recipients.filter { it.number !in alreadySent }

            if (!SmsPermission.isGranted(applicationContext)) {
                // Permission-free fallback: notification that opens the SMS app prefilled.
                smsSentSuccessfully = deliverViaNotification(schedule, pending, recipients) || alreadySent.isNotEmpty()
                clearProgress(scheduleId)
                return Result.success()
            }

            // Per-attempt nonce ensures a delayed SENT callback or PendingIntent from an earlier
            // attempt or pre-process-death run cannot collide with this run's shifted indices.
            val runNonce = "${runAttemptCount}_${java.util.UUID.randomUUID().toString().take(8)}"

            // Send one individual SMS per recipient (never a group MMS). Hand all recipients to
            // SmsManager back-to-back, then await all SENT callbacks together under one timeout.
            val showProgress = recipients.size >= 2
            if (showProgress) {
                SmsFallbackNotifier.notifySendProgress(
                        applicationContext,
                        scheduleId,
                        alreadySent.size,
                        recipients.size
                )
            }
            val batchResult = BatchSmsSender.sendBatch(
                    pending = pending,
                    messageFor = { r -> schedule.messageFor(r.name) },
                    markSent = { number, sent -> markSent(scheduleId, number, sent) },
                    sendToRadio = { recipientIndex, recipient, message, onPartResult ->
                        dispatchToRadio(runNonce, recipientIndex, recipient, message, onPartResult)
                    },
                    cleanupRecipient = { recipientIndex ->
                        SmsSentCallbackRegistry.unregister(callbackToken(runNonce, recipientIndex))
                    },
                    dispatchDelayMs = SEND_DELAY_MS,
                    overallTimeoutMs = SENT_CALLBACK_TIMEOUT_MS,
                    onHandoffProgress = { handedOffNow, _ ->
                        if (showProgress) {
                            SmsFallbackNotifier.notifySendProgress(
                                    applicationContext,
                                    scheduleId,
                                    alreadySent.size + handedOffNow,
                                    recipients.size
                            )
                        }
                    },
                    onLog = { msg -> Log.d(TAG, "Schedule $scheduleId: $msg") }
            )

            val failed = batchResult.failed
            val unsent = batchResult.unsent

            if (unsent.isNotEmpty()) {
                if (deliverViaNotification(schedule, unsent, recipients)) {
                    smsSentSuccessfully = true
                }
            }

            val everSent = recipients.filter { it.number in alreadySent || it in batchResult.sent }

            if (failed.isNotEmpty() && unsent.isEmpty() && runAttemptCount < MAX_ATTEMPTS - 1) {
                // Retry only the failed numbers: the ones that went out are in the
                // progress record, so the retry skips them.
                if (showProgress) SmsFallbackNotifier.cancelSendProgress(applicationContext, scheduleId)
                Log.w(TAG, "Schedule $scheduleId: ${failed.size} recipient(s) failed, will retry")
                return Result.retry()
            }

            clearProgress(scheduleId)
            Log.d(
                    TAG,
                    "Schedule $scheduleId finished: sent=${everSent.size}/${recipients.size}, " +
                            "failed=${failed.size}, unsent=${unsent.size}, timedOut=${batchResult.timedOut.size}"
            )

            if (everSent.isNotEmpty()) {
                smsSentSuccessfully = true
                AppPrefs.recordSuccessfulSend(applicationContext)
            }
            val noticePlan = SendNotificationPolicy.planPostSend(
                    scheduleId = schedule.id,
                    notifyOnSend = schedule.notifyOnSend,
                    showProgress = showProgress,
                    sentCount = everSent.size,
                    failedCount = failed.size
            )
            if (noticePlan.cancelProgress) {
                SmsFallbackNotifier.cancelSendProgress(applicationContext, schedule.id)
            }
            if (noticePlan.noticeKind != FinalNoticeKind.NONE) {
                SmsFallbackNotifier.notifySent(applicationContext, schedule, everSent, failed)
            }
            if (everSent.isEmpty() && unsent.isEmpty()) Result.failure() else Result.success()
        } catch (e: CancellationException) {
            if (scheduleId != -1L) SmsFallbackNotifier.cancelSendProgress(applicationContext, scheduleId)
            throw e
        } catch (e: Exception) {
            if (scheduleId != -1L) SmsFallbackNotifier.cancelSendProgress(applicationContext, scheduleId)
            Log.e(TAG, "Error running schedule $scheduleId", e)
            if (runAttemptCount < MAX_ATTEMPTS - 1) Result.retry() else Result.failure()
        } finally {
          withContext(NonCancellable) {
            // Re-fetch the schedule from DB to get the LATEST state
            // This prevents race conditions where the user changed isRecurring between
            // when we first fetched and now (e.g. recurring -> non-recurring edit)
            try {
                val currentSchedule = database.smsScheduleDao().getScheduleById(scheduleId)

                if (currentSchedule != null && currentSchedule.isEnabled) {
                    if (currentSchedule.isRecurring) {
                        // Recurring: schedule the next execution (idempotent: same alarm slot)
                        val smsScheduleManager =
                                com.elias.autosms.utils.SmsScheduleManager(applicationContext)
                        smsScheduleManager.scheduleRepeatingWork(
                                currentSchedule,
                                isRescheduleForNextInterval = true
                        )
                    } else if (smsSentSuccessfully) {
                        // Non-recurring and sent successfully: disable to prevent re-sends
                        database.smsScheduleDao().updateEnabled(scheduleId, false)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to handle post-send schedule update", e)
            }
          }
        }
    }

    /** Members of the schedule's group as they are now, or null (after notifying) if there are none. */
    private suspend fun resolveGroupRecipients(
            database: SmsScheduleDatabase,
            schedule: SmsSchedule
    ): List<Recipient>? {
        val dao = database.groupDao()
        return when (val res = GroupResolver.resolve(schedule.groupId!!, dao::getGroup, dao::getMembers)) {
            is GroupResolution.Ready -> res.recipients
            is GroupResolution.Empty -> {
                Log.w(TAG, "Group for schedule ${schedule.id} is empty, skipping")
                SmsFallbackNotifier.notifyGroupSkipped(applicationContext, schedule, res.groupName, deleted = false)
                null
            }
            GroupResolution.Deleted -> {
                Log.w(TAG, "Group for schedule ${schedule.id} was deleted, skipping")
                SmsFallbackNotifier.notifyGroupSkipped(applicationContext, schedule, schedule.contactName, deleted = true)
                null
            }
        }
    }

    // Posts the "tap to send" notification. Counts as delivered for one-off schedules
    // (so they're disabled and don't fire again) but never towards the review prompt.
    private fun deliverViaNotification(
            schedule: SmsSchedule,
            recipients: List<Recipient>,
            all: List<Recipient>
    ): Boolean {
        if (recipients.isEmpty()) return false
        val posted = SmsFallbackNotifier.notifyDue(applicationContext, schedule, recipients, all)
        Log.d(TAG, "Fallback notification for ${schedule.id} posted=$posted")
        return posted
    }

    // ---- send progress (survives retries and process death) ----

    private fun progressKey(scheduleId: Long) = "s_$scheduleId"

    /** Numbers already handed to the radio by this WorkRequest (keyed by its id). */
    private fun loadProgress(scheduleId: Long): Set<String> {
        val raw = progressPrefs.getString(progressKey(scheduleId), null) ?: return emptySet()
        val parts = raw.split("|", limit = 2)
        if (parts.size != 2 || parts[0] != id.toString()) return emptySet()
        return parts[1].split(SmsSchedule.RECIPIENT_SEPARATOR).filter { it.isNotEmpty() }.toSet()
    }

    private fun markSent(scheduleId: Long, number: String, sent: Boolean) {
        val current = loadProgress(scheduleId).toMutableSet()
        if (sent) current += number else current -= number
        // commit(): must be on disk before we move on, or a kill could cause a re-send.
        progressPrefs.edit(commit = true) {
            putString(
                    progressKey(scheduleId),
                    id.toString() + "|" + current.joinToString(SmsSchedule.RECIPIENT_SEPARATOR)
            )
        }
    }

    private fun clearProgress(scheduleId: Long) =
            progressPrefs.edit(commit = true) { remove(progressKey(scheduleId)) }

    private fun callbackToken(runNonce: String, recipientIndex: Int) = "$id:$runNonce:$recipientIndex"

    /**
     * Registers a callback for [recipientIndex] in [SmsSentCallbackRegistry] and hands one SMS
     * (single or multipart) to [SmsManager] using an explicit manifest-declared receiver and a
     * unique PendingIntent requestCode per recipient+part.
     *
     * @return the number of message parts handed to the radio.
     */
    private fun dispatchToRadio(
            runNonce: String,
            recipientIndex: Int,
            r: Recipient,
            message: String,
            onPartResult: (partIndex: Int, resultCode: Int) -> Unit
    ): Int {
        val smsManager =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    applicationContext.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION") SmsManager.getDefault()
                }
        val parts = smsManager.divideMessage(message)
        val partCount = parts.size.coerceAtLeast(1)

        val token = callbackToken(runNonce, recipientIndex)
        SmsSentCallbackRegistry.register(token, onPartResult)

        val sentIntents = ArrayList<PendingIntent>(partCount)
        for (part in 0 until partCount) {
            val intent =
                    Intent(applicationContext, SmsSentReceiver::class.java).apply {
                        action = "${SmsSentReceiver.ACTION_SMS_SENT}.$id.$runNonce.$recipientIndex.$part"
                        putExtra(SmsSentReceiver.EXTRA_TOKEN, token)
                        putExtra(SmsSentReceiver.EXTRA_PART, part)
                    }
            sentIntents += PendingIntent.getBroadcast(
                    applicationContext,
                    SmsSentCallbackRegistry.nextRequestCode(),
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        if (parts.size <= 1) {
            smsManager.sendTextMessage(r.number, null, message, sentIntents[0], null)
        } else {
            smsManager.sendMultipartTextMessage(r.number, null, parts, sentIntents, null)
        }
        return partCount
    }
}
