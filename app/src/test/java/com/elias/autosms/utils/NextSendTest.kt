package com.elias.autosms.utils

import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class NextSendTest {
    private fun fmt(pattern: String) = SimpleDateFormat(pattern, Locale.UK)
    private val at = fmt("yyyy-MM-dd HH:mm").parse("2026-12-21 09:00")!!.time

    @Test fun labelUsesProvidedClockAndDateOrder() {
        assertEquals("Mon 21 Dec, 09:00", NextSend.label(at, fmt("EEE d MMM"), fmt("HH:mm")))
        assertEquals("Dec 21, 9:00 AM", NextSend.label(at, fmt("MMM d"),
                SimpleDateFormat("h:mm a", Locale.US)))
    }

    @Test fun firstOfMonthOnlyAndNeverForPausedRows() {
        val month = fmt("MMMM yyyy")
        assertEquals("December 2026", NextSend.monthHeading(at, null, month))
        assertNull(NextSend.monthHeading(at, at - 86_400_000L, month))
        assertNull(NextSend.monthHeading(null, at, month))
        assertEquals("January 2027", NextSend.monthHeading(at + 15 * 86_400_000L, at, month))
    }
}
