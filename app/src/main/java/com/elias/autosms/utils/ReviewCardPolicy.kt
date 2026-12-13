package com.elias.autosms.utils

/** Persistent state behind the review card. Backed by SharedPreferences in the app, a map in tests. */
interface ReviewStore {
    var successfulSends: Int
    var pending: Boolean
    var done: Boolean
    var timesShown: Int
    /** Successful-send count at which the card becomes pending. */
    var nextPromptAt: Int
}

/**
 * When to show the "A quick favour" review card. Pure Kotlin so it can be unit tested.
 *
 * - First showing after [FIRST_PROMPT_AT] successful automated sends, for every user.
 * - Marked done as soon as it is shown, so it never repeats on rotation / resume.
 * - "Not now" on the first showing re-arms it exactly once, [SNOOZE_SENDS] sends later.
 * - After the second showing (or "Leave a review") it never appears again.
 */
class ReviewCardPolicy(private val store: ReviewStore) {

    companion object {
        const val FIRST_PROMPT_AT = 3
        const val SNOOZE_SENDS = 10
        const val MAX_SHOWINGS = 2
    }

    fun onSuccessfulSend() {
        if (store.done) return
        val count = store.successfulSends + 1
        store.successfulSends = count
        if (count >= store.nextPromptAt) store.pending = true
    }

    fun shouldShow(): Boolean = store.pending && !store.done && store.timesShown < MAX_SHOWINGS

    /** Call right before the card is displayed. */
    fun onShown() {
        store.timesShown = store.timesShown + 1
        store.pending = false
        store.done = true
    }

    /** "Not now" (or back / tap outside): allow one more showing after the first, never after the second. */
    fun onNotNow() {
        if (!store.done || store.timesShown != 1) return
        store.nextPromptAt = store.successfulSends + SNOOZE_SENDS
        store.pending = false
        store.done = false
    }

    fun onLeaveReview() {
        store.pending = false
        store.done = true
    }
}
