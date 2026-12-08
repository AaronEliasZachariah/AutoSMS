package com.elias.autosms.worker

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.elias.autosms.data.ContactGroup
import com.elias.autosms.data.GroupMember
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.SmsScheduleManager
import java.util.Calendar
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the REAL send path: the production [SmsWorker] (built with
 * TestListenableWorkerBuilder, so its own doWork runs) against the real Room database.
 *
 * Radio: on a device with a READY SIM and SMS support the real SmsManager/modem is used.
 * Otherwise (e.g. Firebase Test Lab virtual devices, where the SIM never reaches READY) the
 * test runs in FAKE RADIO MODE: [SmsWorker.radio] is set to [FakeRadio], which records
 * the exact (number, parts, sentIntents) the worker hands over and fires each part's SENT
 * PendingIntent with RESULT_OK (or RESULT_ERROR_GENERIC_FAILURE for chosen numbers). Every
 * step up to the radio (merge, split, progress record, SENT receiver, retry, reschedule,
 * notifications) is then the production code; only the modem is replaced.
 *
 * How a send is verified:
 *  - [SmsWorker.onHandingToRadio] (test-only observer, null in production) reports the exact
 *    number + text + part count the worker is about to give SmsManager, and the SENT action
 *    it will be answered on. The test registers its own receiver for that same action
 *    (before the send happens), so it sees every part's result code from the radio.
 *  - Worker result, per-number progress record, schedule state in the DB.
 *  - Real radio only, best effort: content://sms/sent via shell (asserted if readable).
 */
@RunWith(AndroidJUnit4::class)
class SmsSendingTest {

    private val permissions = buildList {
        add(Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    @get:Rule
    val grant: GrantPermissionRule = GrantPermissionRule.grant(*permissions)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext.applicationContext
    private val db get() = SmsScheduleDatabase.getDatabase(context)

    /** A unique marker per test, so the sent-box rows we look for are ours. */
    private val token = "T" + (System.currentTimeMillis() % 1_000_000).toString()

    private data class HandOff(
            val number: String,
            val text: String,
            val parts: Int,
            val action: String,
            /** Progress record (sms_send_progress) as it was just before this hand-off. */
            val progressBefore: String?
    )

    private data class SentResult(val action: String, val part: Int, val resultCode: Int)

    /** What [FakeRadio] received for one send. */
    private data class RadioSend(val number: String, val parts: List<String>, val sentIntents: Int)

    /**
     * Stands in for SmsManager. Splits like SmsManager (SmsMessage.divideMessage is what
     * SmsManager.divideMessage uses) and answers every part's SENT PendingIntent.
     */
    private inner class FakeRadio : SmsWorker.SmsRadio {
        val sends = Collections.synchronizedList(mutableListOf<RadioSend>())
        /** Numbers whose parts are answered with RESULT_ERROR_GENERIC_FAILURE. */
        val failNumbers: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

        override fun divideMessage(text: String): ArrayList<String> = divide(text)

        override fun send(number: String, parts: ArrayList<String>, sentIntents: ArrayList<PendingIntent>) {
            sends += RadioSend(number, parts.toList(), sentIntents.size)
            val code = if (number in failNumbers) SmsManager.RESULT_ERROR_GENERIC_FAILURE else Activity.RESULT_OK
            Log.i(TAG, "FAKE RADIO: to=$number parts=${parts.size} -> result $code")
            sentIntents.forEach { it.send(context, code, null) }
        }
    }

    /** Non-null in FAKE RADIO MODE. */
    private var fakeRadio: FakeRadio? = null

    private val handOffs = Collections.synchronizedList(mutableListOf<HandOff>())
    private val sentResults = Collections.synchronizedList(mutableListOf<SentResult>())
    private val receivers = Collections.synchronizedList(mutableListOf<BroadcastReceiver>())
    private val createdSchedules = mutableListOf<Long>()
    private val createdGroups = mutableListOf<Long>()

    /** App flags (review-prompt send counter etc.) restored after each test so other tests aren't affected. */
    private var appPrefsSnapshot: Map<String, *> = emptyMap<String, Any>()
    private val appPrefs get() = context.getSharedPreferences("autosms_prefs", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        requireTelephony()
        appPrefsSnapshot = HashMap(appPrefs.all)
        SmsWorker.onHandingToRadio = { number, text, parts, action ->
            val progress = context.getSharedPreferences("sms_send_progress", Context.MODE_PRIVATE)
                    .all.values.joinToString(",") { it.toString() }
            handOffs += HandOff(number, text, parts, action, progress)
            // Registered synchronously, before SmsManager is called, so no result is missed.
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    sentResults += SentResult(intent.action ?: "", intent.getIntExtra("part", -1), resultCode)
                }
            }
            ContextCompat.registerReceiver(
                    context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receivers += receiver
            Log.i(TAG, "Handing to radio: to=$number parts=$parts text=\"$text\"")
        }
    }

    @After
    fun tearDown(): Unit = runBlocking {
        SmsWorker.onHandingToRadio = null
        SmsWorker.radio = null
        receivers.forEach { runCatching { context.unregisterReceiver(it) } }
        val manager = SmsScheduleManager(context)
        createdSchedules.forEach {
            manager.cancelWork(it)
            db.smsScheduleDao().deleteById(it)
        }
        createdGroups.forEach { db.groupDao().deleteGroup(it) }
        context.getSharedPreferences("sms_send_progress", Context.MODE_PRIVATE).edit().clear().commit()
        appPrefs.edit().apply {
            clear()
            appPrefsSnapshot.forEach { (k, v) ->
                when (v) {
                    is Boolean -> putBoolean(k, v)
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is Float -> putFloat(k, v)
                    is String -> putString(k, v)
                }
            }
        }.commit()
        Unit
    }

    // ------------------------------------------------------------------ tests

    @Test
    fun singleRecipient_sendsOnce_radioOk_oneOffDisabled(): Unit = runBlocking {
        val text = "AutoSMS single $token"
        val id = insert(schedule(name = "Solo", number = "5556", message = text))

        val result = runWorker(id)

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(listOf("5556" to text), handOffs.map { it.number to it.text })
        assertEquals(1, handOffs[0].parts)
        assertAllPartsSentOk()
        assertRadioGot(listOf("5556" to text))
        assertFalse("one-off schedule must be disabled after sending",
                db.smsScheduleDao().getScheduleById(id)!!.isEnabled)
        assertProgressCleared(id)
        checkSentBox(listOf("5556" to text))
    }

    @Test
    fun multiRecipient_eachGetsOwnSms_progressRecordedPerNumber(): Unit = runBlocking {
        val text = "AutoSMS multi $token"
        val recipients = listOf(Recipient("Ann", "5556"), Recipient("Ben", "5558"), Recipient("Cat", "5560"))
        val (names, numbers) = SmsSchedule.packRecipients(recipients)
        val id = insert(schedule(name = names, number = numbers, message = text))

        val result = runWorker(id)

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(recipients.map { it.number to text }, handOffs.map { it.number to it.text })
        // Each earlier number was committed to the progress record before the next hand-off.
        handOffs.forEachIndexed { i, h ->
            recipients.take(i).forEach { earlier ->
                assertTrue("progress before send #$i should hold ${earlier.number}: ${h.progressBefore}",
                        h.progressBefore?.contains(earlier.number) == true)
            }
        }
        assertAllPartsSentOk()
        assertRadioGot(recipients.map { it.number to text })
        assertFalse(db.smsScheduleDao().getScheduleById(id)!!.isEnabled)
        assertProgressCleared(id)
        checkSentBox(recipients.map { it.number to text })
    }

    @Test
    fun groupSchedule_mergesNamePerMember_shortAndLongMultipart(): Unit = runBlocking {
        val groupId = db.groupDao().insertGroup(ContactGroup(name = "Send Test $token", colour = 0xFF1E88E5.toInt()))
        createdGroups += groupId
        db.groupDao().insertMember(GroupMember(groupId = groupId, name = "Alice Smith", number = "5556"))
        db.groupDao().insertMember(GroupMember(groupId = groupId, name = "Bob", number = "5558"))
        db.groupDao().insertMember(GroupMember(groupId = groupId, name = "", number = "5560"))

        // short: "Hi {name}"
        val shortId = insert(schedule(name = "Send Test", number = "", message = "Hi {name}, $token",
                groupId = groupId))
        assertEquals(ListenableWorker.Result.success(), runWorker(shortId))
        val expectedShort = listOf(
                "5556" to "Hi Alice, $token",
                "5558" to "Hi Bob, $token",
                "5560" to "Hi, $token" // no name: tag dropped, spacing tidied
        )
        assertEquals(expectedShort, handOffs.map { it.number to it.text })
        assertTrue(handOffs.all { it.parts == 1 })
        assertAllPartsSentOk()
        assertRadioGot(expectedShort)
        checkSentBox(expectedShort)

        // long (> 160 chars): must go multipart, merge still per member
        handOffs.clear(); sentResults.clear(); fakeRadio?.sends?.clear()
        val filler = " This is a deliberately long AutoSMS instrumented test message that has to be" +
                " split into several SMS parts by SmsManager.divideMessage before it is sent out."
        val longId = insert(schedule(name = "Send Test", number = "", message = "Hi {name}, L$token.$filler",
                groupId = groupId))
        assertEquals(ListenableWorker.Result.success(), runWorker(longId))
        val expectedLong = listOf(
                "5556" to "Hi Alice, L$token.$filler",
                "5558" to "Hi Bob, L$token.$filler",
                "5560" to "Hi, L$token.$filler"
        )
        assertEquals(expectedLong, handOffs.map { it.number to it.text })
        expectedLong.forEach { (_, t) -> assertTrue("test message must exceed 160 chars", t.length > 160) }
        handOffs.forEach { h ->
            assertTrue("long text must be multipart, was ${h.parts} part(s)", h.parts > 1)
            assertEquals(divide(h.text).size, h.parts)
        }
        assertAllPartsSentOk()
        assertRadioGot(expectedLong)
        checkSentBox(expectedLong)
    }

    @Test
    fun recurringSchedule_sendsAndReschedulesNextRun(): Unit = runBlocking {
        val text = "AutoSMS recurring $token"
        val id = insert(schedule(name = "Daily", number = "5556", message = text, recurring = true))
        val before = System.currentTimeMillis()

        assertEquals(ListenableWorker.Result.success(), runWorker(id))
        val after = System.currentTimeMillis()

        assertEquals(listOf("5556" to text), handOffs.map { it.number to it.text })
        assertAllPartsSentOk()
        assertRadioGot(listOf("5556" to text))
        val stored = db.smsScheduleDao().getScheduleById(id)!!
        assertTrue("recurring schedule must stay enabled", stored.isEnabled)
        val nextAt = context.getSharedPreferences("sms_alarm_times", Context.MODE_PRIVATE)
                .getLong("alarm_$id", 0)
        assertTrue("next alarm must be stored in the future (was $nextAt)", nextAt > after)
        val expected = setOf(SmsScheduleManager.nextTriggerAt(stored, before),
                SmsScheduleManager.nextTriggerAt(stored, after))
        assertTrue("next alarm $nextAt should be the next daily slot $expected", nextAt in expected)
        Log.i(TAG, "Recurring schedule $id next run at $nextAt (in ${(nextAt - after) / 60000} min)")
    }

    @Test
    fun retry_neverResendsNumbersAlreadyHandedToRadio(): Unit = runBlocking {
        val text = "AutoSMS retry $token"
        val recipients = listOf(Recipient("Ann", "5556"), Recipient("Ben", "5558"), Recipient("Cat", "5560"))
        val (names, numbers) = SmsSchedule.packRecipients(recipients)
        val id = insert(schedule(name = names, number = numbers, message = text))
        val workId = UUID.randomUUID()

        // Earlier attempt of the SAME WorkRequest already handed 5556 to the radio, then died.
        context.getSharedPreferences("sms_send_progress", Context.MODE_PRIVATE).edit()
                .putString("s_$id", "$workId|5556").commit()

        val retry = runWorker(id, workId = workId, attempt = 1,
                scheduledTime = System.currentTimeMillis() - 10 * 60_000L)
        assertEquals(ListenableWorker.Result.success(), retry)
        assertEquals("retry must only send to the numbers not yet sent",
                listOf("5558", "5560"), handOffs.map { it.number })
        assertAllPartsSentOk()
        assertRadioGot(listOf("5558" to text, "5560" to text))
        assertProgressCleared(id)
        assertFalse(db.smsScheduleDao().getScheduleById(id)!!.isEnabled)

        // Running the same job again after it finished must not send anything.
        handOffs.clear()
        assertEquals(ListenableWorker.Result.success(), runWorker(id, workId = workId, attempt = 2))
        assertTrue("re-run of a finished one-off must not send: $handOffs", handOffs.isEmpty())
        checkSentBox(listOf("5558" to text, "5560" to text))
    }

    /**
     * The radio fails one number of three. Documented behaviour: the worker returns retry()
     * (up to MAX_ATTEMPTS runs), each retry sends ONLY the failed number (the others are in
     * the progress record), and on the last attempt it gives up: success (others went out),
     * one-off disabled, progress cleared, and a "sent / failed" notification is posted.
     * Runs only with the fake radio: a real modem can't be told to fail one number.
     */
    @Test
    fun radioFailureForOneNumber_retriesOnlyThatNumber_thenNotifies(): Unit = runBlocking {
        val radio = fakeRadio
        org.junit.Assume.assumeTrue("needs FAKE RADIO MODE to inject a radio failure", radio != null)
        radio!!.failNumbers += "5558"
        val text = "AutoSMS fail $token"
        val recipients = listOf(Recipient("Ann", "5556"), Recipient("Ben", "5558"), Recipient("Cat", "5560"))
        val (names, numbers) = SmsSchedule.packRecipients(recipients)
        val id = insert(schedule(name = names, number = numbers, message = text))
        val workId = UUID.randomUUID()
        val progress = context.getSharedPreferences("sms_send_progress", Context.MODE_PRIVATE)
        context.getSystemService(NotificationManager::class.java).cancel("sent_$id", 0)

        // Attempt 1: all three handed over, 5558 fails -> retry, progress keeps the two that went.
        assertEquals(ListenableWorker.Result.retry(), runWorker(id, workId = workId, attempt = 0))
        assertEquals(recipients.map { it.number }, radio.sends.map { it.number })
        val afterFirst = progress.getString("s_$id", null)
        assertNotNull("progress must survive a retry", afterFirst)
        val kept = afterFirst!!.substringAfter("|").split(SmsSchedule.RECIPIENT_SEPARATOR).toSet()
        assertEquals("progress after attempt 1", setOf("5556", "5560"), kept)
        assertTrue("one-off must stay enabled while retrying", db.smsScheduleDao().getScheduleById(id)!!.isEnabled)
        assertNoSentNotification(id)

        // Attempt 2: only 5558 is re-sent; it fails again -> retry.
        radio.sends.clear()
        assertEquals(ListenableWorker.Result.retry(),
                runWorker(id, workId = workId, attempt = 1, scheduledTime = System.currentTimeMillis() - 10 * 60_000L))
        assertEquals("retry must resend only the failed number", listOf("5558"), radio.sends.map { it.number })
        assertTrue(db.smsScheduleDao().getScheduleById(id)!!.isEnabled)

        // Attempt 3 (last): only 5558 again, fails -> give up: success, disabled, notified.
        radio.sends.clear()
        assertEquals(ListenableWorker.Result.success(),
                runWorker(id, workId = workId, attempt = SmsWorker.MAX_ATTEMPTS - 1,
                        scheduledTime = System.currentTimeMillis() - 20 * 60_000L))
        assertEquals("last attempt must resend only the failed number", listOf("5558"), radio.sends.map { it.number })
        assertTrue("every hand-off carried the exact text", handOffs.all { it.text == text })
        assertFalse("one-off disabled once the others went out", db.smsScheduleDao().getScheduleById(id)!!.isEnabled)
        assertProgressCleared(id)
        assertSentNotificationPosted(id)

        // A further run of the finished job sends nothing.
        radio.sends.clear()
        assertEquals(ListenableWorker.Result.success(), runWorker(id, workId = workId, attempt = 2))
        assertTrue(radio.sends.isEmpty())
    }

    // ------------------------------------------------------------------ helpers

    /** Real radio when the device can send; otherwise installs [FakeRadio] (FAKE RADIO MODE). */
    private fun requireTelephony() {
        val pm = context.packageManager
        val hasTelephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        val hasMessaging = Build.VERSION.SDK_INT < 33 ||
                pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING)
        val sms = runCatching { smsManager() }.getOrNull()
        val tm = context.getSystemService(TelephonyManager::class.java)
        val simState = tm?.simState ?: -1
        Log.i(TAG, "Device ${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT}: " +
                "telephony=$hasTelephony messaging=$hasMessaging smsManager=${sms != null} simState=$simState " +
                "operator=${tm?.networkOperatorName}")
        val canSend = hasTelephony && hasMessaging && sms != null && simState == TelephonyManager.SIM_STATE_READY
        if (canSend) {
            Log.i(TAG, "REAL RADIO MODE")
            return
        }
        Log.w(TAG, "FAKE RADIO MODE: device can't send (telephony=$hasTelephony messaging=$hasMessaging " +
                "smsManager=${sms != null} simState=$simState, READY=${TelephonyManager.SIM_STATE_READY}); " +
                "everything up to the radio is real, the modem is faked")
        fakeRadio = FakeRadio().also { SmsWorker.radio = it }
    }

    /** How the message is split into parts: SmsManager's split on a real radio, the same rules otherwise. */
    private fun divide(text: String): ArrayList<String> =
            if (fakeRadio == null) smsManager().divideMessage(text)
            else runCatching { smsManager().divideMessage(text) }.getOrNull() ?: fallbackDivide(text)

    /**
     * Used only if SmsManager.divideMessage itself is unavailable on a radio-less device:
     * splits by SMS segment size, with the part count checked against the platform's
     * SmsMessage.calculateLength. (Test texts are plain ASCII, so no extended-table septets.)
     */
    private fun fallbackDivide(text: String): ArrayList<String> {
        val (count, _, _, unitSize) = SmsMessage.calculateLength(text, false).toList()
        if (count <= 1) return arrayListOf(text)
        val perPart = if (unitSize == SmsMessage.ENCODING_7BIT) 153 else 67
        val parts = ArrayList(text.chunked(perPart))
        assertEquals("fallback split of \"$text\" vs calculateLength", count, parts.size)
        return parts
    }

    /** FAKE RADIO MODE: the radio got exactly these sends, parts re-joining to the text, one SENT intent per part. */
    private fun assertRadioGot(expected: List<Pair<String, String>>) {
        val radio = fakeRadio ?: return
        val sends = radio.sends.toList()
        assertEquals("numbers + texts handed to the radio", expected, sends.map { it.number to it.parts.joinToString("") })
        sends.forEach { s ->
            val text = s.parts.joinToString("")
            assertEquals("parts for ${s.number}", divide(text), s.parts)
            assertEquals("one SENT intent per part for ${s.number}", s.parts.size, s.sentIntents)
        }
    }

    private fun sentNotificationShown(id: Long): Boolean =
            context.getSystemService(NotificationManager::class.java).activeNotifications
                    .any { it.tag == "sent_$id" && it.packageName == context.packageName }

    private fun assertNoSentNotification(id: Long) =
            assertFalse("no sent/failed notification while still retrying", sentNotificationShown(id))

    private fun assertSentNotificationPosted(id: Long) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            Log.w(TAG, "Notifications disabled on this device, skipping failure-notification check")
            return
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (!sentNotificationShown(id) && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertTrue("a sent/failed notification must be posted after the last attempt", sentNotificationShown(id))
    }

    private fun smsManager(): SmsManager =
            if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()

    private fun schedule(
            name: String,
            number: String,
            message: String,
            recurring: Boolean = false,
            groupId: Long? = null
    ): SmsSchedule {
        val now = Calendar.getInstance()
        return SmsSchedule(
                contactName = name,
                phoneNumber = number,
                message = message,
                hour = now.get(Calendar.HOUR_OF_DAY),
                minute = now.get(Calendar.MINUTE),
                frequency = SmsSchedule.FREQUENCY_DAILY,
                isRecurring = recurring,
                startDate = now.timeInMillis,
                groupId = groupId
        )
    }

    private suspend fun insert(s: SmsSchedule): Long =
            db.smsScheduleDao().insert(s).also { createdSchedules += it }

    private suspend fun runWorker(
            scheduleId: Long,
            workId: UUID = UUID.randomUUID(),
            attempt: Int = 0,
            scheduledTime: Long = System.currentTimeMillis()
    ): ListenableWorker.Result {
        val worker = TestListenableWorkerBuilder<SmsWorker>(context)
                .setId(workId)
                .setRunAttemptCount(attempt)
                .setInputData(workDataOf("scheduleId" to scheduleId, "scheduled_time" to scheduledTime))
                .build()
        return worker.doWork().also { Log.i(TAG, "SmsWorker($scheduleId, attempt $attempt) -> $it") }
    }

    /** Every part of every hand-off got its SENT callback, and all were RESULT_OK. */
    private fun assertAllPartsSentOk() {
        if (fakeRadio != null) assertTrue("FAKE RADIO MODE but no hand-offs recorded", handOffs.isNotEmpty())
        val expected = handOffs.sumOf { it.parts }
        val deadline = System.currentTimeMillis() + 15_000
        while (sentResults.size < expected && System.currentTimeMillis() < deadline) Thread.sleep(200)
        val snapshot = sentResults.toList()
        Log.i(TAG, "SENT results: $snapshot")
        handOffs.forEach { h ->
            val forThis = snapshot.filter { it.action == h.action }
            assertEquals("SENT callbacks for ${h.number} (${h.parts} part(s)): $forThis",
                    (0 until h.parts).toSet(), forThis.map { it.part }.toSet())
            forThis.forEach {
                assertEquals("radio result for ${h.number} part ${it.part} " +
                        "(RESULT_OK=${Activity.RESULT_OK}, got ${it.resultCode})",
                        Activity.RESULT_OK, it.resultCode)
            }
        }
    }

    private fun assertProgressCleared(id: Long) {
        val left = context.getSharedPreferences("sms_send_progress", Context.MODE_PRIVATE).getString("s_$id", null)
        assertEquals("progress record should be cleared once the job is done", null, left)
    }

    /** Looks for our messages in the system sent box; asserts only when shell may read it. */
    private fun checkSentBox(expected: List<Pair<String, String>>) {
        if (fakeRadio != null) return // nothing reaches the sent box without a modem
        val deadline = System.currentTimeMillis() + 15_000
        var out: String
        var missing: List<Pair<String, String>>
        do {
            out = shell("content query --uri content://sms/sent --projection address:body")
            val permitted = out.contains("Row:") || out.contains("No result found")
            if (!permitted) {
                Log.w(TAG, "content://sms/sent not readable here, skipping sent-box check: ${out.take(300)}")
                return
            }
            missing = expected.filter { (num, body) ->
                out.lines().none { it.contains("address=$num") && it.contains("body=$body") }
            }
            if (missing.isEmpty()) break
            Thread.sleep(500)
        } while (System.currentTimeMillis() < deadline)
        Log.i(TAG, "Sent box rows with $token:\n" + out.lines().filter { it.contains(token) }.joinToString("\n"))
        assertTrue("messages missing from content://sms/sent: $missing", missing.isEmpty())
    }

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(cmd)
        assertNotNull(pfd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    companion object {
        private const val TAG = "SmsSendingTest"
    }
}
