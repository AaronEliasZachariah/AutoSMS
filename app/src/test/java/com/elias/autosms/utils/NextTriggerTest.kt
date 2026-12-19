package com.elias.autosms.utils

import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.worker.SmsDeliveryPolicy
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

    @Test fun oneOffMovingWestKeepsTheActualArmedDateAndSeconds() {
        val stored = at(2026, 12, 20, 0, 1) + 28_123
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Perth"))
        assertEquals(at(2026, 12, 20, 0, 1) + 28_123,
                SmsScheduleManager.moveOneOff(stored, "Australia/Melbourne", at(2026, 12, 19, 21)))
    }

    @Test fun oneOffAlreadyPastAfterFlyingEastDoesNotRollIntoTomorrow() {
        val stored = at(2026, 12, 20, 6)
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))
        assertEquals(null, SmsScheduleManager.moveOneOff(stored, "Australia/Melbourne", at(2026, 12, 20, 7)))
    }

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

    @Test fun normalizeStartDateForFirstRun_advancesPastHourlyAndCustomHoursToTomorrow() {
        val now = at(2026, 12, 19, 10, 30)
        val hourlyPast = sched(SmsSchedule.FREQUENCY_HOURLY, at(2026, 12, 19), h = 9, m = 0)
        val normalizedHourly = SmsScheduleManager.normalizeStartDateForFirstRun(hourlyPast, now)
        assertEquals("2026-12-20 00:00", fmt(normalizedHourly.startDate))
        // Even with allowCatchUp=true (cold reopen / reboot), first trigger stays tomorrow 09:00.
        assertEquals("2026-12-20 09:00", next(normalizedHourly, at(2026, 12, 19, 10, 31)))

        val customHoursPast =
                sched(SmsSchedule.FREQUENCY_CUSTOM, at(2026, 12, 19), h = 9, m = 0)
                        .copy(period = 3, periodUnit = SmsSchedule.UNIT_HOURS)
        val normalizedCustom = SmsScheduleManager.normalizeStartDateForFirstRun(customHoursPast, now)
        assertEquals("2026-12-20 00:00", fmt(normalizedCustom.startDate))
        assertEquals("2026-12-20 09:00", next(normalizedCustom, at(2026, 12, 19, 10, 31)))

        // Future time today is unchanged
        val hourlyFutureToday = sched(SmsSchedule.FREQUENCY_HOURLY, at(2026, 12, 19), h = 14, m = 0)
        assertEquals(
                hourlyFutureToday.startDate,
                SmsScheduleManager.normalizeStartDateForFirstRun(hourlyFutureToday, now).startDate
        )

        // Future date is unchanged
        val hourlyFutureDate = sched(SmsSchedule.FREQUENCY_HOURLY, at(2026, 12, 22), h = 9, m = 0)
        assertEquals(
                hourlyFutureDate.startDate,
                SmsScheduleManager.normalizeStartDateForFirstRun(hourlyFutureDate, now).startDate
        )

        // Non-hourly schedules are unchanged
        val dailyPast = sched(SmsSchedule.FREQUENCY_DAILY, at(2026, 12, 19), h = 9, m = 0)
        assertEquals(
                dailyPast.startDate,
                SmsScheduleManager.normalizeStartDateForFirstRun(dailyPast, now).startDate
        )
        val oneOffPast = dailyPast.copy(isRecurring = false)
        assertEquals(
                oneOffPast.startDate,
                SmsScheduleManager.normalizeStartDateForFirstRun(oneOffPast, now).startDate
        )
    }

    @Test fun hourlyAndCustomHours_anchorFromLastSentTime() {
        val hourly = sched(SmsSchedule.FREQUENCY_HOURLY, at(2026, 12, 19), h = 9, m = 0)
        // On-time send at 09:00 keeps exact hourly cadence
        assertEquals(
                "2026-12-19 10:00",
                fmt(SmsScheduleManager.nextTriggerAt(hourly, at(2026, 12, 19, 9, 0), at(2026, 12, 19, 9, 0)))
        )
        // Delayed / catch-up send at 09:25 waits a full hour from actual send (10:25), even across reboot
        assertEquals(
                "2026-12-19 10:25",
                fmt(SmsScheduleManager.nextTriggerAt(hourly, at(2026, 12, 19, 9, 40), at(2026, 12, 19, 9, 25)))
        )

        val custom =
                sched(SmsSchedule.FREQUENCY_CUSTOM, at(2026, 12, 19), h = 9, m = 0)
                        .copy(period = 4, periodUnit = SmsSchedule.UNIT_HOURS)
        assertEquals(
                "2026-12-19 13:20",
                fmt(SmsScheduleManager.nextTriggerAt(custom, at(2026, 12, 19, 10, 0), at(2026, 12, 19, 9, 20)))
        )
    }

    @Test fun hourlyLateInexactAlarm_staysAnchoredToScheduledSlot() {
        val hourly = sched(SmsSchedule.FREQUENCY_HOURLY, at(2026, 12, 19), h = 9, m = 0)
        val slot = at(2026, 12, 19, 9, 0)

        val lateEffective = SmsDeliveryPolicy.computeEffectiveLastSentAt(slot, at(2026, 12, 19, 9, 7))
        assertEquals(
                "2026-12-19 10:00",
                fmt(SmsScheduleManager.nextTriggerAt(hourly, at(2026, 12, 19, 9, 7), lateEffective))
        )

        val catchUpEffective = SmsDeliveryPolicy.computeEffectiveLastSentAt(slot, at(2026, 12, 19, 9, 40))
        assertEquals(
                "2026-12-19 10:00",
                fmt(SmsScheduleManager.nextTriggerAt(hourly, at(2026, 12, 19, 9, 40), catchUpEffective))
        )
    }

    @Test fun clockMovedBack_doesNotRepeatAlreadySentSlot() {
        val hourly = sched(SmsSchedule.FREQUENCY_HOURLY, at(2026, 12, 19), h = 9, m = 0)
        assertEquals(
                "2026-12-19 10:00",
                fmt(SmsScheduleManager.nextTriggerAt(hourly, at(2026, 12, 19, 7, 5), at(2026, 12, 19, 9, 0)))
        )

        val customHours =
                sched(SmsSchedule.FREQUENCY_CUSTOM, at(2026, 12, 19), h = 9, m = 0)
                        .copy(period = 3, periodUnit = SmsSchedule.UNIT_HOURS)
        assertEquals(
                "2026-12-19 12:00",
                fmt(SmsScheduleManager.nextTriggerAt(customHours, at(2026, 12, 19, 7, 5), at(2026, 12, 19, 9, 0)))
        )

        val daily = sched(SmsSchedule.FREQUENCY_DAILY, at(2026, 12, 19), h = 9, m = 0)
        assertEquals(
                "2026-12-20 09:00",
                fmt(SmsScheduleManager.nextTriggerAt(daily, at(2026, 12, 19, 7, 5), at(2026, 12, 19, 9, 0)))
        )

        val weekly = sched(SmsSchedule.FREQUENCY_WEEKLY, at(2026, 12, 19), h = 9, m = 0)
        assertEquals(
                "2026-12-26 09:00",
                fmt(SmsScheduleManager.nextTriggerAt(weekly, at(2026, 12, 18, 7, 5), at(2026, 12, 19, 9, 0)))
        )
    }

    @Test fun travelKeepsTheLocalCalendarDay() {
        val start = at(2026,12,21)
        val schedule = sched(SmsSchedule.FREQUENCY_DAILY, start).copy(startDay = SmsSchedule.wallDay(start))
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        assertEquals("2026-12-21 09:00", next(schedule, at(2026,12,19)))
    }

    @Test fun springGapDoesNotShiftAllFollowingDays() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        val s = sched(SmsSchedule.FREQUENCY_DAILY, at(2026,3,7), 2, 30)
        assertEquals("2026-03-09 02:30", next(s, at(2026,3,8,12)))
    }

    @Test fun repeatedAutumnHourOnlySendsOnce() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        val s = sched(SmsSchedule.FREQUENCY_DAILY, at(2026,10,31), 1, 30)
        val first = at(2026,11,1,0,30) + 3600000
        assertEquals("2026-11-02 01:30", fmt(SmsScheduleManager.nextTriggerAt(s, first, first)))
    }
}
