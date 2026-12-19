package com.elias.autosms.worker

import com.elias.autosms.data.Recipient
import com.elias.autosms.receiver.SmsSentCallbackRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchSmsSenderTest {

    private val r0 = Recipient("Alice", "0400000001")
    private val r1 = Recipient("Bob", "0400000002")
    private val r2 = Recipient("Carol", "0400000003")

    @Test
    fun handsOffAllRecipientsBackToBackBeforeAwaitingCallbacks() = runBlocking {
        val dispatched = CopyOnWriteArrayList<Int>()
        val callbacks = mutableMapOf<Int, (Int, Int) -> Unit>()
        val progress = linkedMapOf<String, Boolean>()
        val cleaned = mutableListOf<Int>()
        val logs = mutableListOf<String>()

        val job = launch {
            delay(80)
            // All three recipients must already be handed off before the first callback fires.
            assertEquals(listOf(0, 1, 2), dispatched.toList())
            callbacks[2]?.invoke(0, BatchSmsSender.RESULT_OK)
            callbacks[0]?.invoke(0, BatchSmsSender.RESULT_OK)
            callbacks[1]?.invoke(0, BatchSmsSender.RESULT_OK)
        }

        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi ${it.name}" },
                markSent = { num, sent -> progress[num] = sent },
                sendToRadio = { idx, _, _, cb ->
                    dispatched += idx
                    callbacks[idx] = cb
                    1
                },
                cleanupRecipient = { cleaned += it },
                dispatchDelayMs = 10L,
                overallTimeoutMs = 2_000L,
                onLog = { logs += it }
        )
        job.join()

        assertEquals(listOf(r0, r1, r2), result.sent)
        assertTrue(result.failed.isEmpty())
        assertTrue(result.unsent.isEmpty())
        assertTrue(result.timedOut.isEmpty())
        assertEquals(mapOf(r0.number to true, r1.number to true, r2.number to true), progress)
        assertEquals(listOf(0, 1, 2), cleaned)
        assertTrue(logs.any { it.contains("Recipient[0] confirmed sent") })
        assertTrue(logs.any { it.contains("Recipient[1] confirmed sent") })
        assertTrue(logs.any { it.contains("Recipient[2] confirmed sent") })
    }

    @Test
    fun singleOverallTimeoutWhenNoCallbacksArrive() = runBlocking {
        val progress = linkedMapOf<String, Boolean>()
        val start = System.currentTimeMillis()
        val timeoutMs = 150L

        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { num, sent -> progress[num] = sent },
                sendToRadio = { _, _, _, _ -> 1 },
                dispatchDelayMs = 10L,
                overallTimeoutMs = timeoutMs
        )
        val elapsed = System.currentTimeMillis() - start

        // Must be ~1x timeout (plus small spacing), NOT 3x timeout.
        assertTrue("Expected elapsed < 400ms but was ${elapsed}ms", elapsed < 400L)
        assertTrue(result.sent.isEmpty())
        assertEquals(listOf(r0, r1, r2), result.timedOut)
        assertTrue(result.failed.isEmpty())
        assertEquals(mapOf(r0.number to true, r1.number to true, r2.number to true), progress)
    }

    @Test
    fun partialRadioFailureUnmarksOnlyFailedRecipient() = runBlocking {
        val progress = linkedMapOf<String, Boolean>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { num, sent -> progress[num] = sent },
                sendToRadio = { idx, _, _, cb ->
                    val code = if (idx == 1) 1 else BatchSmsSender.RESULT_OK
                    cb(0, code)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertEquals(listOf(r0, r2), result.sent)
        assertEquals(listOf(r1), result.failed)
        assertTrue(result.unsent.isEmpty())
        assertTrue(result.timedOut.isEmpty())
        assertEquals(mapOf(r0.number to true, r1.number to false, r2.number to true), progress)
    }

    @Test
    fun multipartFailureOnOnePartMarksRecipientFailed() = runBlocking {
        val progress = linkedMapOf<String, Boolean>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0),
                messageFor = { "Long multipart" },
                markSent = { num, sent -> progress[num] = sent },
                sendToRadio = { _, _, _, cb ->
                    cb(0, BatchSmsSender.RESULT_OK)
                    cb(1, 2) // radio error on part 2
                    2
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertTrue(result.sent.isEmpty())
        assertEquals(listOf(r0), result.failed)
        assertEquals(false, progress[r0.number])
    }

    @Test
    fun multipartErrorWithMissingSecondPartStillDetectedAsFailed() = runBlocking {
        val progress = linkedMapOf<String, Boolean>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0),
                messageFor = { "Long multipart" },
                markSent = { num, sent -> progress[num] = sent },
                sendToRadio = { _, _, _, cb ->
                    cb(0, 4) // radio error on part 1; part 2 never arrives
                    2
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 100L
        )

        assertTrue(result.sent.isEmpty())
        assertEquals(listOf(r0), result.failed)
        assertTrue(result.timedOut.isEmpty())
        assertEquals(false, progress[r0.number])
    }

    @Test
    fun synchronousCallbackForFirstRecipientDoesNotSkipLaterRecipients() = runBlocking {
        val dispatched = mutableListOf<Int>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { idx, _, _, cb ->
                    dispatched += idx
                    // Recipient 0 completes synchronously during handoff; others complete too.
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertEquals(listOf(0, 1, 2), dispatched)
        assertEquals(listOf(r0, r1, r2), result.sent)
    }

    @Test
    fun securityExceptionMidBatchMarksRemainingUnsentAndKeepsFirstSent() = runBlocking {
        val progress = linkedMapOf<String, Boolean>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { num, sent -> progress[num] = sent },
                sendToRadio = { idx, _, _, cb ->
                    if (idx == 1) throw SecurityException("SEND_SMS revoked")
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertEquals(listOf(r0), result.sent)
        assertEquals(listOf(r1, r2), result.unsent)
        assertTrue(result.failed.isEmpty())
        assertEquals(mapOf(r0.number to true), progress)
    }

    @Test
    fun exceptionOnOneRecipientDoesNotBlockOthers() = runBlocking {
        val dispatched = mutableListOf<Int>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { idx, _, _, cb ->
                    dispatched += idx
                    if (idx == 1) throw IllegalStateException("modem busy")
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertEquals(listOf(0, 1, 2), dispatched)
        assertEquals(listOf(r0, r2), result.sent)
        assertEquals(listOf(r1), result.failed)
    }

    @Test
    fun retrySkipsAlreadySentRecipients() = runBlocking {
        val alreadySent = setOf(r0.number)
        val pending = listOf(r0, r1, r2).filter { it.number !in alreadySent }
        val sentNumbers = mutableListOf<String>()

        val result = BatchSmsSender.sendBatch(
                pending = pending,
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { _, r, _, cb ->
                    sentNumbers += r.number
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertEquals(listOf(r1.number, r2.number), sentNumbers)
        assertEquals(listOf(r1, r2), result.sent)
    }

    @Test
    fun callbackRegistryIsolatesTokensCleansUpAndGeneratesUniqueRequestCodes() {
        val code1 = SmsSentCallbackRegistry.nextRequestCode()
        val code2 = SmsSentCallbackRegistry.nextRequestCode()
        val code3 = SmsSentCallbackRegistry.nextRequestCode()
        assertTrue(code1 != code2 && code2 != code3 && code1 != code3)
        assertTrue(code1 > 0 && code2 > 0 && code3 > 0)

        val gotA = mutableListOf<Pair<Int, Int>>()
        val gotB = mutableListOf<Pair<Int, Int>>()
        SmsSentCallbackRegistry.register("tokA") { p, r -> gotA += p to r }
        SmsSentCallbackRegistry.register("tokB") { p, r -> gotB += p to r }

        assertTrue(SmsSentCallbackRegistry.dispatch("tokA", 0, -1))
        assertTrue(SmsSentCallbackRegistry.dispatch("tokB", 1, 3))
        assertEquals(listOf(0 to -1), gotA)
        assertEquals(listOf(1 to 3), gotB)

        SmsSentCallbackRegistry.unregister("tokA")
        SmsSentCallbackRegistry.unregister("tokB")
        assertFalse(SmsSentCallbackRegistry.dispatch("tokA", 0, -1))
        assertFalse(SmsSentCallbackRegistry.dispatch("tokB", 0, -1))
    }

    @Test
    fun onHandoffProgressReportsInOrderAndSkipsFailedHandoffs() = runBlocking {
        val updates = mutableListOf<Pair<Int, Int>>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { idx, _, _, cb ->
                    if (idx == 1) throw IllegalStateException("modem busy")
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L,
                onHandoffProgress = { handedOff, total -> updates += handedOff to total }
        )
        assertEquals(listOf(1 to 3, 2 to 3), updates)
        assertEquals(listOf(r0, r2), result.sent)
        assertEquals(listOf(r1), result.failed)

        val secUpdates = mutableListOf<Pair<Int, Int>>()
        val secResult = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { idx, _, _, cb ->
                    if (idx == 2) throw SecurityException("revoked")
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L,
                onHandoffProgress = { handedOff, total -> secUpdates += handedOff to total }
        )
        assertEquals(listOf(1 to 3, 2 to 3), secUpdates)
        assertEquals(listOf(r0, r1), secResult.sent)
        assertEquals(listOf(r2), secResult.unsent)

        val allUpdates = mutableListOf<Pair<Int, Int>>()
        BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { _, _, _, cb ->
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L,
                onHandoffProgress = { handedOff, total -> allUpdates += handedOff to total }
        )
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), allUpdates)
    }

    @Test
    fun classifySendOutcomeCoversAllCases() {
        assertEquals(SendProgressOutcome.ALL_SENT, BatchSmsSender.classifySendOutcome(3, 0, 3))
        assertEquals(SendProgressOutcome.PARTIAL_FAILED, BatchSmsSender.classifySendOutcome(2, 1, 3))
        assertEquals(SendProgressOutcome.PARTIAL_FAILED, BatchSmsSender.classifySendOutcome(0, 3, 3))
        assertEquals(SendProgressOutcome.PARTIAL_NO_FAILURES, BatchSmsSender.classifySendOutcome(1, 0, 3))
        assertEquals(SendProgressOutcome.CANCEL_ONLY, BatchSmsSender.classifySendOutcome(0, 0, 3))
    }

    @Test
    fun failureCodesCapturePerRecipientErrorsAndStayEmptyForSuccessAndTimeout() = runBlocking {
        val r3 = Recipient("Dan", "0400000004")
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1, r2, r3),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { idx, _, _, cb ->
                    when (idx) {
                        0 -> {
                            cb(0, BatchSmsSender.RESULT_OK)
                            1
                        }
                        1 -> {
                            cb(0, SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE)
                            1
                        }
                        2 -> {
                            cb(0, BatchSmsSender.RESULT_OK)
                            cb(1, SmsDeliveryPolicy.RESULT_ERROR_RADIO_OFF)
                            2
                        }
                        else -> 1 // times out
                    }
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 100L
        )

        assertEquals(listOf(r0), result.sent)
        assertEquals(listOf(r1, r2), result.failed)
        assertEquals(listOf(r3), result.timedOut)
        assertEquals(
                mapOf(
                        r1.number to setOf(SmsDeliveryPolicy.RESULT_ERROR_NO_SERVICE),
                        r2.number to setOf(SmsDeliveryPolicy.RESULT_ERROR_RADIO_OFF)
                ),
                result.failureCodes
        )
    }

    @Test
    fun pacesSinglePartAndMultipartBatchesUnderRollingPartLimit() = runBlocking {
        // 30 single-part recipients -> sleeps once for ~65s window after #25.
        var fakeNow = 1_000_000L
        val sleeps = mutableListOf<Long>()
        val dispatchTimes = mutableListOf<Long>()
        val thirty = (1..30).map { Recipient("P$it", "04000000${it.toString().padStart(2, '0')}") }

        val singleResult = BatchSmsSender.sendBatch(
                pending = thirty,
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { _, _, _, cb ->
                    dispatchTimes += fakeNow
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 350L,
                overallTimeoutMs = 500L,
                estimateParts = { _, _ -> 1 },
                maxPartsPerWindow = 25,
                rateLimitWindowMs = 65_000L,
                clockMs = { fakeNow },
                sleepMs = { ms ->
                    sleeps += ms
                    fakeNow += ms
                }
        )
        assertEquals(30, singleResult.sent.size)
        // Window gap should be strictly >= 65s for the 26th recipient relative to the 1st.
        assertTrue(dispatchTimes[25] - dispatchTimes[0] >= 65_000L)

        // 10 recipients x 3-part emoji/multipart = 30 parts -> paces after 8 recipients (24 parts).
        fakeNow = 2_000_000L
        val multiDispatchTimes = mutableListOf<Long>()
        val ten = (1..10).map { Recipient("M$it", "04110000${it.toString().padStart(2, '0')}") }

        val multiResult = BatchSmsSender.sendBatch(
                pending = ten,
                messageFor = { "Long unicode message" },
                markSent = { _, _ -> },
                sendToRadio = { _, _, _, cb ->
                    multiDispatchTimes += fakeNow
                    cb(0, BatchSmsSender.RESULT_OK)
                    cb(1, BatchSmsSender.RESULT_OK)
                    cb(2, BatchSmsSender.RESULT_OK)
                    3
                },
                dispatchDelayMs = 350L,
                overallTimeoutMs = 500L,
                estimateParts = { _, _ -> 3 },
                maxPartsPerWindow = 25,
                rateLimitWindowMs = 65_000L,
                clockMs = { fakeNow },
                sleepMs = { ms -> fakeNow += ms }
        )
        assertEquals(10, multiResult.sent.size)
        // 8 recipients = 24 parts; 9th would be 27 > 25 so it must wait until window clears.
        assertTrue(multiDispatchTimes[8] - multiDispatchTimes[0] >= 65_000L)
    }

    @Test
    fun estimateDurationMinutesHandlesSingleAndMultiWindowBatches() {
        assertEquals(0, BatchSmsSender.estimateDurationMinutes(totalParts = 25, recipientCount = 25))
        assertEquals(1, BatchSmsSender.estimateDurationMinutes(totalParts = 30, recipientCount = 30))
        assertEquals(2, BatchSmsSender.estimateDurationMinutes(totalParts = 55, recipientCount = 55))
    }

    @Test
    fun limitExceededAbortsRemainingDispatchImmediately() = runBlocking {
        val dispatched = mutableListOf<Int>()
        val batch = listOf(r0, r1, r2)
        val result = BatchSmsSender.sendBatch(
                pending = batch,
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { idx, _, _, cb ->
                    dispatched += idx
                    if (idx == 0) cb(0, BatchSmsSender.RESULT_ERROR_LIMIT_EXCEEDED)
                    else cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L
        )

        assertEquals(listOf(0), dispatched)
        assertTrue(result.sent.isEmpty())
        assertEquals(listOf(r0, r1, r2), result.failed)
        assertEquals(
                mapOf(
                        r0.number to setOf(BatchSmsSender.RESULT_ERROR_LIMIT_EXCEEDED),
                        r1.number to setOf(BatchSmsSender.RESULT_ERROR_LIMIT_EXCEEDED),
                        r2.number to setOf(BatchSmsSender.RESULT_ERROR_LIMIT_EXCEEDED)
                ),
                result.failureCodes
        )
    }

    @Test
    fun selectChunkRespectsMaxPartsAndAlwaysTakesAtLeastOne() {
        assertEquals(emptyList<Recipient>() to emptyList<Recipient>(), BatchSmsSender.selectChunk(emptyList(), { 1 }))

        val thirty = (1..30).map { Recipient("P$it", "04000000${it.toString().padStart(2, '0')}") }
        val (firstChunk, rest) = BatchSmsSender.selectChunk(thirty, { 1 }, maxParts = 25)
        assertEquals(25, firstChunk.size)
        assertEquals(5, rest.size)

        val ten = (1..10).map { Recipient("M$it", "04110000${it.toString().padStart(2, '0')}") }
        val (multiChunk, multiRest) = BatchSmsSender.selectChunk(ten, { 3 }, maxParts = 25)
        assertEquals(8, multiChunk.size)
        assertEquals(2, multiRest.size)

        val oversized = listOf(r0, r1)
        val (oneChunk, oneRest) = BatchSmsSender.selectChunk(oversized, { 30 }, maxParts = 25)
        assertEquals(listOf(r0), oneChunk)
        assertEquals(listOf(r1), oneRest)
    }

    @Test
    fun sendBatchUsesExternalAcquireRateLimitWhenProvided() = runBlocking {
        val acquiredParts = mutableListOf<Int>()
        val result = BatchSmsSender.sendBatch(
                pending = listOf(r0, r1),
                messageFor = { "Hi" },
                markSent = { _, _ -> },
                sendToRadio = { _, _, _, cb ->
                    cb(0, BatchSmsSender.RESULT_OK)
                    1
                },
                dispatchDelayMs = 0L,
                overallTimeoutMs = 500L,
                estimateParts = { r, _ -> if (r == r0) 2 else 3 },
                acquireRateLimit = { parts ->
                    acquiredParts += parts
                    false
                }
        )
        assertEquals(listOf(2, 3), acquiredParts)
        assertEquals(listOf(r0, r1), result.sent)
    }

    @Test
    fun staleTokenFromPreviousRunNonceDoesNotHitCurrentAttempt() {
        val oldToken = "work-1:0_aaaa1111:0"
        val newToken = "work-1:1_bbbb2222:0"
        val received = mutableListOf<Pair<Int, Int>>()

        SmsSentCallbackRegistry.register(newToken) { part, code -> received += part to code }
        try {
            assertFalse(SmsSentCallbackRegistry.dispatch(oldToken, 0, 1))
            assertTrue(received.isEmpty())
            assertTrue(SmsSentCallbackRegistry.dispatch(newToken, 0, BatchSmsSender.RESULT_OK))
            assertEquals(listOf(0 to BatchSmsSender.RESULT_OK), received)
        } finally {
            SmsSentCallbackRegistry.unregister(newToken)
        }
    }
}
