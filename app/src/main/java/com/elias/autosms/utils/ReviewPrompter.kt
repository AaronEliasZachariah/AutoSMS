package com.elias.autosms.utils

import android.app.Activity
import android.util.Log
import com.google.android.play.core.review.ReviewManagerFactory

/**
 * Google Play In-App Review, shown once after the 3rd successful automated send.
 * No "do you like the app?" pre-question (Play policy). Play itself decides whether
 * the sheet actually appears, so we mark it done either way and never ask again.
 */
object ReviewPrompter {
    private const val TAG = "ReviewPrompter"

    fun maybeLaunch(activity: Activity) {
        if (!AppPrefs.isReviewPending(activity)) return
        // Mark done up front so a rotation / double resume can't trigger it twice.
        AppPrefs.setReviewDone(activity)

        val manager = ReviewManagerFactory.create(activity)
        manager.requestReviewFlow().addOnCompleteListener { request ->
            if (!request.isSuccessful) {
                Log.w(TAG, "requestReviewFlow failed", request.exception)
                return@addOnCompleteListener
            }
            if (activity.isFinishing || activity.isDestroyed) return@addOnCompleteListener
            manager.launchReviewFlow(activity, request.result)
        }
    }
}
