package com.elias.autosms.worker

import com.elias.autosms.data.Recipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendProgressCodecTest {

    @Test
    fun decodeNormalizesLegacyRawNumbersAndMatchesInternationalEquivalents() {
        val raw = "run1|0412 345 678;+61 (400) 111-222"
        val auKeys = SendProgressCodec.decode(raw, "run1", countryIso = "AU")
        assertTrue(SendProgressCodec.recipientKey("0412345678", "AU") in auKeys)
        assertTrue(SendProgressCodec.recipientKey("+61412345678", "AU") in auKeys)
        assertTrue(SendProgressCodec.recipientKey("0400111222", "AU") in auKeys)

        val nullCountryKeys = SendProgressCodec.decode(raw, "run1", countryIso = null)
        assertTrue(SendProgressCodec.recipientKey("0412345678", null) in nullCountryKeys)
        assertTrue(SendProgressCodec.recipientKey("+61400111222", null) in nullCountryKeys)

        // Different run ID is ignored.
        assertTrue(SendProgressCodec.decode(raw, "run2", countryIso = "AU").isEmpty())
    }

    @Test
    fun reconcileFinalKeepsUnconfirmedAndFailedOutOfConfirmedSentAcrossRetries() {
        val a = Recipient("Alice", "0400000001")
        val b = Recipient("Bob", "0400000002")
        val c = Recipient("Carol", "0400000003")
        val d = Recipient("Dan", "0400000004")
        val iso = "AU"

        val keyA = SendProgressCodec.recipientKey(a.number, iso)
        val keyB = SendProgressCodec.recipientKey(b.number, iso)
        val keyC = SendProgressCodec.recipientKey(c.number, iso)

        // Attempt 0: A timed out (unconfirmed, stays in alreadySent + storedUnconfirmed),
        // C terminally failed in earlier chunk, D confirmed in earlier chunk.
        // Attempt 1: B succeeds.
        val tally =
                SendProgressCodec.reconcileFinal(
                        recipients = listOf(a, b, c, d),
                        countryIso = iso,
                        alreadySentKeys = setOf(keyA, SendProgressCodec.recipientKey(d.number, iso)),
                        storedUnconfirmedKeys = setOf(keyA),
                        storedFailedKeys = setOf(keyC),
                        batchSent = listOf(b),
                        batchTimedOut = emptyList(),
                        batchFailed = emptyList()
                )

        assertEquals(listOf(b, d), tally.confirmedSent)
        assertEquals(listOf(a), tally.unconfirmed)
        assertEquals(listOf(c), tally.failed)
        assertEquals(setOf(keyA), setOf(SendProgressCodec.recipientKey(tally.unconfirmed.single().number, iso)))
        assertEquals(setOf(keyB), setOf(SendProgressCodec.recipientKey(tally.confirmedSent.first().number, iso)))
    }
}
