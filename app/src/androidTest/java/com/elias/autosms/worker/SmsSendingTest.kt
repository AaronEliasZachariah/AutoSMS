package com.elias.autosms.worker

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the REAL send path: the production [SmsWorker] (built with
 * TestListenableWorkerBuilder, so its own doWork runs) against the real Room database and
 * the device's real SmsManager/modem. Nothing is mocked. On Firebase Test Lab virtual
 * devices the emulated modem answers each part's SENT PendingIntent with RESULT_OK.
 *
 * How a send is verified:
 *  - [SmsWorker.onHandingToRadio] (test-only observer, null in production) reports the exact
 *    number + text + part count the worker is about to give SmsManager, and the SENT action
 *    it will be answered on. The test registers its own receiver for that same action
 *    (before the send happens), so it sees every part's result code from the radio.
 *  - Worker result, per-number progress record, schedule state in the DB.
 *  - Best effort: content://sms/sent via shell (asserted only if the query is permitted).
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
        checkSentBox(expectedShort)

        // long (> 160 chars): must go multipart, merge still per member
        handOffs.clear(); sentResults.clear()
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
            assertEquals(smsManager().divideMessage(h.text).size, h.parts)
        }
        assertAllPartsSentOk()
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
        assertProgressCleared(id)
        assertFalse(db.smsScheduleDao().getScheduleById(id)!!.isEnabled)

        // Running the same job again after it finished must not send anything.
        handOffs.clear()
        assertEquals(ListenableWorker.Result.success(), runWorker(id, workId = workId, attempt = 2))
        assertTrue("re-run of a finished one-off must not send: $handOffs", handOffs.isEmpty())
        checkSentBox(listOf("5558" to text, "5560" to text))
    }

    // ------------------------------------------------------------------ helpers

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
        if (!hasTelephony || !hasMessaging || sms == null) {
            fail("DEVICE CANNOT SEND SMS: telephony=$hasTelephony messaging=$hasMessaging " +
                    "smsManager=${sms != null} on ${Build.MODEL} API ${Build.VERSION.SDK_INT}. " +
                    "This is a device limitation, not an app pass/fail.")
        }
        if (simState != TelephonyManager.SIM_STATE_READY) {
            fail("DEVICE CANNOT SEND SMS: SIM state is $simState (READY=${TelephonyManager.SIM_STATE_READY}) " +
                    "on ${Build.MODEL} API ${Build.VERSION.SDK_INT}.")
        }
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
