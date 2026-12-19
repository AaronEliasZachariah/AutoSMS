package com.elias.autosms.utils

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.widget.Toast
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.elias.autosms.R
import com.elias.autosms.databinding.DialogReviewPromptBinding

/**
 * "A quick favour" review card, shown after the 3rd successful automated send
 * (rules in [ReviewCardPolicy]). No opinion question or star pre-rating before the
 * review flow (Play policy), no gating, no incentive. "Rate AutoSMS" opens the
 * Play Store listing rather than the In-App Review API (Play: no button-triggered API).
 */
object ReviewPrompter {
    const val FEEDBACK_EMAIL = "contact@aeliasz.com"
    const val FEEDBACK_SUBJECT = "AutoSMS feedback"

    fun maybeShow(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!AppPrefs.isReviewPending(activity)) return
        // Mark shown up front so a rotation / double resume can't show it twice.
        AppPrefs.onReviewCardShown(activity)
        showPrompt(activity, isAutomatic = true)
    }

    /** Manually opens the centred Material 3 rating/feedback dialog from the overflow menu. */
    fun showManual(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        showPrompt(activity, isAutomatic = false)
    }

    private fun showPrompt(activity: Activity, isAutomatic: Boolean) {
        val binding = DialogReviewPromptBinding.inflate(LayoutInflater.from(activity))
        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(binding.root)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.CENTER)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }

        var choiceMade = false

        binding.buttonReviewRate.setOnClickListener {
            choiceMade = true
            AppPrefs.onReviewCardAccepted(activity)
            dialog.dismiss()
            // Play guidance: a button must not trigger the In-App Review API
            // (quota can make it silently do nothing); send users to the store.
            openStoreListing(activity)
        }

        binding.buttonReviewFeedback.setOnClickListener {
            choiceMade = true
            AppPrefs.onReviewCardAccepted(activity)
            dialog.dismiss()
            sendFeedback(activity)
        }

        binding.buttonReviewNotNow.setOnClickListener {
            choiceMade = true
            if (isAutomatic) AppPrefs.onReviewCardNotNow(activity)
            dialog.dismiss()
        }

        // Plain Dialogs aren't restored or closed with the activity: close it on
        // destroy so the window isn't leaked across a rotation.
        val lifecycleOwner = activity as? LifecycleOwner
        val lifecycleObserver = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                owner.lifecycle.removeObserver(this)
                if (dialog.isShowing) dialog.dismiss()
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)

        // Back, tap outside, or the activity going away (rotation) on an automatic prompt
        // all count as "Not now", so the one retry is kept.
        dialog.setOnDismissListener {
            lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
            if (!choiceMade && isAutomatic) AppPrefs.onReviewCardNotNow(activity)
        }

        dialog.show()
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

    fun feedbackBody(versionName: String?, model: String?, release: String?): String =
            "\n\n---\nApp: AutoSMS v${versionName ?: "?"}\nDevice: ${model ?: "?"}\nAndroid: ${release ?: "?"}"

    /** Opens the user's email app with a pre-filled feedback email and device footer. */
    fun sendFeedback(context: Context) {
        val versionName =
                try {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                } catch (_: Exception) {
                    null
                }
        val body = feedbackBody(versionName, Build.MODEL, Build.VERSION.RELEASE)
        val uri =
                ("mailto:$FEEDBACK_EMAIL?subject=" +
                        Uri.encode(FEEDBACK_SUBJECT) +
                        "&body=" +
                        Uri.encode(body))
                        .toUri()
        val intent =
                Intent(Intent.ACTION_SENDTO, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, FEEDBACK_SUBJECT)
                        .putExtra(Intent.EXTRA_TEXT, body)
                        .apply {
                            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, context.getString(R.string.no_email_app, FEEDBACK_EMAIL), Toast.LENGTH_LONG).show()
        }
    }
}
