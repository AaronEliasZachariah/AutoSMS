package com.elias.autosms

import android.app.Application
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.SmsFallbackNotifier
import com.google.android.material.color.DynamicColors

class AutoSMSApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        // Warm the database so the first UI query isn't on the critical path.
        SmsScheduleDatabase.getDatabase(this)

        // Material You: on Android 12+ this swaps the static brand palette for
        // the user's wallpaper-derived colors. No-op on older devices.
        DynamicColors.applyToActivitiesIfAvailable(this)

        // Channel for the "tap to send" notification used when SMS permission is off.
        SmsFallbackNotifier.createChannel(this)
    }
}
