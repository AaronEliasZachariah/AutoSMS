package com.elias.autosms.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.SmsPermission
import com.elias.autosms.worker.SmsDeliveryPolicy
import com.elias.autosms.worker.SmsSendRunner
import com.elias.autosms.worker.SmsWorker
import java.util.UUID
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
        val sendRunId = UUID.randomUUID().toString()

        Log.d(TAG, "Alarm fired for schedule $scheduleId ($contactName, inexact=$wasInexactAlarm)")

        val appContext = context.applicationContext
        val pendingResult = goAsync()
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

        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val database = SmsScheduleDatabase.getDatabase(appContext)
                val schedule = database.smsScheduleDao().getScheduleById(scheduleId)
                val recipientCount =
                        when {
                            schedule == null -> 0
                            schedule.groupId != null ->
                                database.groupDao().getMembers(schedule.groupId).size
                            else -> schedule.recipients().size
                        }

                val sendDirectly =
                        schedule == null ||
                                !schedule.isEnabled ||
                                !SmsPermission.isGranted(appContext) ||
                                recipientCount == 0 ||
                                SmsDeliveryPolicy.shouldSendDirectlyInReceiver(recipientCount)

                if (sendDirectly) {
                    WorkManager.getInstance(appContext)
                            .cancelUniqueWork(SmsWorker.workName(scheduleId))
                    SmsSendRunner.execute(
                            context = appContext,
                            scheduleId = scheduleId,
                            scheduledTime = scheduledTime,
                            wasInexactAlarm = wasInexactAlarm,
                            sendRunId = sendRunId,
                            attemptIndex = 0,
                            firstAttemptTime = System.currentTimeMillis(),
                            skipInitialLatenessCheck = false,
                            callbackTimeoutMs = SmsDeliveryPolicy.DIRECT_SEND_CALLBACK_TIMEOUT_MS,
                            fromWorker = false
                    )
                } else {
                    Log.d(
                            TAG,
                            "Schedule $scheduleId has $recipientCount recipients; handing off to SmsWorker"
                    )
                    SmsWorker.enqueueImmediate(
                            context = appContext,
                            scheduleId = scheduleId,
                            contactName = contactName,
                            phoneNumber = phoneNumber,
                            scheduledTime = scheduledTime,
                            wasInexactAlarm = wasInexactAlarm,
                            sendRunId = sendRunId,
                            existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                            skipLatenessCheck = false
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Direct alarm handling failed for $scheduleId; falling back to SmsWorker", e)
                SmsWorker.enqueueImmediate(
                        context = appContext,
                        scheduleId = scheduleId,
                        contactName = contactName,
                        phoneNumber = phoneNumber,
                        scheduledTime = scheduledTime,
                        wasInexactAlarm = wasInexactAlarm,
                        sendRunId = sendRunId,
                        existingWorkPolicy = ExistingWorkPolicy.REPLACE,
                        skipLatenessCheck = false
                )
            } finally {
                try {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                } catch (_: Exception) {
                }
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AlarmReceiver"
    }
}
