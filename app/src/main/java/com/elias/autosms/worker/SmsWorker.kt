package com.elias.autosms.worker

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.telephony.SmsManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.elias.autosms.data.GroupResolution
import com.elias.autosms.data.GroupResolver
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.SmsFallbackNotifier
import com.elias.autosms.utils.SmsPermission
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class SmsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "SmsWorker"
        /** Total runs (first + retries) before we give up on recipients that failed. */
        const val MAX_ATTEMPTS = 3
        /** Gap between consecutive recipients of one schedule (carrier throttling). */
        const val SEND_DELAY_MS = 1_000L
        /** How long to wait for the radio's "sent" callbacks for one recipient. */
        private const val SENT_CALLBACK_TIMEOUT_MS = 60_000L
        private const val PROGRESS_PREFS = "sms_send_progress"
        private const val ACTION_SENT_PREFIX = "com.elias.autosms.SMS_SENT."

        /**
         * Test-only observer, called just before each hand-off to SmsManager with the exact
         * number, text and part count, and the SENT broadcast action the radio will answer
         * on. Never set in production (null): it observes the real send, it doesn't replace it.
         */
        @VisibleForTesting
        @Volatile
        var onHandingToRadio: ((number: String, text: String, parts: Int, sentAction: String) -> Unit)? = null

        /**
         * Test-only replacement for SmsManager, for devices whose radio can't send (emulators
         * with no READY SIM). Null in production: the real SmsManager is used, unchanged.
         */
        @VisibleForTesting
        @Volatile
        internal var radio: SmsRadio? = null
    }

    /** The radio hand-off, as seen by [radio] fakes in tests. */
    @VisibleForTesting
    internal interface SmsRadio {
        fun divideMessage(text: String): ArrayList<String>
        /** Must eventually fire each of [sentIntents] with the radio's result, like SmsManager. */
        fun send(number: String, parts: ArrayList<String>, sentIntents: ArrayList<PendingIntent>)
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

            // Send one individual SMS per recipient (never a group MMS). A failure for one
            // number doesn't stop the others.
            val failed = mutableListOf<Recipient>()
            val unsent = mutableListOf<Recipient>()
            for ((index, r) in pending.withIndex()) {
                // Pause between recipients so carriers don't throttle a burst of texts.
                if (index > 0) delay(SEND_DELAY_MS)
                val outcome = try {
                    sendAndAwait(scheduleId, index, r, schedule.messageFor(r.name))
                } catch (e: SecurityException) {
                    // Permission revoked mid-run: everyone not yet sent gets a tap-to-send instead.
                    Log.e(TAG, "SMS permission lost mid-send, falling back to notification", e)
                    unsent += pending.drop(index)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Send failed for one recipient of $scheduleId", e)
                    false
                }
                if (!outcome) failed += r
            }

            if (unsent.isNotEmpty()) {
                deliverViaNotification(schedule, unsent, recipients)
            }

            val sentNow = pending.filter { it !in failed && it !in unsent }
            val everSent = recipients.filter { it.number in alreadySent || it in sentNow }

            if (failed.isNotEmpty() && unsent.isEmpty() && runAttemptCount < MAX_ATTEMPTS - 1) {
                // Retry only the failed numbers: the ones that went out are in the
                // progress record, so the retry skips them.
                Log.w(TAG, "Schedule $scheduleId: ${failed.size} recipient(s) failed, will retry")
                return Result.retry()
            }

            clearProgress(scheduleId)
            Log.d(TAG, "Schedule $scheduleId sent to ${everSent.size}/${recipients.size}")

            if (everSent.isNotEmpty()) {
                smsSentSuccessfully = true
                AppPrefs.recordSuccessfulSend(applicationContext)
            }
            if (schedule.notifyOnSend || failed.isNotEmpty()) {
                SmsFallbackNotifier.notifySent(applicationContext, schedule, everSent, failed)
            }
            if (everSent.isEmpty() && unsent.isEmpty()) Result.failure() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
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

    /**
     * Sends one SMS (single or multipart) and waits for the radio's sent callbacks.
     * The number is recorded as sent BEFORE waiting, so if the process dies mid-wait a
     * rerun skips it (we prefer a possible miss over a duplicate). A callback that never
     * arrives (some OEMs) is treated as sent for the same reason.
     * @return false only if the radio reported a failure for any part.
     */
    private suspend fun sendAndAwait(scheduleId: Long, index: Int, r: Recipient, message: String): Boolean {
        val fake = radio
        val smsManager =
                if (fake != null) {
                    null
                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    applicationContext.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION") SmsManager.getDefault()
                }
        val parts = fake?.divideMessage(message) ?: smsManager!!.divideMessage(message)
        val partCount = parts.size.coerceAtLeast(1)

        // Unique action per send, delivered only to this app (explicit package and a
        // non-exported runtime receiver).
        val action = ACTION_SENT_PREFIX + id + "." + index
        val results = ConcurrentHashMap<Int, Int>()
        val done = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                results[intent.getIntExtra("part", 0)] = resultCode
                if (results.size >= partCount) done.complete(Unit)
            }
        }
        ContextCompat.registerReceiver(
                applicationContext, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        try {
            val sentIntents = ArrayList<PendingIntent>(partCount)
            for (part in 0 until partCount) {
                sentIntents += PendingIntent.getBroadcast(
                        applicationContext,
                        part,
                        Intent(action).setPackage(applicationContext.packageName).putExtra("part", part),
                        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            onHandingToRadio?.invoke(r.number, message, partCount, action)
            if (fake != null) {
                fake.send(r.number, parts, sentIntents)
            } else if (parts.size <= 1) {
                smsManager!!.sendTextMessage(r.number, null, message, sentIntents[0], null)
            } else {
                smsManager!!.sendMultipartTextMessage(r.number, null, parts, sentIntents, null)
            }
            markSent(scheduleId, r.number, true)

            val completed = withTimeoutOrNull(SENT_CALLBACK_TIMEOUT_MS) { done.await() } != null
            if (!completed) {
                Log.w(TAG, "No sent callback for one recipient of $scheduleId; assuming handed off")
            }
            val ok = results.values.all { it == Activity.RESULT_OK }
            if (!ok) {
                Log.w(TAG, "Radio reported failure for one recipient of $scheduleId: ${results.values}")
                markSent(scheduleId, r.number, false)
            }
            return ok
        } finally {
            try {
                applicationContext.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
