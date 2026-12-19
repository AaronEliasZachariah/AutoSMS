package com.elias.autosms.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.SmsFallbackNotifier
import com.elias.autosms.utils.SmsPermission
import com.elias.autosms.utils.SmsScheduleManager
import com.elias.autosms.worker.ActiveWorkSummary
import com.elias.autosms.worker.ExistingWorkDecision
import com.elias.autosms.worker.LatenessDecision
import com.elias.autosms.worker.SendNotificationPolicy
import com.elias.autosms.worker.SendProgressCodec
import com.elias.autosms.worker.SendRunOutcome
import com.elias.autosms.worker.SmsDeliveryPolicy
import com.elias.autosms.worker.SmsSendRunner
import com.elias.autosms.worker.SmsWorker
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Gets woken up by AlarmManager when it's time to send an SMS.
 *
 * For small sends (1–3 recipients) and non-send exits (disabled, missing SMS permission, empty),
 * we execute directly via goAsync() under a short bounded wake lock so Doze / JobScheduler quotas
 * never defer an exact alarm. Larger batches immediately hand off to expedited WorkManager (API 31+)
 * and retries always flow through [SmsWorker] with backoff.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val scheduleId = intent.getLongExtra(SmsWorker.KEY_SCHEDULE_ID, -1)
        if (scheduleId == -1L) {
            Log.e(TAG, "Alarm fired with no scheduleId, ignoring")
            return
        }

        val contactName = intent.getStringExtra(SmsWorker.KEY_CONTACT_NAME) ?: ""
        val phoneNumber = intent.getStringExtra(SmsWorker.KEY_PHONE_NUMBER) ?: ""
        val scheduledTime = intent.getLongExtra(SmsWorker.KEY_SCHEDULED_TIME, 0L)
        val wasInexactAlarm = intent.getBooleanExtra(SmsWorker.KEY_INEXACT_ALARM, false)
        val sendRunId =
                SmsDeliveryPolicy.occurrenceRunId(
                        scheduleId = scheduleId,
                        scheduledTimeMillis = scheduledTime,
                        fallbackId = UUID.randomUUID().toString()
                )

        Log.d(TAG, "Alarm fired for schedule $scheduleId ($contactName, inexact=$wasInexactAlarm)")

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        var broadcastFinished = false
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock =
                try {
                    powerManager
                            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoSMS:AlarmSend")
                            ?.apply {
                                setReferenceCounted(false)
                                acquire(SmsDeliveryPolicy.DIRECT_SEND_WAKE_LOCK_TIMEOUT_MS)
                            }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not acquire wake lock for schedule $scheduleId", e)
                    null
                }

        markInFlight(scheduleId)
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            var effectiveInexact = wasInexactAlarm
            var latenessChecked = false
            try {
                val scheduleManager = SmsScheduleManager(appContext)
                // A broadcast queued before an edit must never send the edited content.
                if (scheduledTime > 0 && scheduleManager.getStoredAlarmTime(scheduleId) != scheduledTime) {
                    return@launch
                }
                effectiveInexact = wasInexactAlarm || !scheduleManager.canScheduleExact()

                val database = SmsScheduleDatabase.getDatabase(appContext)
                val schedule = database.smsScheduleDao().getScheduleById(scheduleId)

                if (schedule == null || !schedule.isEnabled) {
                    Log.d(TAG, "Schedule $scheduleId is disabled or deleted, skipping")
                    SmsSendRunner.clearProgress(appContext, scheduleId)
                    return@launch
                }

                fun advance() {
                    scheduleManager.markAlarmFired(scheduleId, scheduledTime)
                    if (schedule.isRecurring) {
                        scheduleManager.scheduleRepeatingWork(
                                schedule,
                                isRescheduleForNextInterval = true,
                                previousScheduledTime = scheduledTime
                        )
                    }

                }

                if (scheduledTime > 0L) {
                    val now = System.currentTimeMillis()
                    val decision =
                            SmsDeliveryPolicy.evaluateLateness(
                                    scheduledTimeMillis = scheduledTime,
                                    nowMillis = now,
                                    sendIfMissed = schedule.sendIfMissed,
                                    missedCutoffMinutes = schedule.missedCutoffMinutes,
                                    wasInexactAlarm = effectiveInexact
                            )
                    if (decision != LatenessDecision.SEND) {
                        val diffMinutes = (now - scheduledTime).coerceAtLeast(0L) / 60_000L
                        Log.w(
                                TAG,
                                "Skipping SMS for schedule $scheduleId ($decision, ${diffMinutes}min late, " +
                                        "inexact=$effectiveInexact)"
                        )
                        if (SmsDeliveryPolicy.shouldNotifyInexactLateSkip(decision, effectiveInexact)) {
                            SmsFallbackNotifier.notifySkippedLateInexact(appContext, schedule, diffMinutes)
                        }
                        advance()
                        val storedAlarmTime = scheduleManager.getStoredAlarmTime(scheduleId)
                        if (SmsDeliveryPolicy.shouldDisableOneOffAfterRun(
                                        isRecurring = schedule.isRecurring,
                                        outcome = SendRunOutcome.SKIPPED_LATE,
                                        scheduledTimeMillis = scheduledTime,
                                        storedAlarmTimeMillis = storedAlarmTime
                                )
                        ) {
                            database.smsScheduleDao().updateEnabled(scheduleId, false)
                            scheduleManager.cancelAlarm(scheduleId)
                            scheduleManager.clearStoredAlarm(scheduleId)
                        }
                        return@launch
                    }
                    latenessChecked = true
                }

                val existingActive = SmsWorker.getActiveWorkSummaries(appContext, scheduleId)
                when (SmsDeliveryPolicy.inspectExistingWork(sendRunId, existingActive)) {
                    ExistingWorkDecision.SKIP_SAME_RUN_RUNNING -> {
                        Log.d(
                                TAG,
                                "Schedule $scheduleId (run=$sendRunId) already running in SmsWorker; skipping direct alarm"
                        )
                        return@launch
                    }
                    ExistingWorkDecision.NOTIFY_SUPERSEDED_AND_PROCEED -> {
                        notifySupersededRetryIfNeeded(
                                appContext,
                                database,
                                schedule,
                                existingActive,
                                sendRunId
                        )
                    }
                    ExistingWorkDecision.PROCEED -> Unit
                }

                val recipientCount =
                        when {
                            schedule.groupId != null ->
                                database.groupDao().getMembers(schedule.groupId).size
                            else -> schedule.recipients().size
                        }

                val sendDirectly =
                        !SmsPermission.isGranted(appContext) ||
                                recipientCount == 0 ||
                                SmsDeliveryPolicy.shouldSendDirectlyInReceiver(recipientCount)

                if (sendDirectly) {
                    val backstop =
                            SmsWorker.enqueueDelayedBackstop(
                                    context = appContext,
                                    scheduleId = scheduleId,
                                    contactName = contactName,
                                    phoneNumber = phoneNumber,
                                    scheduledTime = scheduledTime,
                                    wasInexactAlarm = effectiveInexact,
                                    sendRunId = sendRunId,
                                    existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                                    skipLatenessCheck = true
                            )
                    // Leave the original slot recoverable until WorkManager confirms persistence.
                    check(SmsWorker.awaitOperation(backstop.operation))
                    advance()
                    // One UI serialises SMS result broadcasts behind the alarm.
                    // With a durable backstop and wake lock in place, release the
                    // queue before waiting for the radio callback.
                    pendingResult.finish()
                    broadcastFinished = true
                    val execution =
                            SmsSendRunner.execute(
                                    context = appContext,
                                    scheduleId = scheduleId,
                                    scheduledTime = scheduledTime,
                                    wasInexactAlarm = effectiveInexact,
                                    sendRunId = sendRunId,
                                    attemptIndex = 0,
                                    firstAttemptTime = System.currentTimeMillis(),
                                    skipInitialLatenessCheck = latenessChecked,
                                    callbackTimeoutMs = SmsDeliveryPolicy.DIRECT_SEND_CALLBACK_TIMEOUT_MS,
                                    fromWorker = false
                            )
                    if (SmsDeliveryPolicy.shouldCancelDirectBackstop(execution.outcome)) {
                        val cancelOp = WorkManager.getInstance(appContext).cancelWorkById(backstop.workId)
                        SmsWorker.awaitOperation(cancelOp)
                    }
                } else {
                    Log.d(
                            TAG,
                            "Schedule $scheduleId has $recipientCount recipients; handing off to SmsWorker"
                    )
                    val op =
                            SmsWorker.enqueueImmediate(
                                    context = appContext,
                                    scheduleId = scheduleId,
                                    contactName = contactName,
                                    phoneNumber = phoneNumber,
                                    scheduledTime = scheduledTime,
                                    wasInexactAlarm = effectiveInexact,
                                    sendRunId = sendRunId,
                                    existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                                    skipLatenessCheck = latenessChecked
                            )
                    check(SmsWorker.awaitOperation(op))
                    advance()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Direct alarm handling failed for $scheduleId; falling back to SmsWorker", e)
                val op =
                        SmsWorker.enqueueImmediate(
                                context = appContext,
                                scheduleId = scheduleId,
                                contactName = contactName,
                                phoneNumber = phoneNumber,
                                scheduledTime = scheduledTime,
                                wasInexactAlarm = effectiveInexact,
                                sendRunId = sendRunId,
                                existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                                skipLatenessCheck = latenessChecked
                        )
                if (!SmsWorker.awaitOperation(op)) {
                    Log.e(TAG, "Could not confirm fallback for schedule $scheduleId")
                }
            } finally {
                unmarkInFlight(scheduleId)
                try {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                } catch (_: Exception) {
                }
                if (!broadcastFinished) pendingResult.finish()
            }
        }
    }

    private suspend fun notifySupersededRetryIfNeeded(
            appContext: Context,
            database: SmsScheduleDatabase,
            schedule: SmsSchedule,
            existingActive: List<ActiveWorkSummary>,
            currentRunId: String
    ) {
        try {
            SmsFallbackNotifier.cancelSendProgress(appContext, schedule.id)
            val supersededRunIds =
                    existingActive.mapNotNull { it.runId }.filter { it != currentRunId }.distinct()
            val failedNames =
                    if (supersededRunIds.isEmpty()) {
                        schedule.recipientSummary()
                    } else {
                        val countryIso = PhoneNumbers.deviceCountryIso(appContext)
                        val recipients =
                                if (schedule.groupId != null) {
                                    database.groupDao().getMembers(schedule.groupId).map {
                                        Recipient(it.displayName, it.number)
                                    }
                                } else {
                                    schedule.recipients()
                                }
                        val alreadySent =
                                supersededRunIds.flatMapTo(HashSet()) { oldRunId ->
                                    SmsSendRunner.loadProgress(appContext, schedule.id, oldRunId, countryIso)
                                }
                        if (recipients.isNotEmpty()) {
                            val unsent =
                                    recipients.filter { r ->
                                        SendProgressCodec.recipientKey(r.number, countryIso) !in alreadySent
                                    }
                            if (unsent.isEmpty()) return
                            SendNotificationPolicy.formatNamesSummary(unsent.map { it.name })
                        } else {
                            schedule.recipientSummary()
                        }
                    }
            SmsFallbackNotifier.notifySupersededRetry(appContext, schedule, failedNames)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not post superseded retry notice for schedule ${schedule.id}", e)
        }
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        private val inFlightLock = Any()
        private val inFlightCounts = HashMap<Long, Int>()

        fun isInFlight(scheduleId: Long): Boolean =
                synchronized(inFlightLock) { (inFlightCounts[scheduleId] ?: 0) > 0 }

        private fun markInFlight(scheduleId: Long) {
            synchronized(inFlightLock) {
                inFlightCounts[scheduleId] = (inFlightCounts[scheduleId] ?: 0) + 1
            }
        }

        private fun unmarkInFlight(scheduleId: Long) {
            synchronized(inFlightLock) {
                val next = (inFlightCounts[scheduleId] ?: 0) - 1
                if (next <= 0) inFlightCounts.remove(scheduleId)
                else inFlightCounts[scheduleId] = next
            }
        }
    }
}
