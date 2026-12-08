package com.elias.autosms.ui

import android.Manifest
import android.os.Build
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.elias.autosms.R
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.instanceOf
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import com.google.android.material.R as MR

/**
 * Walks the Groups feature end to end on a real UI: disclosure -> Groups -> new group ->
 * two members by number -> group schedule ("Hi {name}", ~1 min ahead) -> list shows the
 * group chip -> delete group -> "Group deleted". Pauses between steps keep a recorded video watchable.
 */
@RunWith(AndroidJUnit4::class)
class GroupsWalkthroughTest {

    private val permissions = buildList {
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    @get:Rule
    val grant: GrantPermissionRule = GrantPermissionRule.grant(*permissions)

    private val groupName = "Walk Group"
    private var scenario: ActivityScenario<MainActivity>? = null
    private val device: UiDevice get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun pause() = Thread.sleep(1500)

    /** Run [block]; ignore it if the optional UI isn't there (e.g. a one-off dialog). */
    private fun optional(block: () -> Unit) {
        try { block() } catch (e: Exception) { /* not shown */ } catch (e: androidx.test.espresso.NoMatchingViewException) {}
    }

    @Before
    fun setUp() {
        // Start clean in case an earlier run left the group behind.
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = com.elias.autosms.data.SmsScheduleDatabase.getDatabase(ctx)
        db.clearAllTables()
    }

    @After
    fun tearDown() {
        scenario?.close()
    }

    @Test
    fun groupWalkthrough_createGroupScheduleAndDelete() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        pause()

        // Prominent disclosure: with SEND_SMS pre-granted the app skips it; if it is shown, pass it.
        optional {
            onView(withText(R.string.disclosure_continue)).perform(click())
            pause()
        }
        // Optional "exact alarms" explainer on API 31+.
        optional {
            onView(withText(R.string.later)).inRoot(isDialog()).perform(click())
            pause()
        }

        // Open Groups.
        onView(withId(R.id.action_groups)).perform(click())
        pause()

        // Create group.
        onView(withId(R.id.fabAddGroup)).perform(click())
        pause()
        onView(withId(R.id.editGroupName)).inRoot(isDialog()).perform(replaceText(groupName), closeSoftKeyboard())
        pause()
        onView(withText(R.string.group_save)).inRoot(isDialog()).perform(click())
        pause()

        // Group detail opens: add two people by number.
        for (number in listOf("5554", "5556")) {
            onView(withId(R.id.buttonAddNumber)).perform(click())
            pause()
            onView(withId(R.id.editMemberNumber)).inRoot(isDialog()).perform(replaceText(number), closeSoftKeyboard())
            pause()
            onView(withText(R.string.group_member_add)).inRoot(isDialog()).perform(click())
            pause()
        }
        onView(withText("5556")).check(matches(isDisplayed()))
        pause()

        // Back to Groups, then Main.
        pressBack(); pause()
        onView(withText(groupName)).check(matches(isDisplayed()))
        pressBack(); pause()

        // New schedule -> send to group.
        onView(withId(R.id.fabAdd)).perform(click())
        pause()
        onView(withId(R.id.buttonSendGroup)).perform(scrollTo(), click())
        pause()
        onView(withId(R.id.autoCompleteGroup)).perform(scrollTo(), click())
        pause()
        onView(withText(groupName)).inRoot(isPlatformPopup()).perform(click())
        pause()

        onView(withId(R.id.editTextMessage)).perform(scrollTo(), replaceText("Hi {name}"), closeSoftKeyboard())
        pause()

        setTimeOneMinuteAhead()
        pause()

        onView(withId(R.id.buttonSave)).perform(scrollTo(), click())
        pause()

        // Schedule list shows the group chip.
        onView(allOf(withId(R.id.chipGroup), withText(groupName))).check(matches(isDisplayed()))
        onView(withText("Hi {name}")).check(matches(isDisplayed()))
        pause()

        // Delete the group from the Groups screen.
        onView(withId(R.id.action_groups)).perform(click())
        pause()
        onView(withId(R.id.buttonDelete)).perform(click())
        pause()
        onView(withText(R.string.delete_button)).inRoot(isDialog()).perform(click())

        // Toast: read through UiAutomator (Espresso can't see toast windows on modern APIs).
        val shown = device.wait(Until.hasObject(By.text("Group deleted")), 5000)
        assertNotNull("'Group deleted' message not shown", shown.takeIf { it })
        pause()
        onView(withId(R.id.emptyView)).check(matches(isDisplayed()))
        pause()
    }

    /** Opens the Material time picker (keyboard mode) and enters now + ~1 minute. */
    private fun setTimeOneMinuteAhead() {
        val target = Calendar.getInstance().apply { add(Calendar.SECOND, 75) }
        val h24 = target.get(Calendar.HOUR_OF_DAY)
        val minute = target.get(Calendar.MINUTE)
        val h12 = if (h24 % 12 == 0) 12 else h24 % 12

        onView(withId(R.id.buttonSelectTime)).perform(scrollTo(), click())
        pause()

        fun field(container: Int) =
                onView(allOf(instanceOf(EditText::class.java), isDescendantOfA(withId(container)))).inRoot(isDialog())

        // Picker may open on the clock face; switch to text entry if the fields aren't there.
        try {
            field(MR.id.material_hour_text_input).check(matches(isDisplayed()))
        } catch (e: Throwable) {
            onView(withId(MR.id.material_timepicker_mode_button)).inRoot(isDialog()).perform(click())
            pause()
        }
        field(MR.id.material_hour_text_input).perform(replaceText(h12.toString()))
        field(MR.id.material_minute_text_input).perform(replaceText("%02d".format(minute)), closeSoftKeyboard())
        onView(withId(if (h24 < 12) MR.id.material_clock_period_am_button else MR.id.material_clock_period_pm_button))
                .inRoot(isDialog()).perform(click())
        pause()
        onView(withId(MR.id.material_timepicker_ok_button)).inRoot(isDialog()).perform(click())
    }
}
