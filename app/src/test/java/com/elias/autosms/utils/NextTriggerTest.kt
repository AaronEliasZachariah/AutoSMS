package com.elias.autosms.utils

import com.elias.autosms.data.SmsSchedule
import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class NextTriggerTest {

    private lateinit var savedTz: TimeZone

    @Before fun setUp() {
        savedTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Melbourne"))
    }

    @After fun tearDown() = TimeZone.setDefault(savedTz)

    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
            Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis

    private fun fmt(ms: Long): String = Calendar.getInstance().run {
        timeInMillis = ms
        "%04d-%02d-%02d %02d:%02d".format(get(Calendar.YEAR), get(Calendar.MONTH) + 1,
                get(Calendar.DAY_OF_MONTH), get(Calendar.HOUR_OF_DAY), get(Calendar.MINUTE))
    }

    private fun sched(freq: String, start: Long, h: Int = 9, m: Int = 0) = SmsSchedule(
            contactName = "x", phoneNumber = "1", message = "m", hour = h, minute = m,
            frequency = freq, isRecurring = true, startDate = start)

    private fun next(s: SmsSchedule, now: Long) = fmt(SmsScheduleManager.nextTriggerAt(s, now))

    @Test fun yearlyFeb29_commonYearsFallBackTo28_leapYearsReturnTo29() {
        val s = sched(SmsSchedule.FREQUENCY_YEARLY, at(2028, 2, 29))
        assertEquals("2028-02-29 09:00", next(s, at(2028, 2, 1)))
        assertEquals("2029-02-28 09:00", next(s, at(2028, 3, 1)))
        assertEquals("2030-02-28 09:00", next(s, at(2029, 3, 1)))
        assertEquals("2032-02-29 09:00", next(s, at(2031, 3, 1)))
        // long fast-forward path
        assertEquals("2036-02-29 09:00", next(s, at(2035, 6, 1)))
    }

    @Test fun yearlyIsSameCalendarDateNot365Days() {
        val s = sched(SmsSchedule.FREQUENCY_YEARLY, at(2026, 7, 12))
        assertEquals("2028-07-12 09:00", next(s, at(2027, 7, 12, 10)))
    }

    @Test fun monthlyOn31st_clampsAndReturns() {
        val s = sched(SmsSchedule.FREQUENCY_MONTHLY, at(2026, 1, 31))
        assertEquals("2026-02-28 09:00", next(s, at(2026, 2, 1)))
        assertEquals("2026-03-31 09:00", next(s, at(2026, 3, 1)))
        assertEquals("2026-04-30 09:00", next(s, at(2026, 4, 1)))
        assertEquals("2028-02-29 09:00", next(s, at(2028, 2, 2)))
    }

    @Test fun monthly_oldScheduleDoesNotSkipAMonth() {
        // 28-day fast-forward used to overshoot by a month for schedules > ~2 years old
        val s = sched(SmsSchedule.FREQUENCY_MONTHLY, at(2023, 1, 15))
        for (year in 2025..2030) for (month in 1..12) {
            val expected = "%04d-%02d-15 09:00".format(year, month)
            assertEquals(expected, next(s, at(year, month, 14, 12)))
        }
    }

    @Test fun daily_keepsWallClockAcrossDst() {
        // Melbourne DST starts 4 Oct 2026 (02:00 -> 03:00) and ends 5 Apr 2026
        val s = sched(SmsSchedule.FREQUENCY_DAILY, at(2026, 1, 1), h = 8)
        assertEquals("2026-10-04 08:00", next(s, at(2026, 10, 3, 9)))
        assertEquals("2026-04-05 08:00", next(s, at(2026, 4, 4, 9)))
        assertEquals("2026-10-05 08:00", next(s, at(2026, 10, 4, 9)))
    }

    @Test fun weekly_stepsSevenDays() {
        val s = sched(SmsSchedule.FREQUENCY_WEEKLY, at(2026, 12, 7), h = 7, m = 30)
        assertEquals("2026-12-14 07:30", next(s, at(2026, 12, 7, 8)))
        assertEquals("2027-12-13 07:30", next(s, at(2027, 12, 7, 8)))
    }

    @Test fun oneOff_inFutureFiresOnStartDate() {
        val s = sched(SmsSchedule.FREQUENCY_DAILY, at(2026, 12, 25), h = 10).copy(isRecurring = false)
        assertEquals("2026-12-25 10:00", next(s, at(2026, 12, 7)))
    }
}
