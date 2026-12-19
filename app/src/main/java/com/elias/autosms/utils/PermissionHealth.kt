package com.elias.autosms.utils

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.PackageManagerCompat

import com.elias.autosms.worker.SmsManagerProvider

enum class AppPermission {
    SEND_SMS,
    POST_NOTIFICATIONS,
    EXACT_ALARMS,
    HIBERNATION_DISABLED,
    BATTERY_UNRESTRICTED,
    DEFAULT_SMS_SIM
}

enum class HibernationStatus {
    DISABLED,
    ENABLED,
    NOT_AVAILABLE_OR_UNKNOWN
}

enum class CriticalBannerState {
    NONE,
    SMS_OFF,
    EXACT_ALARMS_OFF
}

data class PermissionSnapshot(
        val sdkInt: Int,
        val smsGranted: Boolean,
        val smsWasDeniedBefore: Boolean,
        val shouldShowSmsRationale: Boolean,
        val notificationsGranted: Boolean,
        val exactAlarmsGranted: Boolean,
        val batteryUnrestricted: Boolean,
        val installerPackage: String?,
        val hibernationStatus: HibernationStatus = HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN,
        val defaultSmsSimNeedsAction: Boolean = false
)

data class PermissionHealthReport(
        val smsGranted: Boolean,
        val notificationsGranted: Boolean,
        val exactAlarmsGranted: Boolean,
        val batteryUnrestricted: Boolean,
        val hibernationStatus: HibernationStatus,
        val missingRequired: List<AppPermission>,
        val missingOptional: List<AppPermission>,
        val isSmsPermanentlyDenied: Boolean,
        val isRestrictedSettingsLikely: Boolean,
        val defaultSmsSimNeedsAction: Boolean = false
) {
    val missingAll: List<AppPermission>
        get() = missingRequired + missingOptional

    val isAllHealthy: Boolean
        get() = missingAll.isEmpty()

    val hibernationNeedsAction: Boolean
        get() = hibernationStatus == HibernationStatus.ENABLED

    val criticalBanner: CriticalBannerState
        get() = when {
            !smsGranted -> CriticalBannerState.SMS_OFF
            !exactAlarmsGranted -> CriticalBannerState.EXACT_ALARMS_OFF
            else -> CriticalBannerState.NONE
        }

    val hasCriticalIssue: Boolean
        get() = criticalBanner != CriticalBannerState.NONE

    val shouldShowSettingsSteps: Boolean
        get() = !smsGranted && isSmsPermanentlyDenied
}

/**
 * Single source of truth for AutoSMS permission and reliability health.
 * Evaluation logic is pure Kotlin so it can be unit-tested on the JVM without Robolectric.
 */
object PermissionHealth {
    fun needsSettings(before: Boolean, after: Boolean, count: Int) =
            !after && (before || count >= 2)

    const val PLAY_STORE_PACKAGE = "com.android.vending"
    const val API_EXACT_ALARM = 31
    const val API_RESTRICTED_SETTINGS = 33
    const val API_POST_NOTIFICATIONS = 33

    // Mirrors androidx.core.content.UnusedAppRestrictionsConstants values.
    const val UNUSED_APP_DISABLED = 2
    const val UNUSED_APP_API_30_BACKPORT = 3
    const val UNUSED_APP_API_30 = 4
    const val UNUSED_APP_API_31 = 5

    fun mapUnusedAppRestrictionsStatus(statusCode: Int): HibernationStatus =
            when (statusCode) {
                UNUSED_APP_API_30_BACKPORT,
                UNUSED_APP_API_30,
                UNUSED_APP_API_31 -> HibernationStatus.ENABLED
                UNUSED_APP_DISABLED -> HibernationStatus.DISABLED
                else -> HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN
            }

    fun isInstallerNonPlayStore(installerPackage: String?): Boolean =
            !installerPackage.isNullOrBlank() && installerPackage !in setOf(
                    PLAY_STORE_PACKAGE, "com.android.shell", "com.sec.android.app.samsungapps",
                    "com.xiaomi.market", "com.xiaomi.mipicks", "com.heytap.market",
                    "com.oppo.market", "com.bbk.appstore", "com.huawei.appmarket", "com.hihonor.appmarket"
            )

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
            if (snapshot.hibernationStatus == HibernationStatus.ENABLED) {
                add(AppPermission.HIBERNATION_DISABLED)
            }
            if (!snapshot.batteryUnrestricted) add(AppPermission.BATTERY_UNRESTRICTED)
            if (snapshot.defaultSmsSimNeedsAction) add(AppPermission.DEFAULT_SMS_SIM)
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
                hibernationStatus = snapshot.hibernationStatus,
                missingRequired = missingRequired,
                missingOptional = missingOptional,
                isSmsPermanentlyDenied = isPermanentlyDenied,
                isRestrictedSettingsLikely = isRestrictedLikely,
                defaultSmsSimNeedsAction = snapshot.defaultSmsSimNeedsAction
        )
    }

    fun inspect(
            activity: Activity,
            hibernationStatus: HibernationStatus = HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN
    ): PermissionHealthReport {
        val shouldShowRationale =
                ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.SEND_SMS)
        return inspect(
                activity,
                shouldShowSmsRationale = shouldShowRationale,
                hibernationStatus = hibernationStatus
        )
    }

    fun inspect(
            context: Context,
            shouldShowSmsRationale: Boolean = false,
            hibernationStatus: HibernationStatus = HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN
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
        val batteryUnrestricted = isIgnoringBatteryOptimizations(context)

        return evaluate(
                PermissionSnapshot(
                        sdkInt = Build.VERSION.SDK_INT,
                        smsGranted = smsGranted,
                        smsWasDeniedBefore = smsWasDeniedBefore,
                        shouldShowSmsRationale = shouldShowSmsRationale,
                        notificationsGranted = notificationsGranted,
                        exactAlarmsGranted = exactAlarmsGranted,
                        batteryUnrestricted = batteryUnrestricted,
                        installerPackage = getInstallerPackage(context),
                        hibernationStatus = hibernationStatus,
                        defaultSmsSimNeedsAction = SmsManagerProvider.getDualSimSmsStatus(context).needsUserAction
                )
        )
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
            try {
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
            } catch (_: Exception) {
                false
            }

    /** Asynchronously checks Android 12+ app hibernation / unused-app restrictions status. */
    fun checkHibernationStatus(context: Context, onResult: (HibernationStatus) -> Unit) {
        val appContext = context.applicationContext
        try {
            val future = PackageManagerCompat.getUnusedAppRestrictionsStatus(appContext)
            future.addListener(
                    {
                        val mapped =
                                try {
                                    mapUnusedAppRestrictionsStatus(future.get())
                                } catch (_: Exception) {
                                    HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN
                                }
                        onResult(mapped)
                    },
                    ContextCompat.getMainExecutor(appContext)
            )
        } catch (_: Exception) {
            onResult(HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN)
        }
    }

    fun getInstallerPackage(context: Context): String? =
            try {
                val pm = context.packageManager
                val pkg = context.packageName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val info = pm.getInstallSourceInfo(pkg)
                    if (Build.VERSION.SDK_INT >= 33 && info.packageSource ==
                            android.content.pm.PackageInstaller.PACKAGE_SOURCE_STORE) null
                    else info.installingPackageName ?: info.initiatingPackageName
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstallerPackageName(pkg)
                }
            } catch (_: Exception) {
                null
            }
}
