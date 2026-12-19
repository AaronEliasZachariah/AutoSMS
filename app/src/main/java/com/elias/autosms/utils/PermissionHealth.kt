package com.elias.autosms.utils

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.app.ActivityCompat

enum class AppPermission {
    SEND_SMS,
    POST_NOTIFICATIONS,
    EXACT_ALARMS,
    BATTERY_UNRESTRICTED
}

data class PermissionSnapshot(
        val sdkInt: Int,
        val smsGranted: Boolean,
        val smsWasDeniedBefore: Boolean,
        val shouldShowSmsRationale: Boolean,
        val notificationsGranted: Boolean,
        val exactAlarmsGranted: Boolean,
        val batteryUnrestricted: Boolean,
        val installerPackage: String?
)

data class PermissionHealthReport(
        val smsGranted: Boolean,
        val notificationsGranted: Boolean,
        val exactAlarmsGranted: Boolean,
        val batteryUnrestricted: Boolean,
        val missingRequired: List<AppPermission>,
        val missingOptional: List<AppPermission>,
        val isSmsPermanentlyDenied: Boolean,
        val isRestrictedSettingsLikely: Boolean
) {
    val missingAll: List<AppPermission>
        get() = missingRequired + missingOptional

    val isAllHealthy: Boolean
        get() = missingAll.isEmpty()

    val shouldShowSettingsSteps: Boolean
        get() = !smsGranted && isSmsPermanentlyDenied
}

/**
 * Single source of truth for AutoSMS permission health.
 * Evaluation logic is pure Kotlin so it can be unit-tested on the JVM without Robolectric.
 */
object PermissionHealth {
    const val PLAY_STORE_PACKAGE = "com.android.vending"
    const val API_EXACT_ALARM = 31
    const val API_RESTRICTED_SETTINGS = 33
    const val API_POST_NOTIFICATIONS = 33

    fun isInstallerNonPlayStore(installerPackage: String?): Boolean =
            installerPackage.isNullOrBlank() || installerPackage != PLAY_STORE_PACKAGE

    fun isRestrictedSettingsLikely(
            sdkInt: Int,
            smsGranted: Boolean,
            installerPackage: String?
    ): Boolean = !smsGranted && sdkInt >= API_RESTRICTED_SETTINGS && isInstallerNonPlayStore(installerPackage)

    fun evaluate(snapshot: PermissionSnapshot): PermissionHealthReport {
        val effectiveNotifications =
                snapshot.sdkInt < API_POST_NOTIFICATIONS || snapshot.notificationsGranted
        val effectiveExactAlarms =
                snapshot.sdkInt < API_EXACT_ALARM || snapshot.exactAlarmsGranted

        val missingRequired =
                if (snapshot.smsGranted) emptyList() else listOf(AppPermission.SEND_SMS)

        val missingOptional = buildList {
            if (!effectiveNotifications) add(AppPermission.POST_NOTIFICATIONS)
            if (!effectiveExactAlarms) add(AppPermission.EXACT_ALARMS)
            if (!snapshot.batteryUnrestricted) add(AppPermission.BATTERY_UNRESTRICTED)
        }

        val isPermanentlyDenied =
                !snapshot.smsGranted &&
                        snapshot.smsWasDeniedBefore &&
                        !snapshot.shouldShowSmsRationale

        val isRestrictedLikely =
                isRestrictedSettingsLikely(
                        sdkInt = snapshot.sdkInt,
                        smsGranted = snapshot.smsGranted,
                        installerPackage = snapshot.installerPackage
                )

        return PermissionHealthReport(
                smsGranted = snapshot.smsGranted,
                notificationsGranted = effectiveNotifications,
                exactAlarmsGranted = effectiveExactAlarms,
                batteryUnrestricted = snapshot.batteryUnrestricted,
                missingRequired = missingRequired,
                missingOptional = missingOptional,
                isSmsPermanentlyDenied = isPermanentlyDenied,
                isRestrictedSettingsLikely = isRestrictedLikely
        )
    }

    fun inspect(activity: Activity): PermissionHealthReport {
        val shouldShowRationale =
                ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.SEND_SMS)
        return inspect(activity, shouldShowSmsRationale = shouldShowRationale)
    }

    fun inspect(
            context: Context,
            shouldShowSmsRationale: Boolean = false
    ): PermissionHealthReport {
        val smsGranted = SmsPermission.isGranted(context)
        val smsWasDeniedBefore = AppPrefs.wasSmsPermissionDenied(context)
        val notificationsGranted = SmsFallbackNotifier.canPostNotifications(context)
        val exactAlarmsGranted =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                    alarmManager?.canScheduleExactAlarms() ?: true
                } else {
                    true
                }
        val batteryUnrestricted =
                try {
                    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
                } catch (_: Exception) {
                    false
                }

        return evaluate(
                PermissionSnapshot(
                        sdkInt = Build.VERSION.SDK_INT,
                        smsGranted = smsGranted,
                        smsWasDeniedBefore = smsWasDeniedBefore,
                        shouldShowSmsRationale = shouldShowSmsRationale,
                        notificationsGranted = notificationsGranted,
                        exactAlarmsGranted = exactAlarmsGranted,
                        batteryUnrestricted = batteryUnrestricted,
                        installerPackage = getInstallerPackage(context)
                )
        )
    }

    fun getInstallerPackage(context: Context): String? =
            try {
                val pm = context.packageManager
                val pkg = context.packageName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val info = pm.getInstallSourceInfo(pkg)
                    info.installingPackageName ?: info.initiatingPackageName
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstallerPackageName(pkg)
                }
            } catch (_: Exception) {
                null
            }
}
