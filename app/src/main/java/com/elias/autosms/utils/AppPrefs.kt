package com.elias.autosms.utils

import android.content.Context
import androidx.core.content.edit

/** Small app-wide flags (permission flow, review card). Not sensitive. */
object AppPrefs {
    private const val FILE = "autosms_prefs"

    private const val KEY_DISCLOSURE_SEEN = "sms_disclosure_seen"
    private const val KEY_SMS_PERMISSION_ASKED = "sms_permission_asked"
    private const val KEY_SMS_PERMISSION_DENIED = "sms_permission_denied"
    private const val KEY_NOTIF_PERMISSION_DENIED = "notif_permission_denied"
    private const val KEY_BATTERY_TIP_SHOWN = "battery_tip_shown"
    private const val KEY_FIRST_SCHEDULE_CREATED = "first_schedule_created"
    private const val KEY_ALLOW_DEFAULT_SIM_FALLBACK = "allow_default_sim_fallback"
    private const val KEY_SUCCESSFUL_SENDS = "successful_auto_sends"
    private const val KEY_REVIEW_PENDING = "review_pending"
    private const val KEY_REVIEW_DONE = "review_done"
    private const val KEY_REVIEW_TIMES_SHOWN = "review_times_shown"
    private const val KEY_REVIEW_NEXT_AT = "review_next_prompt_at"

    private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isDisclosureSeen(context: Context) = prefs(context).getBoolean(KEY_DISCLOSURE_SEEN, false)
    fun setDisclosureSeen(context: Context) = prefs(context).edit { putBoolean(KEY_DISCLOSURE_SEEN, true) }

    /** True once the system SEND_SMS dialog has been shown at least once. */
    fun wasSmsPermissionAsked(context: Context) = prefs(context).getBoolean(KEY_SMS_PERMISSION_ASKED, false)
    fun setSmsPermissionAsked(context: Context) = prefs(context).edit { putBoolean(KEY_SMS_PERMISSION_ASKED, true) }

    fun wasSmsPermissionDenied(context: Context) =
            prefs(context).getBoolean(KEY_SMS_PERMISSION_DENIED, false)

    fun denialCount(context: Context) = prefs(context).getInt("sms_denials", 0)

    fun recordSmsRefusal(context: Context, before: Boolean, after: Boolean) {
        val count = denialCount(context) + 1
        prefs(context).edit {
            putInt("sms_denials", count)
            putBoolean(KEY_SMS_PERMISSION_DENIED, PermissionHealth.needsSettings(before, after, count))
        }
    }

    fun clearSmsPermissionDenied(context: Context) = prefs(context).edit {
        remove("sms_denials")
        remove(KEY_SMS_PERMISSION_DENIED)
    }

    fun sortField(context: Context) = prefs(context).getString("sort_field", null)
    fun sortDirection(context: Context) = prefs(context).getString("sort_direction", null)
    fun saveSort(context: Context, field: String, direction: String) = prefs(context).edit {
        putString("sort_field", field)
        putString("sort_direction", direction)
    }

    /** Tracks whether the user denied POST_NOTIFICATIONS at least once. */
    fun wasNotificationPermissionDenied(context: Context) =
            prefs(context).getBoolean(KEY_NOTIF_PERMISSION_DENIED, false)

    fun setNotificationPermissionDenied(context: Context) =
            prefs(context).edit { putBoolean(KEY_NOTIF_PERMISSION_DENIED, true) }

    fun clearNotificationPermissionDenied(context: Context) =
            prefs(context).edit { putBoolean(KEY_NOTIF_PERMISSION_DENIED, false) }

    fun isBatteryTipShown(context: Context) = prefs(context).getBoolean(KEY_BATTERY_TIP_SHOWN, false)
    fun setBatteryTipShown(context: Context) = prefs(context).edit { putBoolean(KEY_BATTERY_TIP_SHOWN, true) }

    fun hasCreatedFirstSchedule(context: Context) =
            prefs(context).getBoolean(KEY_FIRST_SCHEDULE_CREATED, false)

    fun markFirstScheduleCreated(context: Context) =
            prefs(context).edit { putBoolean(KEY_FIRST_SCHEDULE_CREATED, true) }

    /** Dual-SIM opt-in to fall back to the default voice/data SIM when SMS is "Ask every time". */
    fun isDefaultSimFallbackAllowed(context: Context): Boolean =
            prefs(context).getBoolean(KEY_ALLOW_DEFAULT_SIM_FALLBACK, false)

    fun setDefaultSimFallbackAllowed(context: Context, allowed: Boolean) =
            prefs(context).edit { putBoolean(KEY_ALLOW_DEFAULT_SIM_FALLBACK, allowed) }

    /** Review-card state; the rules live in [ReviewCardPolicy]. */
    private class PrefsReviewStore(private val p: android.content.SharedPreferences) : ReviewStore {
        override var successfulSends: Int
            get() = p.getInt(KEY_SUCCESSFUL_SENDS, 0)
            set(v) = p.edit { putInt(KEY_SUCCESSFUL_SENDS, v) }
        override var pending: Boolean
            get() = p.getBoolean(KEY_REVIEW_PENDING, false)
            set(v) = p.edit { putBoolean(KEY_REVIEW_PENDING, v) }
        // Users who already got the bare Play review flow (KEY_REVIEW_DONE) stay done.
        override var done: Boolean
            get() = p.getBoolean(KEY_REVIEW_DONE, false)
            set(v) = p.edit { putBoolean(KEY_REVIEW_DONE, v) }
        override var timesShown: Int
            get() = p.getInt(KEY_REVIEW_TIMES_SHOWN, 0)
            set(v) = p.edit { putInt(KEY_REVIEW_TIMES_SHOWN, v) }
        override var nextPromptAt: Int
            get() = p.getInt(KEY_REVIEW_NEXT_AT, ReviewCardPolicy.FIRST_PROMPT_AT)
            set(v) = p.edit { putInt(KEY_REVIEW_NEXT_AT, v) }
    }

    private fun reviewPolicy(context: Context) = ReviewCardPolicy(PrefsReviewStore(prefs(context)))

    /**
     * Called by SmsWorker after each SMS that was actually sent automatically.
     * On the 3rd one we flag the review card; MainActivity shows it the next
     * time the user is in the app.
     */
    @Synchronized
    fun recordSuccessfulSend(context: Context) = reviewPolicy(context).onSuccessfulSend()

    @Synchronized
    fun isReviewPending(context: Context): Boolean = reviewPolicy(context).shouldShow()

    @Synchronized
    fun onReviewCardShown(context: Context) = reviewPolicy(context).onShown()

    @Synchronized
    fun onReviewCardNotNow(context: Context) = reviewPolicy(context).onNotNow()

    @Synchronized
    fun onReviewCardAccepted(context: Context) = reviewPolicy(context).onLeaveReview()
}
