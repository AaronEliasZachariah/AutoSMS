package com.elias.autosms.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReviewCardPolicyTest {

    private class FakeStore : ReviewStore {
        override var successfulSends = 0
        override var pending = false
        override var done = false
        override var timesShown = 0
        override var nextPromptAt = ReviewCardPolicy.FIRST_PROMPT_AT
    }

    private lateinit var store: FakeStore
    private lateinit var policy: ReviewCardPolicy

    @Before
    fun setUp() {
        store = FakeStore()
        policy = ReviewCardPolicy(store)
    }

    private fun sends(n: Int) = repeat(n) { policy.onSuccessfulSend() }

    @Test
    fun notShownBeforeThirdSend() {
        sends(2)
        assertFalse(policy.shouldShow())
    }

    @Test
    fun shownAfterThirdSend() {
        sends(3)
        assertTrue(policy.shouldShow())
    }

    @Test
    fun shownMarksDoneSoItDoesNotRepeat() {
        sends(3)
        policy.onShown()
        assertFalse(policy.shouldShow())
        sends(50)
        assertFalse(policy.shouldShow())
    }

    @Test
    fun leaveReviewNeverShowsAgain() {
        sends(3)
        policy.onShown()
        policy.onLeaveReview()
        sends(50)
        assertFalse(policy.shouldShow())
    }

    @Test
    fun notNowReShowsExactlyOnceAfterTenMoreSends() {
        sends(3)
        policy.onShown()
        policy.onNotNow()
        sends(9)
        assertFalse(policy.shouldShow())
        sends(1)
        assertTrue(policy.shouldShow())
        policy.onShown()
        assertEquals(2, store.timesShown)
        policy.onNotNow() // second "Not now" does not re-arm
        sends(100)
        assertFalse(policy.shouldShow())
    }

    @Test
    fun snoozeCountsFromSendsAtDismissalNotFromThree() {
        sends(5) // user only opened the app after 5 sends
        policy.onShown()
        policy.onNotNow()
        assertEquals(15, store.nextPromptAt)
        sends(9)
        assertFalse(policy.shouldShow())
        sends(1)
        assertTrue(policy.shouldShow())
    }

    @Test
    fun doubleNotNowCallbackDoesNotPushSnoozeOut() {
        sends(3)
        policy.onShown()
        policy.onNotNow()
        policy.onNotNow() // button + cancel both firing
        assertEquals(13, store.nextPromptAt)
    }

    @Test
    fun notNowWithoutShowingIsNoOp() {
        sends(3)
        policy.onNotNow()
        assertTrue(policy.shouldShow())
    }

    @Test
    fun legacyDoneUsersNeverSeeCard() {
        store.done = true // got the bare Play flow in an earlier build
        sends(20)
        assertFalse(policy.shouldShow())
        assertEquals(0, store.successfulSends)
    }

    @Test
    fun feedbackEmailMetadataFormat() {
        assertEquals("AutoSMS feedback", ReviewPrompter.FEEDBACK_SUBJECT)
        val body = ReviewPrompter.feedbackBody("1.9.2", "SM-S928B", "15")
        assertTrue(body.contains("AutoSMS v1.9.2"))
        assertTrue(body.contains("SM-S928B"))
        assertTrue(body.contains("Android: 15"))
    }
}
