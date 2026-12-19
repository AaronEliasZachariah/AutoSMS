package com.elias.autosms.worker

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsRateLimiterTest {

    @Test
    fun concurrentCallersShareCombinedBudget() = runBlocking {
        var storedRaw = ""
        var now = 1_000_000L
        val sleeps = mutableListOf<Long>()
        val engine =
                SmsRateLimiterEngine(
                        loadEntries = { SmsRateLimiterEngine.decode(storedRaw) },
                        saveEntries = { storedRaw = SmsRateLimiterEngine.encode(it) },
                        maxPartsPerWindow = 25,
                        windowMs = 65_000L,
                        clockMs = { now },
                        sleepMs = { ms ->
                            sleeps += ms
                            now += ms
                        }
                )

        val a = async { engine.acquire(15) }
        val b = async { engine.acquire(15) }
        val waitedA = a.await()
        val waitedB = b.await()

        // First caller fits (15 <= 25); second caller must wait for window expiry (15 + 15 > 25).
        assertTrue(waitedA != waitedB)
        assertEquals(listOf(65_000L), sleeps)
    }

    @Test
    fun encodeDecodeRoundTripsAndIgnoresMalformedEntries() {
        val entries = listOf(RateLimitEntry(1000L, 2), RateLimitEntry(2500L, 5))
        val encoded = SmsRateLimiterEngine.encode(entries)
        assertEquals("1000:2,2500:5", encoded)
        assertEquals(entries, SmsRateLimiterEngine.decode(encoded))
        assertEquals(
                listOf(RateLimitEntry(3000L, 1)),
                SmsRateLimiterEngine.decode("bad,123:,:4,500:0,3000:1,999:-2")
        )
        assertTrue(SmsRateLimiterEngine.decode(null).isEmpty())
        assertTrue(SmsRateLimiterEngine.decode("   ").isEmpty())
    }

    @Test
    fun wouldWaitReflectsRemainingBudgetAndPrunesExpiredAndFutureEntries() = runBlocking {
        var storedRaw = SmsRateLimiterEngine.encode(
                listOf(
                        RateLimitEntry(1_000L, 25),       // expired
                        RateLimitEntry(99_999_999L, 25)   // far future clock jump
                )
        )
        val now = 200_000L
        val engine =
                SmsRateLimiterEngine(
                        loadEntries = { SmsRateLimiterEngine.decode(storedRaw) },
                        saveEntries = { storedRaw = SmsRateLimiterEngine.encode(it) },
                        maxPartsPerWindow = 25,
                        windowMs = 65_000L,
                        clockMs = { now },
                        sleepMs = {}
                )

        assertFalse(engine.wouldWait(10))
        assertFalse(engine.acquire(20))
        assertFalse(engine.wouldWait(5))
        assertTrue(engine.wouldWait(6))
    }

    @Test
    fun separateEnginesSharingEncodedStoreSimulateProcessHop() = runBlocking {
        var sharedPrefsValue = ""
        val now = 500_000L
        val receiverEngine =
                SmsRateLimiterEngine(
                        loadEntries = { SmsRateLimiterEngine.decode(sharedPrefsValue) },
                        saveEntries = { sharedPrefsValue = SmsRateLimiterEngine.encode(it) },
                        maxPartsPerWindow = 25,
                        windowMs = 65_000L,
                        clockMs = { now },
                        sleepMs = {}
                )
        val workerEngine =
                SmsRateLimiterEngine(
                        loadEntries = { SmsRateLimiterEngine.decode(sharedPrefsValue) },
                        saveEntries = { sharedPrefsValue = SmsRateLimiterEngine.encode(it) },
                        maxPartsPerWindow = 25,
                        windowMs = 65_000L,
                        clockMs = { now },
                        sleepMs = {}
                )

        assertFalse(receiverEngine.acquire(20))
        assertTrue(workerEngine.wouldWait(10))
        assertFalse(workerEngine.wouldWait(5))
    }
}
