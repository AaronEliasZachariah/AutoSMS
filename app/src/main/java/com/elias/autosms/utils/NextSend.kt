package com.elias.autosms.utils

import com.elias.autosms.data.SmsSchedule
import java.text.DateFormat
import java.util.Date

data class ScheduleRow(val schedule: SmsSchedule, val label: String, val heading: String?)

object NextSend {
    fun time(schedule: SmsSchedule, now: Long, stored: Long, last: Long): Long? = when {
        !schedule.isEnabled -> null
        stored > now -> stored
        !schedule.isRecurring && stored > 0 -> stored
        else -> SmsScheduleManager.nextTriggerAt(schedule, now, last)
    }

    fun label(at: Long, date: DateFormat, time: DateFormat): String =
            date.format(Date(at)) + ", " + time.format(Date(at))

    fun monthHeading(at: Long?, previous: Long?, month: DateFormat): String? {
        if (at == null || (previous != null && SmsSchedule.wallDay(at) / 100 ==
                        SmsSchedule.wallDay(previous) / 100)) return null
        return month.format(Date(at))
    }
}
