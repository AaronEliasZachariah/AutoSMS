package com.elias.autosms.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.util.Log
import android.graphics.Rect
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import org.hamcrest.Matchers.not
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.elias.autosms.R
import com.elias.autosms.data.SmsScheduleDatabase
import com.google.android.material.timepicker.MaterialTimePicker
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import com.google.android.material.R as MR

/**
 * Walks the Groups feature end to end on a real UI: Main -> Add schedule -> verify
 * "Choose group" is disabled with no groups -> tap "Create a group" link -> GroupsActivity ->
 * New group sheet -> add two members -> save -> return to schedule with group auto-selected ->
 * save schedule -> list shows the group chip -> open Groups from menu -> delete group -> empty.
 */
@RunWith(AndroidJUnit4::class)
class GroupsWalkthroughTest {

    // Only permissions the app declares in its manifest can be granted (READ_CONTACTS is
    // deliberately not declared: the contact picker uses ACTION_PICK).
    private val permissions = buildList {
        add(Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    @get:Rule
    val grant: org.junit.rules.RuleChain = org.junit.rules.RuleChain
            .outerRule(object : org.junit.rules.ExternalResource() {
                override fun before() {
                    // Fixture recipients must never reach a real radio. Skip before granting SMS.
                    val ctx = instrumentation.targetContext
                    org.junit.Assume.assumeFalse(ctx.packageManager.hasSystemFeature(
                            android.content.pm.PackageManager.FEATURE_TELEPHONY))
                    val db = SmsScheduleDatabase.getDatabase(ctx).openHelper.readableDatabase
                    for (table in listOf("sms_schedules", "contact_groups")) {
                        db.query("SELECT 1 FROM $table LIMIT 1").use {
                            org.junit.Assume.assumeFalse(it.moveToFirst())
                        }
                    }
                }
            })
            .around(GrantPermissionRule.grant(*permissions))

    private val groupName = "Walk Group"
    private val message = "Hi {name}"
    private var scenario: ActivityScenario<MainActivity>? = null
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device: UiDevice get() = UiDevice.getInstance(instrumentation)
    private val pkg get() = instrumentation.targetContext.packageName

    private fun pause() = Thread.sleep(1500)

    /** Retry [block] until it passes or [timeoutMs] runs out (Room/LiveData work is async). */
    private fun eventually(timeoutMs: Long = 8000, block: () -> Unit) {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            try { block(); return } catch (t: Throwable) {
                if (System.currentTimeMillis() > end) throw t
                Thread.sleep(250)
            }
        }
    }

    /** True if [block] ran without throwing (for optional UI, e.g. a one-off dialog). */
    private fun attempt(block: () -> Unit): Boolean = try { block(); true } catch (t: Throwable) { false }

    private fun shell(cmd: String) {
        try {
            instrumentation.uiAutomation.executeShellCommand(cmd).close()
        } catch (t: Throwable) {
            Log.w(TAG, "shell '$cmd' failed", t)
        }
    }

    private fun resumedActivity(): Activity? {
        var a: Activity? = null
        instrumentation.runOnMainSync {
            a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
        }
        return a
    }

    @Before
    fun setUp() {
        // Pre-clear the launch-time system prompts so no dialog sits over the walkthrough:
        // "Alarms & reminders" (denied by default on API 34 for new installs) and the
        // battery-optimisation tip. Both are also dismissed below if they still appear.
        if (Build.VERSION.SDK_INT >= 31) shell("appops set $pkg SCHEDULE_EXACT_ALARM allow")
        shell("cmd deviceidle whitelist +$pkg")
    }

    @After
    fun tearDown() {
        scenario?.close()
        val ctx = instrumentation.targetContext
        val repo = com.elias.autosms.repository.SmsScheduleRepository(ctx)
        val groups = SmsScheduleDatabase.getDatabase(ctx).groupDao()
        runBlocking {
            repo.getEnabledSchedules().filter { it.message == message && it.groupId != null }
                    .forEach { repo.delete(it) }
            groups.getGroupsWithCount().filter { it.name == groupName }.forEach { groups.deleteGroup(it.id) }
        }
        shell("cmd deviceidle whitelist -$pkg")
    }

    @Test
    fun groupWalkthrough_createGroupScheduleAndDelete() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        pause()
        dismissStartupPrompts()

        // New schedule -> verify "Choose group" is disabled with the small link shown.
        eventually { onView(withId(R.id.fabAdd)).check(matches(isDisplayed())) }
        onView(withId(R.id.fabAdd)).perform(click())
        pause()
        eventually { onView(withId(R.id.buttonCreateGroupLink)).check(matches(isDisplayed())) }
        onView(withId(R.id.buttonSendGroup)).check(matches(not(isEnabled())))
        pause()

        // Tap "Create a group" -> opens GroupsActivity -> create group via editor sheet.
        scrollAndClick(R.id.buttonCreateGroupLink)
        pause()
        onView(withId(R.id.editSheetGroupName)).inRoot(isDialog()).perform(replaceText(groupName), closeSoftKeyboard())
        pause()

        // Add two people by number inside the sheet.
        for (number in listOf("5554", "5556")) {
            onView(withId(R.id.buttonSheetAddNumber)).inRoot(isDialog()).perform(click())
            pause()
            onView(withId(R.id.editInlineMemberNumber)).inRoot(isDialog()).perform(replaceText(number), closeSoftKeyboard())
            pause()
            onView(withId(R.id.buttonInlineAdd)).inRoot(isDialog()).perform(click())
            pause()
            eventually { onView(allOf(withId(R.id.textMemberName), withText(number))).inRoot(isDialog()).check(matches(isDisplayed())) }
        }
        onView(withId(R.id.buttonSheetSave)).inRoot(isDialog()).perform(click())
        pause()

        // Return to Add/Edit schedule; newly created group is auto-selected.
        eventually { onView(withId(R.id.textSelectedGroupName)).check(matches(withText(groupName))) }
        onView(withId(R.id.buttonSendGroup)).check(matches(isEnabled()))
        pause()

        bringIntoView(R.id.editTextMessage)
        onView(withId(R.id.editTextMessage)).perform(replaceText(message), closeSoftKeyboard())
        hideKeyboard()
        pause()

        setFutureTime()
        pause()

        bringIntoView(R.id.buttonSave)
        val editor = checkNotNull(resumedActivity())
        instrumentation.runOnMainSync {
            val save = editor.findViewById<View>(R.id.buttonSave)
            save.performClick()
            save.performClick()
        }
        pause()

        // Schedule list shows the group chip.
        eventually { onView(allOf(withId(R.id.chipGroup), withText(groupName))).check(matches(isDisplayed())) }
        onView(withText(message)).check(matches(isDisplayed()))
        val dao = SmsScheduleDatabase.getDatabase(instrumentation.targetContext).smsScheduleDao()
        assertEquals("two rapid saves must create one row", 1, runBlocking { dao.getEnabledSchedules().size })
        pause()

        // Open Groups from main menu and delete the group.
        onView(withId(R.id.action_groups)).perform(click())
        pause()
        eventually { onView(withId(R.id.buttonDelete)).check(matches(isDisplayed())) }
        onView(withId(R.id.buttonDelete)).perform(click())
        pause()
        eventually { onView(withText(R.string.delete_button)).inRoot(isDialog()).check(matches(isDisplayed())) }
        onView(withText(R.string.delete_button)).inRoot(isDialog()).perform(click())

        val toastSeen = device.wait(Until.hasObject(By.text("Group deleted")), 3000) == true
        Log.i(TAG, "'Group deleted' toast seen: $toastSeen")
        pause()
        eventually { onView(withId(R.id.emptyView)).check(matches(isDisplayed())) }
        val left = runBlocking {
            SmsScheduleDatabase.getDatabase(instrumentation.targetContext).groupDao().getGroupsWithCount()
        }
        assertTrue("group still in database: $left", left.isEmpty())
        pause()
    }

    /** Dismiss the exact-alarm explainer / battery tip ("Later") if either is still shown. */
    private fun dismissStartupPrompts() {
        repeat(2) {
            if (attempt { onView(withText(R.string.later)).inRoot(isDialog()).perform(click()) }) pause()
        }
        // With SEND_SMS pre-granted the disclosure is skipped; pass it if it shows anyway.
        if (attempt { onView(withText(R.string.disclosure_continue)).perform(scrollTo(), click()) }) pause()
    }

    /**
     * Opens the real Material time picker, sets now + 2 hours through its public API
     * (setHour/setMinute, independent of the picker's internal layout and clock/keyboard
     * mode), then confirms with its OK button. Verifies the screen shows the chosen time.
     */
    private fun setFutureTime() {
        val target = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 2) }
        val h24 = target.get(Calendar.HOUR_OF_DAY)
        val minute = target.get(Calendar.MINUTE)

        scrollAndClick(R.id.buttonSelectTime)
        pause()

        val activity = resumedActivity() as AppCompatActivity
        var picker: MaterialTimePicker? = null
        eventually {
            instrumentation.runOnMainSync {
                activity.supportFragmentManager.executePendingTransactions()
                picker = activity.supportFragmentManager.findFragmentByTag("TIME_PICKER") as? MaterialTimePicker
            }
            checkNotNull(picker) { "time picker not shown" }
        }
        instrumentation.runOnMainSync {
            picker!!.setHour(h24)
            picker!!.setMinute(minute)
        }
        pause()
        onView(withText(MR.string.mtrl_timepicker_confirm)).inRoot(isDialog()).perform(click())
        // Wait for the picker dialog to be fully gone before touching the screen again.
        eventually {
            var stillShown = false
            instrumentation.runOnMainSync {
                activity.supportFragmentManager.executePendingTransactions()
                stillShown = activity.supportFragmentManager.findFragmentByTag("TIME_PICKER") != null
            }
            check(!stillShown) { "time picker still showing" }
        }
        instrumentation.waitForIdleSync()

        val expected = android.text.format.DateFormat.getTimeFormat(activity).format(target.time)
        eventually {
            var shown = ""
            instrumentation.runOnMainSync {
                shown = activity.findViewById<TextView>(R.id.textSelectedTime).text.toString()
            }
            assertEquals("selected time", expected, shown)
        }
    }

    /** Close the soft keyboard and wait until the IME inset is actually gone. */
    private fun hideKeyboard() {
        attempt { onView(isRoot()).perform(closeSoftKeyboard()) }
        val a = resumedActivity() ?: return
        val end = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < end) {
            var imeVisible = false
            instrumentation.runOnMainSync {
                imeVisible = ViewCompat.getRootWindowInsets(a.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            if (!imeVisible) break
            Thread.sleep(200)
        }
        instrumentation.waitForIdleSync()
    }

    /**
     * Scroll [id] fully into the visible part of its ScrollView. Tries Espresso's scrollTo()
     * first; if that leaves it clipped, scrolls the enclosing ScrollView directly, accounting
     * for its padding (ScrollView's own scroll-into-view ignores padding).
     */
    private fun bringIntoView(id: Int) {
        hideKeyboard()
        if (attempt { onView(withId(id)).perform(scrollTo()) }) return
        val a = resumedActivity() ?: return
        instrumentation.runOnMainSync {
            val target = a.findViewById<View>(id) ?: return@runOnMainSync
            var p = target.parent
            while (p != null && p !is ScrollView) p = p.parent
            val sv = p as? ScrollView ?: return@runOnMainSync
            val r = Rect(0, 0, target.width, target.height)
            sv.offsetDescendantRectToMyCoords(target, r)
            val viewport = sv.height - sv.paddingTop - sv.paddingBottom
            // r is in content coordinates (already includes the child offset, not scrollY).
            val y = r.top - sv.paddingTop - (viewport - r.height()) / 2
            sv.scrollTo(0, y.coerceAtLeast(0))
        }
        instrumentation.waitForIdleSync()
    }

    private fun scrollAndClick(id: Int) {
        eventually {
            bringIntoView(id)
            onView(withId(id)).check(matches(isDisplayed()))
            onView(withId(id)).perform(click())
        }
    }

    private companion object {
        const val TAG = "GroupsWalkthroughTest"
    }
}
