package com.elias.autosms.utils

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.receiver.AlarmReceiver
import com.elias.autosms.worker.SmsSendRunner
import java.util.Calendar
import java.util.Date
import java.util.Locale

class SmsScheduleManager(private val context: Context) {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val alarmPrefs = context.getSharedPreferences(ALARM_PREFS, Context.MODE_PRIVATE)

    /**
     * Schedules the next send using setAlarmClock().
     *
     * We tried setExactAndAllowWhileIdle() but that still dies after ~10 days: Android
     * moves the app to the "Restricted" standby bucket if the user hasn't opened it,
     * and restricted apps can't fire exact alarms at all. setAlarmClock() is the only
     * alarm type that's fully exempt from Doze, standby buckets, and battery restrictions.
     * The trade-off is a small alarm icon in the status bar, which is fine for an SMS
     * scheduling app — it tells the user something is scheduled.
     */
    fun scheduleRepeatingWork(
            schedule: SmsSchedule,
            isRescheduleForNextInterval: Boolean = false,
            allowCatchUp: Boolean = false,
            previousScheduledTime: Long = 0L,
            firstTrigger: Long? = null
    ) {
        val now = System.currentTimeMillis()
        val effectiveNow =
                if (isRescheduleForNextInterval && previousScheduledTime > now) {
                    previousScheduledTime
                } else {
                    now
                }

        // figure out when the next occurrence should be
        val triggerAtMillis = firstTrigger ?:
                getStoredAlarmTime(schedule.id).takeIf { !schedule.isRecurring && it > now } ?:
                if (isHourlySchedule(schedule)) {
                    val lastSentAt = getLastSentTime(schedule.id)
                    val existingAlarm = getStoredAlarmTime(schedule.id)
                    when {
                        lastSentAt > 0L ->
                            nextTriggerAt(schedule, effectiveNow, lastSentAtMillis = lastSentAt)
                        !isRescheduleForNextInterval && !allowCatchUp ->
                            nextTriggerAt(normalizeStartDateForFirstRun(schedule, now), now)
                        else -> {
                            val computed = nextTriggerAt(schedule, effectiveNow)
                            if (!isRescheduleForNextInterval &&
                                    existingAlarm > now &&
                                    computed < existingAlarm
                            ) {
                                existingAlarm
                            } else {
                                computed
                            }
                        }
                    }
                } else {
                    val lastSentAt = if (schedule.isRecurring) getLastSentTime(schedule.id) else 0L
                    nextTriggerAt(schedule, effectiveNow, lastSentAtMillis = lastSentAt)
                }

        // "show" intent — tapping the alarm icon in the status bar opens the app
        val showIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, com.elias.autosms.ui.MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // setAlarmClock is exempt from Doze, standby buckets, and battery restrictions.
        // setExactAndAllowWhileIdle dies after ~10 days in the restricted bucket; this doesn't.
        // On Android 12+ it needs the user-granted "Alarms & reminders" access
        // (SCHEDULE_EXACT_ALARM, denied by default on 13+ for new installs). Without it we
        // fall back to an inexact while-idle alarm so the schedule still fires, just
        // possibly a few minutes late; BootReceiver upgrades it once access is granted.
        val usedInexact: Boolean
        if (canScheduleExact()) {
            usedInexact =
                    try {
                        val exactPendingIntent =
                                buildAlarmPendingIntent(schedule, triggerAtMillis, inexact = false)
                        val alarmInfo = AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent)
                        alarmManager.setAlarmClock(alarmInfo, exactPendingIntent)
                        false
                    } catch (e: SecurityException) {
                        Log.w("SmsScheduleManager", "Exact alarm refused, using inexact", e)
                        val inexactPendingIntent =
                                buildAlarmPendingIntent(schedule, triggerAtMillis, inexact = true)
                        alarmManager.setAndAllowWhileIdle(
                                AlarmManager.RTC_WAKEUP,
                                triggerAtMillis,
                                inexactPendingIntent
                        )
                        true
                    }
        } else {
            val inexactPendingIntent =
                    buildAlarmPendingIntent(schedule, triggerAtMillis, inexact = true)
            alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    inexactPendingIntent
            )
            usedInexact = true
        }

        val persisted = alarmPrefs
                .edit()
                .putString("zone_${schedule.id}", java.util.TimeZone.getDefault().id)
                .putLong("alarm_${schedule.id}", triggerAtMillis)
                .putBoolean("alarm_inexact_${schedule.id}", usedInexact)
                // A process can exit immediately after setAlarmClock. The receiver
                // validates this slot before dispatch, so persist it synchronously.
                .commit()
        if (!persisted) {
            cancelAlarm(schedule.id)
            throw java.io.IOException("Could not persist alarm")
        }

        Log.d(
                "SmsScheduleManager",
                "Alarm set for ${schedule.contactName} at ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(triggerAtMillis))} (Reschedule: $isRescheduleForNextInterval, inexact: $usedInexact)"
        )
    }

    private fun buildAlarmPendingIntent(
            schedule: SmsSchedule,
            triggerAtMillis: Long,
            inexact: Boolean
    ): PendingIntent {
        // this is what AlarmReceiver gets when the alarm goes off
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra("scheduleId", schedule.id)
            putExtra("contactName", schedule.contactName)
            putExtra("phoneNumber", schedule.phoneNumber)
            putExtra("scheduled_time", triggerAtMillis)
            putExtra("inexact_alarm", inexact)
        }

        return PendingIntent.getBroadcast(
                context,
                schedule.id.toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // kill the alarm and any WorkManager job that might already be queued for this schedule
    fun cancelWork(scheduleId: Long, clearSendHistory: Boolean = true) {
        val intent = Intent(context, AlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
                context,
                scheduleId.toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)

        // in case the alarm already fired and enqueued work, cancel that too
        WorkManager.getInstance(context).cancelUniqueWork("sms_work_$scheduleId")

        val editor =
                alarmPrefs
                        .edit()
                        .remove("alarm_$scheduleId")
                        .remove("alarm_inexact_$scheduleId")
        if (clearSendHistory) {
            editor.remove("confirmed_$scheduleId")
            editor.remove("last_sent_$scheduleId")
            editor.remove("fired_$scheduleId")
        }
        editor.apply()
        SmsSendRunner.clearProgress(context, scheduleId)

        Log.d("SmsScheduleManager", "Cancelled alarm + work for schedule ID: $scheduleId")
    }

    // Cancels only the pending alarm (not queued/running work) for this schedule.
    fun cancelAlarm(scheduleId: Long) {
        val pendingIntent = PendingIntent.getBroadcast(
                context,
                scheduleId.toInt(),
                Intent(context, AlarmReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    fun canScheduleExact(): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    fun getStoredAlarmTime(scheduleId: Long): Long {
        return alarmPrefs.getLong("alarm_$scheduleId", 0)
    }

    fun storedZone(id: Long): String? = alarmPrefs.getString("zone_$id", null)

    fun wasStoredAlarmInexact(scheduleId: Long): Boolean {
        return alarmPrefs.getBoolean("alarm_inexact_$scheduleId", false)
    }

    fun clearStoredAlarm(scheduleId: Long) {
        alarmPrefs
                .edit()
                .remove("alarm_$scheduleId")
                .remove("alarm_inexact_$scheduleId")
                .apply()
    }

    fun markConfirmed(id: Long) {
        alarmPrefs.edit().putBoolean("confirmed_$id", true).apply()
    }

    fun wasConfirmed(id: Long) = alarmPrefs.getBoolean("confirmed_$id", false)

    fun recordLastSentTime(scheduleId: Long, sentAtMillis: Long) {
        if (sentAtMillis <= 0L) return
        alarmPrefs.edit().putLong("last_sent_$scheduleId", sentAtMillis).apply()
    }

    fun getLastSentTime(scheduleId: Long): Long {
        return alarmPrefs.getLong("last_sent_$scheduleId", 0L)
    }

    fun markAlarmFired(scheduleId: Long, scheduledTimeMillis: Long) {
        if (scheduledTimeMillis <= 0L) return
        alarmPrefs.edit().putLong("fired_$scheduleId", scheduledTimeMillis).commit()
    }

    fun getFiredAlarmTime(scheduleId: Long): Long {
        return alarmPrefs.getLong("fired_$scheduleId", 0L)
    }

    fun hasPendingWork(scheduleId: Long): Boolean =
            try {
                val infos =
                        WorkManager.getInstance(context)
                                .getWorkInfosForUniqueWork("sms_work_$scheduleId")
                                .get(5, java.util.concurrent.TimeUnit.SECONDS)
                infos.any {
                    it.state == WorkInfo.State.ENQUEUED ||
                            it.state == WorkInfo.State.RUNNING ||
                            it.state == WorkInfo.State.BLOCKED
                }
            } catch (e: Exception) {
                Log.w("SmsScheduleManager", "Could not inspect WorkManager state for $scheduleId", e)
                false
            }

    // how long from now until the next time this schedule should fire
    fun calculateInitialDelay(schedule: SmsSchedule): Long {
        val now = System.currentTimeMillis()
        return nextTriggerAt(schedule, now) - now
    }

    companion object {
        const val ALARM_PREFS = "sms_alarm_times"

        // Use the actual armed date (which may be tomorrow) and preserve
        // sub-minute precision for a test scheduled one minute from now.
        fun moveOneOff(stored: Long, oldZone: String, now: Long): Long? {
            val old = Calendar.getInstance(java.util.TimeZone.getTimeZone(oldZone)).apply {
                timeInMillis = stored
            }
            val local = Calendar.getInstance().apply {
                clear()
                set(old.get(Calendar.YEAR), old.get(Calendar.MONTH), old.get(Calendar.DAY_OF_MONTH),
                        old.get(Calendar.HOUR_OF_DAY), old.get(Calendar.MINUTE), old.get(Calendar.SECOND))
                set(Calendar.MILLISECOND, old.get(Calendar.MILLISECOND))
            }
            return local.timeInMillis.takeIf { it > now }
        }

        fun isHourlySchedule(schedule: SmsSchedule): Boolean =
                schedule.isRecurring &&
                        (schedule.frequency == SmsSchedule.FREQUENCY_HOURLY ||
                                (schedule.frequency == SmsSchedule.FREQUENCY_CUSTOM &&
                                        schedule.periodUnit == SmsSchedule.UNIT_HOURS))

        /**
         * For Hourly / Custom-hours schedules created after today's chosen start time,
         * advance [SmsSchedule.startDate] to the actual first trigger date so cold reopen
         * or reboot never pulls the first alarm forward into today.
         */
        fun normalizeStartDateForFirstRun(schedule: SmsSchedule, nowMillis: Long): SmsSchedule {
            if (!isHourlySchedule(schedule)) return schedule

            val paramsCal = Calendar.getInstance().apply { timeInMillis = schedule.localStartDate() }
            val anchor =
                    Calendar.getInstance().apply {
                        set(Calendar.YEAR, paramsCal.get(Calendar.YEAR))
                        set(Calendar.MONTH, paramsCal.get(Calendar.MONTH))
                        set(Calendar.DAY_OF_MONTH, paramsCal.get(Calendar.DAY_OF_MONTH))
                        set(Calendar.HOUR_OF_DAY, schedule.hour)
                        set(Calendar.MINUTE, schedule.minute)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
            if (anchor.timeInMillis > nowMillis) return schedule

            val firstTrigger =
                    nextTriggerAt(schedule.copy(frequency = SmsSchedule.FREQUENCY_DAILY), nowMillis)
            val firstDate =
                    Calendar.getInstance().apply {
                        timeInMillis = firstTrigger
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
            return schedule.copy(startDate = firstDate.timeInMillis, startDay = SmsSchedule.wallDay(firstDate.timeInMillis))
        }

        /**
         * Next fire time (epoch millis, strictly after [nowMillis]) for [schedule], using
         * wall-clock maths in the device's current time zone so DST and month lengths are
         * handled by Calendar. Pure function so it can be unit-tested.
         */
        fun nextTriggerAt(
                schedule: SmsSchedule,
                nowMillis: Long,
                lastSentAtMillis: Long = 0L
        ): Long {
            val now = Calendar.getInstance()
            now.timeInMillis = nowMillis

            // start from the user's chosen start date + time, then step forward until we're past "now"
            val anchor = Calendar.getInstance()
            val paramsCal = Calendar.getInstance()
            paramsCal.timeInMillis = schedule.localStartDate()

            anchor.set(Calendar.YEAR, paramsCal.get(Calendar.YEAR))
            anchor.set(Calendar.MONTH, paramsCal.get(Calendar.MONTH))
            anchor.set(Calendar.DAY_OF_MONTH, paramsCal.get(Calendar.DAY_OF_MONTH))
            anchor.set(Calendar.HOUR_OF_DAY, schedule.hour)
            anchor.set(Calendar.MINUTE, schedule.minute)
            anchor.set(Calendar.SECOND, 0)
            anchor.set(Calendar.MILLISECOND, 0)

            if (isHourlySchedule(schedule) &&
                    lastSentAtMillis > 0L &&
                    lastSentAtMillis >= anchor.timeInMillis
            ) {
                anchor.timeInMillis = lastSentAtMillis
                anchor.set(Calendar.SECOND, 0)
                anchor.set(Calendar.MILLISECOND, 0)
            }

            // need this for monthly — e.g. 31st in Feb becomes 28th
            val originalDayOfMonth = anchor.get(Calendar.DAY_OF_MONTH)
            // and this for yearly — the calendar date (not "every 365 days"). A Feb 29
            // schedule fires on Feb 28 in common years and back on Feb 29 in leap years.
            val originalMonth = anchor.get(Calendar.MONTH)
            fun clampToOriginalYearlyDate() {
                anchor.set(Calendar.DAY_OF_MONTH, 1)
                anchor.set(Calendar.MONTH, originalMonth)
                val maxDay = anchor.getActualMaximum(Calendar.DAY_OF_MONTH)
                anchor.set(Calendar.DAY_OF_MONTH, minOf(originalDayOfMonth, maxDay))
            }

            val minAfterMillis =
                    if (schedule.isRecurring && lastSentAtMillis > 0L) {
                        maxOf(now.timeInMillis, lastSentAtMillis)
                    } else {
                        now.timeInMillis
                    }

            // if the anchor is way in the past, jump forward in big steps so we don't loop forever
            if (anchor.timeInMillis < minAfterMillis) {
                val diffMillis = minAfterMillis - anchor.timeInMillis

                // under-shoot a bit so the loop below can handle DST and month-length edge cases
                if (schedule.isRecurring) {
                    when (schedule.frequency) {
                        SmsSchedule.FREQUENCY_HOURLY -> {
                            val hours = diffMillis / 3600000L
                            if (hours > 1) anchor.add(Calendar.HOUR_OF_DAY, (hours - 1).toInt())
                        }
                        SmsSchedule.FREQUENCY_DAILY -> {
                            val days = diffMillis / 86400000L
                            if (days > 1) anchor.add(Calendar.DAY_OF_YEAR, (days - 1).toInt())
                        }
                        SmsSchedule.FREQUENCY_WEEKLY -> {
                            val weeks = diffMillis / (86400000L * 7)
                            if (weeks > 1) anchor.add(Calendar.WEEK_OF_YEAR, (weeks - 1).toInt())
                        }
                        SmsSchedule.FREQUENCY_MONTHLY -> {
                            // Must UNDER-shoot: 31-day "months" never skip past the next
                            // occurrence (28-day steps overshot by a month after ~2 years).
                            val approxMonths = diffMillis / (86400000L * 31)
                            if (approxMonths > 1) {
                                anchor.add(Calendar.MONTH, (approxMonths - 1).toInt())
                                // then fix the day so we don't end up with invalid 31st etc
                                val maxDay = anchor.getActualMaximum(Calendar.DAY_OF_MONTH)
                                val targetDay =
                                        if (originalDayOfMonth > maxDay) maxDay else originalDayOfMonth
                                anchor.set(Calendar.DAY_OF_MONTH, targetDay)
                            }
                        }
                        SmsSchedule.FREQUENCY_YEARLY -> {
                            // 366-day steps under-shoot, so the loop below finishes the job
                            val approxYears = diffMillis / (86400000L * 366)
                            if (approxYears > 1) {
                                anchor.add(Calendar.YEAR, (approxYears - 1).toInt())
                                clampToOriginalYearlyDate()
                            }
                        }
                        SmsSchedule.FREQUENCY_CUSTOM -> {
                            val p = if (schedule.period < 1) 1 else schedule.period
                            if (schedule.periodUnit == SmsSchedule.UNIT_HOURS) {
                                val periodMs = p * 3600000L
                                val cycles = diffMillis / periodMs
                                if (cycles > 1)
                                        anchor.add(Calendar.HOUR_OF_DAY, ((cycles - 1) * p).toInt())
                            } else {
                                val periodMs = p * 86400000L
                                val cycles = diffMillis / periodMs
                                if (cycles > 1)
                                        anchor.add(Calendar.DAY_OF_YEAR, ((cycles - 1) * p).toInt())
                            }
                        }
                    }
                }
            }

            // step forward until we're past "now" (and lastSentAtMillis for recurring) — that's our next run time
            fun restoreWallTime() {
                if (!isHourlySchedule(schedule)) {
                    anchor.set(Calendar.HOUR_OF_DAY, schedule.hour)
                    anchor.set(Calendar.MINUTE, schedule.minute)
                }
            }
            restoreWallTime()
            while (anchor.timeInMillis <= minAfterMillis ||
                    (schedule.isRecurring && !isHourlySchedule(schedule) && lastSentAtMillis > 0 &&
                            SmsSchedule.wallDay(anchor.timeInMillis) == SmsSchedule.wallDay(lastSentAtMillis))) {
                if (schedule.isRecurring) {
                    when (schedule.frequency) {
                        SmsSchedule.FREQUENCY_HOURLY -> {
                            anchor.add(Calendar.HOUR_OF_DAY, 1)
                        }
                        SmsSchedule.FREQUENCY_DAILY -> {
                            anchor.add(Calendar.DAY_OF_YEAR, 1)
                        }
                        SmsSchedule.FREQUENCY_WEEKLY -> {
                            anchor.add(Calendar.DAY_OF_YEAR, 7)
                        }
                        SmsSchedule.FREQUENCY_MONTHLY -> {
                            anchor.add(Calendar.MONTH, 1)
                            // clamp day so we don't end up on the 31st in February
                            val maxDay = anchor.getActualMaximum(Calendar.DAY_OF_MONTH)
                            val targetDay =
                                    if (originalDayOfMonth > maxDay) maxDay else originalDayOfMonth
                            anchor.set(Calendar.DAY_OF_MONTH, targetDay)
                        }
                        SmsSchedule.FREQUENCY_YEARLY -> {
                            anchor.add(Calendar.YEAR, 1)
                            clampToOriginalYearlyDate()
                        }
                        SmsSchedule.FREQUENCY_CUSTOM -> {
                            val p = if (schedule.period < 1) 1 else schedule.period
                            if (schedule.periodUnit == SmsSchedule.UNIT_HOURS) {
                                anchor.add(Calendar.HOUR_OF_DAY, p)
                            } else {
                                anchor.add(Calendar.DAY_OF_YEAR, p)
                            }
                        }
                        else -> anchor.add(Calendar.DAY_OF_YEAR, 1)
                    }
                } else {
                    // one-off: if we're past the time today, next run is tomorrow
                    anchor.add(Calendar.DAY_OF_YEAR, 1)
                }
                restoreWallTime()
            }

            return anchor.timeInMillis
        }
    }
}
