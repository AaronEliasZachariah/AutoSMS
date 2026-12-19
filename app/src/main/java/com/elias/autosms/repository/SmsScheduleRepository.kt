package com.elias.autosms.repository

import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.work.ExistingWorkPolicy
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.SmsScheduleManager
import com.elias.autosms.worker.SmsDeliveryPolicy
import com.elias.autosms.worker.SmsWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SmsScheduleRepository(private val context: Context) {

    // lazy initialization to avoid blocking main thread during startup
    private val database by lazy { SmsScheduleDatabase.getDatabase(context) }
    private val smsScheduleDao by lazy { database.smsScheduleDao() }
    private val smsScheduleManager by lazy { SmsScheduleManager(context) }

    // Retrieve all SMS schedules for display in the UI
    fun getAllSchedules(): LiveData<List<SmsSchedule>> {
        return smsScheduleDao.getAllSchedules()
    }

    // Retrieve enabled schedules for background processing
    suspend fun getEnabledSchedules(): List<SmsSchedule> {
        return withContext(Dispatchers.IO) { smsScheduleDao.getEnabledSchedules() }
    }

    // Retrieve a specific schedule by ID
    suspend fun getScheduleById(id: Long): SmsSchedule? {
        return withContext(Dispatchers.IO) { smsScheduleDao.getScheduleById(id) }
    }

    // insert uses default allowCatchUp = false (strict start time)
    suspend fun insert(schedule: SmsSchedule): Long {
        return withContext(Dispatchers.IO) {
            val normalized =
                    SmsScheduleManager.normalizeStartDateForFirstRun(
                            schedule,
                            System.currentTimeMillis()
                    )
            val id = smsScheduleDao.insert(normalized)
            val newSchedule = normalized.copy(id = id)
            if (newSchedule.isEnabled) {
                smsScheduleManager.scheduleRepeatingWork(newSchedule)
            }
            id
        }
    }

    // Update an existing schedule and reschedule its work
    suspend fun update(schedule: SmsSchedule) {
        withContext(Dispatchers.IO) {
            val previous = smsScheduleDao.getScheduleById(schedule.id)
            val timingChanged =
                    previous == null ||
                            previous.hour != schedule.hour ||
                            previous.minute != schedule.minute ||
                            previous.startDate != schedule.startDate ||
                            previous.frequency != schedule.frequency ||
                            previous.period != schedule.period ||
                            previous.periodUnit != schedule.periodUnit ||
                            previous.isRecurring != schedule.isRecurring
            smsScheduleDao.update(schedule)
            smsScheduleManager.cancelWork(schedule.id, clearSendHistory = timingChanged)
            if (schedule.isEnabled) {
                // Update: Allow CatchUp so we don't pause for the day just because of an edit
                smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
            }
        }
    }

    // Delete a schedule and cancel its associated work
    suspend fun delete(schedule: SmsSchedule) {
        withContext(Dispatchers.IO) {
            smsScheduleDao.delete(schedule)
            smsScheduleManager.cancelWork(schedule.id)
        }
    }

    // Toggle a schedule's enabled state and update its work
    suspend fun updateEnabled(id: Long, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            smsScheduleDao.updateEnabled(id, enabled)
            smsScheduleManager.cancelWork(id)
            if (enabled) {
                getScheduleById(id)?.let { schedule ->
                    // Toggle On: Allow CatchUp so it starts ASAP
                    smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
                }
            }
        }
    }

    // Reschedule all enabled schedules (e.g., after device reboot).
    // Also checks for alarms that were missed while the phone was off and sends
    // catch-up messages when the schedule's sendIfMissed + cutoff settings allow it.
    suspend fun rescheduleAllEnabled() {
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val enabledSchedules = getEnabledSchedules()

            enabledSchedules.forEach { schedule ->
                val storedAlarmTime = smsScheduleManager.getStoredAlarmTime(schedule.id)
                val alarmWasMissed = storedAlarmTime > 0 && storedAlarmTime < now
                val hasPendingWork = smsScheduleManager.hasPendingWork(schedule.id)

                if (hasPendingWork) {
                    if (schedule.isRecurring && storedAlarmTime <= now) {
                        smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
                    }
                } else if (alarmWasMissed) {
                    handleMissedAlarm(schedule, storedAlarmTime, now)
                } else {
                    smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
                }
            }
        }
    }

    private suspend fun handleMissedAlarm(schedule: SmsSchedule, missedTime: Long, now: Long) {
        val diffMinutes = (now - missedTime) / 60_000
        val wasInexact =
                smsScheduleManager.wasStoredAlarmInexact(schedule.id) ||
                        !smsScheduleManager.canScheduleExact()
        val shouldCatchUp =
                SmsDeliveryPolicy.shouldCatchUpMissedAlarm(
                        missedTimeMillis = missedTime,
                        nowMillis = now,
                        sendIfMissed = schedule.sendIfMissed,
                        missedCutoffMinutes = schedule.missedCutoffMinutes,
                        wasInexactAlarm = wasInexact
                )

        Log.d("SmsScheduleRepository",
                "Missed alarm for ${schedule.id} (${schedule.contactName}): " +
                "${diffMinutes}min late, sendIfMissed=${schedule.sendIfMissed}, " +
                "cutoff=${schedule.missedCutoffMinutes}, inexact=$wasInexact, catchUp=$shouldCatchUp")

        if (shouldCatchUp) {
            enqueueCatchUpWorker(schedule, missedTime, wasInexact)
        }

        if (schedule.isRecurring) {
            smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
        } else if (!shouldCatchUp) {
            // One-off that wasn't caught up: disable so it doesn't reschedule to tomorrow
            smsScheduleDao.updateEnabled(schedule.id, false)
            smsScheduleManager.clearStoredAlarm(schedule.id)
            Log.d("SmsScheduleRepository",
                    "Disabled missed one-off schedule ${schedule.id}")
        }
        // One-off + caught up: don't reschedule — SmsSendRunner will disable after sending.
        // Also drop any still-pending (late, inexact) alarm for it, so it can't fire
        // and REPLACE the catch-up job mid-send (which could double-send).
        if (!schedule.isRecurring && shouldCatchUp) {
            smsScheduleManager.cancelAlarm(schedule.id)
        }
    }

    private fun enqueueCatchUpWorker(
            schedule: SmsSchedule,
            missedTime: Long,
            wasInexact: Boolean
    ) {
        // KEEP: if WorkManager already has a surviving job for this schedule
        // (e.g. alarm fired right before shutdown), don't duplicate it.
        // skipLatenessCheck = true because we already verified the cutoff above.
        SmsWorker.enqueueImmediate(
                context = context,
                scheduleId = schedule.id,
                contactName = schedule.contactName,
                phoneNumber = schedule.phoneNumber,
                scheduledTime = missedTime,
                wasInexactAlarm = wasInexact,
                existingWorkPolicy = ExistingWorkPolicy.KEEP,
                skipLatenessCheck = true
        )

        Log.d("SmsScheduleRepository",
                "Enqueued catch-up send for ${schedule.id} (${schedule.contactName})")
    }
}
