package com.elias.autosms.repository

import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.work.ExistingWorkPolicy
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.receiver.AlarmReceiver
import com.elias.autosms.utils.SmsScheduleManager
import com.elias.autosms.worker.RescheduleAction
import com.elias.autosms.worker.SmsDeliveryPolicy
import com.elias.autosms.worker.SmsWorker
import java.util.UUID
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
    suspend fun insert(schedule: SmsSchedule, firstTrigger: Long? = null): Long {
        return withContext(Dispatchers.IO) {
            val normalized =
                    SmsScheduleManager.normalizeStartDateForFirstRun(
                            schedule,
                            System.currentTimeMillis()
                    )
            val id = smsScheduleDao.insert(normalized.copy(startDay = SmsSchedule.wallDay(normalized.startDate)))
            val newSchedule = normalized.copy(id = id)
            if (newSchedule.isEnabled) {
                try {
                    smsScheduleManager.scheduleRepeatingWork(newSchedule, firstTrigger = firstTrigger)
                } catch (e: Exception) {
                    // A failed Save must not leave an enabled duplicate when retried.
                    smsScheduleDao.deleteById(id)
                    throw e
                }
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
                            previous.localStartDate() != schedule.localStartDate() ||
                            previous.frequency != schedule.frequency ||
                            previous.period != schedule.period ||
                            previous.periodUnit != schedule.periodUnit ||
                            previous.isRecurring != schedule.isRecurring
            smsScheduleDao.update(schedule.copy(startDay = SmsSchedule.wallDay(schedule.startDate)))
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
                // A different time zone invalidates the old absolute deadline.
                // Recompute from local fields; never catch up an old-zone slot.
                val firedAlarmTime = smsScheduleManager.getFiredAlarmTime(schedule.id)
                val hasPendingWork = smsScheduleManager.hasPendingWork(schedule.id)
                val isInFlight = AlarmReceiver.isInFlight(schedule.id)
                val oldZone = smsScheduleManager.storedZone(schedule.id)
                if (oldZone != null && oldZone != java.util.TimeZone.getDefault().id && storedAlarmTime > 0) {
                    if (isInFlight || (!schedule.isRecurring && hasPendingWork)) return@forEach
                    val moved = if (schedule.isRecurring) null
                            else SmsScheduleManager.moveOneOff(storedAlarmTime, oldZone, now)
                    smsScheduleManager.cancelAlarm(schedule.id)
                    smsScheduleManager.clearStoredAlarm(schedule.id)
                    if (!schedule.isRecurring && (moved == null || firedAlarmTime == storedAlarmTime)) {
                        smsScheduleDao.updateEnabled(schedule.id, false)
                        if (firedAlarmTime != storedAlarmTime) {
                            com.elias.autosms.utils.SmsFallbackNotifier.notifyZoneSkip(context, schedule)
                        }
                    } else {
                        smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true, firstTrigger = moved)
                    }
                    return@forEach
                }
                val wasInexact =
                        smsScheduleManager.wasStoredAlarmInexact(schedule.id) ||
                                !smsScheduleManager.canScheduleExact()

                val action =
                        SmsDeliveryPolicy.decideRescheduleAction(
                                isRecurring = schedule.isRecurring,
                                storedAlarmTimeMillis = storedAlarmTime,
                                firedAlarmTimeMillis = firedAlarmTime,
                                nowMillis = now,
                                hasPendingWork = hasPendingWork,
                                isInFlightInProcess = isInFlight,
                                sendIfMissed = schedule.sendIfMissed,
                                missedCutoffMinutes = schedule.missedCutoffMinutes,
                                wasInexactAlarm = wasInexact
                        )

                if (wasInexact && !isInFlight && !hasPendingWork && storedAlarmTime > 0 &&
                        storedAlarmTime < now && firedAlarmTime != storedAlarmTime &&
                        (action == RescheduleAction.DISABLE_ONE_OFF || action == RescheduleAction.REARM_ONLY)) {
                    com.elias.autosms.utils.SmsFallbackNotifier.notifySkippedLateInexact(
                            context, schedule, (now - storedAlarmTime) / 60_000L)
                }
                when (action) {
                    RescheduleAction.NO_OP -> Unit
                    RescheduleAction.REARM_ONLY -> {
                        smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
                    }
                    RescheduleAction.CATCH_UP_AND_REARM -> {
                        Log.d(
                                "SmsScheduleRepository",
                                "Missed alarm for ${schedule.id} (${schedule.contactName}): " +
                                        "${(now - storedAlarmTime) / 60_000}min late, catching up"
                        )
                        enqueueCatchUpWorker(schedule, storedAlarmTime, wasInexact)
                        smsScheduleManager.scheduleRepeatingWork(schedule, allowCatchUp = true)
                    }
                    RescheduleAction.CATCH_UP_ONE_OFF -> {
                        Log.d(
                                "SmsScheduleRepository",
                                "Missed one-off alarm for ${schedule.id} (${schedule.contactName}): " +
                                        "${(now - storedAlarmTime) / 60_000}min late, catching up"
                        )
                        enqueueCatchUpWorker(schedule, storedAlarmTime, wasInexact)
                        // Drop any still-pending (late, inexact) alarm so it can't REPLACE the catch-up job mid-send.
                        smsScheduleManager.cancelAlarm(schedule.id)
                    }
                    RescheduleAction.DISABLE_ONE_OFF -> {
                        smsScheduleDao.updateEnabled(schedule.id, false)
                        smsScheduleManager.cancelAlarm(schedule.id)
                        smsScheduleManager.clearStoredAlarm(schedule.id)
                        Log.d(
                                "SmsScheduleRepository",
                                "Disabled missed/fired one-off schedule ${schedule.id}"
                        )
                    }
                }
            }
        }
    }

    private suspend fun enqueueCatchUpWorker(
            schedule: SmsSchedule,
            missedTime: Long,
            wasInexact: Boolean
    ) {
        val sendRunId =
                SmsDeliveryPolicy.occurrenceRunId(
                        scheduleId = schedule.id,
                        scheduledTimeMillis = missedTime,
                        fallbackId = UUID.randomUUID().toString()
                )
        // KEEP: if WorkManager already has a surviving job for this schedule
        // (e.g. alarm fired right before shutdown), don't duplicate it.
        // skipLatenessCheck = true because we already verified the cutoff above.
        val operation = SmsWorker.enqueueImmediate(
                context = context,
                scheduleId = schedule.id,
                contactName = schedule.contactName,
                phoneNumber = schedule.phoneNumber,
                scheduledTime = missedTime,
                wasInexactAlarm = wasInexact,
                sendRunId = sendRunId,
                existingWorkPolicy = ExistingWorkPolicy.KEEP,
                skipLatenessCheck = true
        )

        check(SmsWorker.awaitOperation(operation))
        Log.d("SmsScheduleRepository",
                "Enqueued catch-up send for ${schedule.id} (${schedule.contactName})")
    }
}
