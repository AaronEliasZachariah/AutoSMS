package com.elias.autosms.data

import java.util.Calendar
import org.junit.Assert.*
import org.junit.Test

class TestScheduleTest {
    @Test fun testTriggerCrossesMidnightWithoutTruncatingSeconds() {
        val now = Calendar.getInstance().apply { set(2026, 11, 31, 23, 59, 45) }.timeInMillis
        val test = SmsSchedule.testInOneMinute("12345", "test", now)
        assertEquals(now + 60_000L, test.startDate)
        assertEquals(0, test.hour)
        assertEquals(0, test.minute)
        assertFalse(test.isRecurring)
        assertTrue(test.notifyOnSend)
    }
}
