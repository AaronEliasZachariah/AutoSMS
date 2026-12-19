package com.elias.autosms.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {

    @Test
    fun sanitizeStripsBidiZeroWidthNbspSpacesAndDashes() {
        assertEquals("+61412345678", PhoneNumbers.sanitize("\u202A+61\u00A0412\u200E-345\u2013678\u202C"))
        assertEquals("+61412345678", PhoneNumbers.sanitize("\uFEFF\u200B+61 (412) 345.678\u2060"))
        assertEquals("+447911123456", PhoneNumbers.sanitize("\u2066+44\u202F7911\u2014123\u2212456\u2069"))
        assertEquals("0412345678", PhoneNumbers.sanitize("0412 345 678"))
    }

    @Test
    fun sanitizeDropsDtmfSuffixesAfterSemicolonOrComma() {
        assertEquals("+61290001234", PhoneNumbers.sanitize("+61 2 9000 1234;123"))
        assertEquals("0290001234", PhoneNumbers.sanitize("02 9000 1234,55"))
        assertEquals("+15551234567", PhoneNumbers.sanitize("+1 (555) 123-4567;ext=99"))
        assertNull(PhoneNumbers.sanitize(";123"))
        assertNull(PhoneNumbers.sanitize(",456"))
        assertNull(PhoneNumbers.sanitize("12;3456"))
    }

    @Test
    fun sanitizeKeepsLeadingPlusAndRejectsInvalidInput() {
        assertEquals("+61412345678", PhoneNumbers.sanitize(" +61 412 345 678 "))
        assertNull(PhoneNumbers.sanitize("61+412345678"))
        assertNull(PhoneNumbers.sanitize("++61412345678"))
        assertNull(PhoneNumbers.sanitize("Call +61 412 345 678"))
        assertNull(PhoneNumbers.sanitize("12"))
        assertNull(PhoneNumbers.sanitize("abc"))
        assertNull(PhoneNumbers.sanitize(""))
        assertTrue(PhoneNumbers.isValid("555"))
        assertFalse(PhoneNumbers.isValid("Call 555"))
    }

    @Test
    fun dedupeMatchesLocalAndInternationalFormatsByCountry() {
        // Australia
        assertTrue(PhoneNumbers.areSameNumber("0412 345 678", "+61 412 345 678", "AU"))
        assertTrue(PhoneNumbers.areSameNumber("0412-345-678", "+61 (0) 412-345-678", "AU"))
        assertTrue(PhoneNumbers.areSameNumber("0412345678", "0011 61 412 345 678", "AU"))
        assertTrue(PhoneNumbers.areSameNumber("0412345678", "61412345678", "AU"))

        // US / NANP
        assertTrue(PhoneNumbers.areSameNumber("(555) 123-4567", "1-555-123-4567", "US"))
        assertTrue(PhoneNumbers.areSameNumber("(555) 123-4567", "+1 555 123 4567", "US"))
        assertTrue(PhoneNumbers.areSameNumber("5551234567", "011 1 555 123 4567", "US"))

        // UK
        assertTrue(PhoneNumbers.areSameNumber("07911 123456", "+44 7911 123456", "GB"))

        // Singapore (no trunk prefix)
        assertTrue(PhoneNumbers.areSameNumber("9123 4567", "+65 9123 4567", "SG"))

        // Foreign number preserved without false collision
        assertFalse(PhoneNumbers.areSameNumber("0412 345 678", "+44 412 345 678", "AU"))

        // Short codes not mangled with country code
        assertEquals("5554", PhoneNumbers.dedupeKey("5554", "AU"))
        assertEquals("131114", PhoneNumbers.dedupeKey("131114", "AU"))

        // Null country fallback still strips separators without crashing
        assertEquals("0412345678", PhoneNumbers.dedupeKey("0412 345 678", null))
        assertEquals("+61412345678", PhoneNumbers.dedupeKey("+61 412 345 678", null))
        assertFalse(PhoneNumbers.areSameNumber("0412 345 678", "+61 412 345 678", null))
    }

    @Test
    fun packRecipientsNeverLeavesSemicolonInPhoneNumber() {
        val (names, numbers) = SmsSchedule.packRecipients(
                listOf(
                        Recipient("Alice;Work", "\u202A+61 2 9000 1234;123\u202C"),
                        Recipient("Bob", "0412\u00A0345\u00A0678,99")
                )
        )
        assertEquals("Alice,Work;Bob", names)
        assertEquals("+61290001234;0412345678", numbers)
        val unpacked = SmsSchedule(
                contactName = names,
                phoneNumber = numbers,
                message = "Hi",
                hour = 9,
                minute = 0
        ).recipients()
        assertEquals(
                listOf(
                        Recipient("Alice,Work", "+61290001234"),
                        Recipient("Bob", "0412345678")
                ),
                unpacked
        )
    }
}
