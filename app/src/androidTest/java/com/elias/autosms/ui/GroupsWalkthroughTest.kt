package com.elias.autosms.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.util.Log
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.openActionBarOverflowOrOptionsMenu
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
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
 * Walks the Groups feature end to end on a real UI: Groups -> new group -> two members by
 * number -> group schedule ("Hi {name}", ~1 min ahead) -> list shows the group chip ->
 * delete group -> group list empty. Pauses between steps keep a recorded video watchable.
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
    val grant: GrantPermissionRule = GrantPermissionRule.grant(*permissions)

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
        // Start clean in case an earlier run left the group behind.
        SmsScheduleDatabase.getDatabase(instrumentation.targetContext).clearAllTables()
        // Pre-clear the launch-time system prompts so no dialog sits over the walkthrough:
        // "Alarms & reminders" (denied by default on API 34 for new installs) and the
        // battery-optimisation tip. Both are also dismissed below if they still appear.
        if (Build.VERSION.SDK_INT >= 31) shell("appops set $pkg SCHEDULE_EXACT_ALARM allow")
        shell("cmd deviceidle whitelist +$pkg")
    }

    @After
    fun tearDown() {
        scenario?.close()
        SmsScheduleDatabase.getDatabase(instrumentation.targetContext).clearAllTables()
        shell("cmd deviceidle whitelist -$pkg")
    }

    @Test
    fun groupWalkthrough_createGroupScheduleAndDelete() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        pause()
        dismissStartupPrompts()

        // Open Groups.
        openGroups()
        pause()

        // Create group.
        onView(withId(R.id.fabAddGroup)).perform(click())
        pause()
        onView(withId(R.id.editGroupName)).inRoot(isDialog()).perform(replaceText(groupName), closeSoftKeyboard())
        pause()
        onView(withText(R.string.group_save)).inRoot(isDialog()).perform(click())
        pause()

        // Group detail opens: add two people by number.
        eventually { onView(withId(R.id.buttonAddNumber)).check(matches(isDisplayed())) }
        for (number in listOf("5554", "5556")) {
            onView(withId(R.id.buttonAddNumber)).perform(click())
            pause()
            onView(withId(R.id.editMemberNumber)).inRoot(isDialog()).perform(replaceText(number), closeSoftKeyboard())
            pause()
            onView(withText(R.string.group_member_add)).inRoot(isDialog()).perform(click())
            pause()
            // The row's number line holds the same text but is GONE when there is no name.
            eventually { onView(allOf(withId(R.id.textMemberName), withText(number))).check(matches(isDisplayed())) }
        }
        pause()

        // Back to Groups, then Main.
        pressBack(); pause()
        eventually { onView(withText(groupName)).check(matches(isDisplayed())) }
        pressBack(); pause()

        // New schedule -> send to group.
        eventually { onView(withId(R.id.fabAdd)).check(matches(isDisplayed())) }
        onView(withId(R.id.fabAdd)).perform(click())
        pause()
        onView(withId(R.id.buttonSendGroup)).perform(scrollTo(), click())
        pause()
        pickGroup()
        pause()

        onView(withId(R.id.editTextMessage)).perform(scrollTo(), replaceText(message), closeSoftKeyboard())
        pause()

        setTimeOneMinuteAhead()
        pause()

        onView(withId(R.id.buttonSave)).perform(scrollTo(), click())
        pause()

        // Schedule list shows the group chip.
        eventually { onView(allOf(withId(R.id.chipGroup), withText(groupName))).check(matches(isDisplayed())) }
        onView(withText(message)).check(matches(isDisplayed()))
        pause()

        // Delete the group from the Groups screen.
        openGroups()
        pause()
        eventually { onView(withId(R.id.buttonDelete)).check(matches(isDisplayed())) }
        onView(withId(R.id.buttonDelete)).perform(click())
        pause()
        eventually { onView(withText(R.string.delete_button)).inRoot(isDialog()).check(matches(isDisplayed())) }
        onView(withText(R.string.delete_button)).inRoot(isDialog()).perform(click())

        // "Group deleted" toast: best effort only. Toasts are system windows on API 30+ and
        // not reliably visible to Espresso or UiAutomator, so the hard checks are the empty
        // list and the database.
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

    /** The Groups action sits in the toolbar when there's room, otherwise in the overflow. */
    private fun openGroups() {
        eventually(5000) {
            if (!attempt { onView(withId(R.id.action_groups)).perform(click()) }) {
                openActionBarOverflowOrOptionsMenu(instrumentation.targetContext)
                onView(withText(R.string.groups_menu)).perform(click())
            }
        }
    }

    /** Opens the group dropdown and picks [groupName]; groups load async in onResume. */
    private fun pickGroup() {
        eventually {
            onView(withId(R.id.autoCompleteGroup)).perform(scrollTo(), click())
            pause()
            try {
                onView(withText(groupName)).inRoot(isPlatformPopup()).perform(click())
            } catch (t: Throwable) {
                // Close an empty/unloaded popup before retrying (no back press: it would leave the screen).
                val a = resumedActivity()
                instrumentation.runOnMainSync {
                    a?.findViewById<android.widget.AutoCompleteTextView>(R.id.autoCompleteGroup)?.dismissDropDown()
                }
                throw t
            }
        }
        eventually { onView(withId(R.id.autoCompleteGroup)).check(matches(withText(groupName))) }
    }

    /**
     * Opens the real Material time picker, sets now + ~1 minute through its public API
     * (setHour/setMinute, independent of the picker's internal layout and clock/keyboard
     * mode), then confirms with its OK button. Verifies the screen shows the chosen time.
     */
    private fun setTimeOneMinuteAhead() {
        val target = Calendar.getInstance().apply { add(Calendar.SECOND, 75) }
        val h24 = target.get(Calendar.HOUR_OF_DAY)
        val minute = target.get(Calendar.MINUTE)

        onView(withId(R.id.buttonSelectTime)).perform(scrollTo(), click())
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

        val h12 = if (h24 % 12 == 0) 12 else h24 % 12
        val expected = "%d:%02d %s".format(h12, minute, if (h24 < 12) "AM" else "PM")
        eventually {
            var shown = ""
            instrumentation.runOnMainSync {
                shown = activity.findViewById<TextView>(R.id.textSelectedTime).text.toString()
            }
            assertEquals("selected time", expected, shown)
        }
    }

    private companion object {
        const val TAG = "GroupsWalkthroughTest"
    }
}
