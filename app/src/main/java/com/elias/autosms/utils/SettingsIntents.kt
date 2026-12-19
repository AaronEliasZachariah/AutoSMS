package com.elias.autosms.utils

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.IntentCompat
import com.elias.autosms.R

/**
 * Safe system settings deep-links with layered fallbacks so OEM quirks never crash.
 */
object SettingsIntents {

    fun openAppDetails(context: Context): Boolean {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return tryStart(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) ||
                tryStart(context, Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)) ||
                tryStart(context, Intent(Settings.ACTION_SETTINGS))
    }

    fun openNotificationSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent =
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            if (tryStart(context, intent)) return true
        }
        return openAppDetails(context)
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val packageUri = Uri.fromParts("package", context.packageName, null)
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            if (tryStart(context, intent)) return true
        }
        return openAppDetails(context)
    }

    fun requestIgnoreBatteryOptimizations(context: Context): Boolean {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return tryStart(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)) ||
                tryStart(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) ||
                openAppDetails(context)
    }

    fun openBatterySettings(context: Context): Boolean = requestIgnoreBatteryOptimizations(context)

    fun openSimSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (tryStart(context, Intent(Settings.ACTION_MANAGE_ALL_SIM_PROFILES_SETTINGS))) {
                return true
            }
        }
        return tryStart(context, Intent(Settings.ACTION_WIRELESS_SETTINGS)) ||
                tryStart(context, Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) ||
                tryStart(context, Intent(Settings.ACTION_SETTINGS))
    }

    fun buildManageUnusedAppRestrictionsIntent(context: Context): Intent? =
            try {
                IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName)
            } catch (_: Exception) {
                null
            }

    private fun tryStart(context: Context, intent: Intent): Boolean =
            try {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
}

/**
 * Maps pure-Kotlin [OemPermissionGuide] keys to localized Android string resources.
 */
object OemGuideStrings {

    @StringRes
    fun oemHeader(oem: OemFamily): Int =
            when (oem) {
                OemFamily.SAMSUNG -> R.string.perm_guide_oem_samsung
                OemFamily.XIAOMI -> R.string.perm_guide_oem_xiaomi
                OemFamily.OPPO -> R.string.perm_guide_oem_oppo
                OemFamily.ONEPLUS -> R.string.perm_guide_oem_oneplus
                OemFamily.VIVO -> R.string.perm_guide_oem_vivo
                OemFamily.HUAWEI_HONOR -> R.string.perm_guide_oem_huawei_honor
                OemFamily.PIXEL -> R.string.perm_guide_oem_pixel
                OemFamily.MOTOROLA -> R.string.perm_guide_oem_motorola
                OemFamily.GENERIC -> R.string.perm_guide_oem_generic
            }

    @StringRes
    fun stepText(step: SmsStepKey): Int =
            when (step) {
                SmsStepKey.OPEN_SETTINGS -> R.string.perm_guide_step_open_settings
                SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT -> R.string.perm_guide_step_restricted_overflow
                SmsStepKey.RESTRICTED_XIAOMI_BOTTOM -> R.string.perm_guide_step_restricted_xiaomi
                SmsStepKey.RESTRICTED_HUAWEI_MORE -> R.string.perm_guide_step_restricted_huawei
                SmsStepKey.RESTRICTED_GENERIC -> R.string.perm_guide_step_restricted_generic
                SmsStepKey.ALLOW_SMS_PERMISSIONS -> R.string.perm_guide_step_allow_sms
                SmsStepKey.ALLOW_SMS_XIAOMI_APP_PERMISSIONS -> R.string.perm_guide_step_allow_sms_xiaomi
                SmsStepKey.RETURN_TO_APP -> R.string.perm_guide_step_return
            }

    @StringRes
    fun tipText(tip: SmsTipKey): Int =
            when (tip) {
                SmsTipKey.RESTRICTED_TRY_SMS_FIRST -> R.string.perm_guide_tip_restricted_retry
                SmsTipKey.XIAOMI_OTHER_PERMISSIONS -> R.string.perm_guide_tip_xiaomi_other
            }

    @StringRes
    fun batteryHint(hint: BatteryHintKey): Int =
            when (hint) {
                BatteryHintKey.SAMSUNG -> R.string.perm_guide_battery_samsung
                BatteryHintKey.XIAOMI -> R.string.perm_guide_battery_xiaomi
                BatteryHintKey.OPPO_ONEPLUS -> R.string.perm_guide_battery_oppo_oneplus
                BatteryHintKey.VIVO -> R.string.perm_guide_battery_vivo
                BatteryHintKey.HUAWEI_HONOR -> R.string.perm_guide_battery_huawei_honor
                BatteryHintKey.MOTOROLA -> R.string.perm_guide_battery_motorola
                BatteryHintKey.GENERIC -> R.string.perm_guide_battery_generic
            }
}
