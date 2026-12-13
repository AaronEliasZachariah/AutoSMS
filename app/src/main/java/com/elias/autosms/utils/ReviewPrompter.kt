package com.elias.autosms.utils

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.net.toUri
import com.elias.autosms.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.play.core.review.ReviewManagerFactory

/**
 * "A quick favour" review card, shown after the 3rd successful automated send
 * (rules in [ReviewCardPolicy]). No opinion question or star pre-rating before the
 * review flow (Play policy), no gating, no incentive.
 */
object ReviewPrompter {
    private const val TAG = "ReviewPrompter"
    private const val FEEDBACK_EMAIL = "contact@aeliasz.com"

    fun maybeShow(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!AppPrefs.isReviewPending(activity)) return
        // Mark shown up front so a rotation / double resume can't show it twice.
        AppPrefs.onReviewCardShown(activity)

        MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.review_card_title)
                .setMessage(R.string.review_card_body)
                .setPositiveButton(R.string.review_card_leave) { _, _ ->
                    AppPrefs.onReviewCardAccepted(activity)
                    launchInAppReview(activity)
                }
                .setNegativeButton(R.string.review_card_not_now) { _, _ ->
                    AppPrefs.onReviewCardNotNow(activity)
                }
                // Back / tap outside counts as "Not now".
                .setOnCancelListener { AppPrefs.onReviewCardNotNow(activity) }
                .show()
    }

    /** Play In-App Review; falls back to the store listing if the flow can't be requested. */
    private fun launchInAppReview(activity: Activity) {
        val manager = ReviewManagerFactory.create(activity)
        manager.requestReviewFlow().addOnCompleteListener { request ->
            if (activity.isFinishing || activity.isDestroyed) return@addOnCompleteListener
            if (request.isSuccessful) {
                manager.launchReviewFlow(activity, request.result)
            } else {
                Log.w(TAG, "requestReviewFlow failed, opening store listing", request.exception)
                openStoreListing(activity)
            }
        }
    }

    /** Opens AutoSMS on the Play Store app, or on the web if no store app is installed. */
    fun openStoreListing(context: Context) {
        val pkg = context.packageName
        try {
            context.startActivity(
                    Intent(Intent.ACTION_VIEW, "market://details?id=$pkg".toUri())
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(
                        Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$pkg".toUri())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.no_app_to_open_link, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun feedbackSubject(versionName: String?, model: String?, release: String?): String =
            "AutoSMS feedback (v${versionName ?: "?"}, ${model ?: "?"}, Android ${release ?: "?"})"

    /** Opens the user's email app with a pre-filled feedback email. */
    fun sendFeedback(context: Context) {
        val versionName =
                try {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                } catch (e: Exception) {
                    null
                }
        val subject = feedbackSubject(versionName, Build.MODEL, Build.VERSION.RELEASE)
        val uri = ("mailto:$FEEDBACK_EMAIL?subject=" + Uri.encode(subject)).toUri()
        val intent =
                Intent(Intent.ACTION_SENDTO, uri)
                        .putExtra(Intent.EXTRA_EMAIL, arrayOf(FEEDBACK_EMAIL))
                        .putExtra(Intent.EXTRA_SUBJECT, subject)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, context.getString(R.string.no_email_app, FEEDBACK_EMAIL), Toast.LENGTH_LONG).show()
        }
    }
}
