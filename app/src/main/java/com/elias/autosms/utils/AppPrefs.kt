package com.elias.autosms.utils

import android.content.Context
import androidx.core.content.edit

/** Small app-wide flags (permission flow, review prompt). Not sensitive. */
object AppPrefs {
    private const val FILE = "autosms_prefs"

    private const val KEY_DISCLOSURE_SEEN = "sms_disclosure_seen"
    private const val KEY_SMS_PERMISSION_ASKED = "sms_permission_asked"
    private const val KEY_BATTERY_TIP_SHOWN = "battery_tip_shown"
    private const val KEY_SUCCESSFUL_SENDS = "successful_auto_sends"
    private const val KEY_REVIEW_PENDING = "review_pending"
    private const val KEY_REVIEW_DONE = "review_done"

    const val REVIEW_AFTER_SENDS = 3

    private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isDisclosureSeen(context: Context) = prefs(context).getBoolean(KEY_DISCLOSURE_SEEN, false)
    fun setDisclosureSeen(context: Context) = prefs(context).edit { putBoolean(KEY_DISCLOSURE_SEEN, true) }

    /** True once the system SEND_SMS dialog has been shown at least once. */
    fun wasSmsPermissionAsked(context: Context) = prefs(context).getBoolean(KEY_SMS_PERMISSION_ASKED, false)
    fun setSmsPermissionAsked(context: Context) = prefs(context).edit { putBoolean(KEY_SMS_PERMISSION_ASKED, true) }

    fun isBatteryTipShown(context: Context) = prefs(context).getBoolean(KEY_BATTERY_TIP_SHOWN, false)
    fun setBatteryTipShown(context: Context) = prefs(context).edit { putBoolean(KEY_BATTERY_TIP_SHOWN, true) }

    /**
     * Called by SmsWorker after each SMS that was actually sent automatically.
     * On the 3rd one we flag a one-time review prompt; MainActivity shows it the
     * next time the user is in the app (the Review API needs an Activity).
     */
    @Synchronized
    fun recordSuccessfulSend(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_REVIEW_DONE, false)) return
        val count = p.getInt(KEY_SUCCESSFUL_SENDS, 0) + 1
        p.edit {
            putInt(KEY_SUCCESSFUL_SENDS, count)
            if (count >= REVIEW_AFTER_SENDS) putBoolean(KEY_REVIEW_PENDING, true)
        }
    }

    fun isReviewPending(context: Context): Boolean {
        val p = prefs(context)
        return p.getBoolean(KEY_REVIEW_PENDING, false) && !p.getBoolean(KEY_REVIEW_DONE, false)
    }

    fun setReviewDone(context: Context) = prefs(context).edit {
        putBoolean(KEY_REVIEW_DONE, true)
        putBoolean(KEY_REVIEW_PENDING, false)
    }
}
