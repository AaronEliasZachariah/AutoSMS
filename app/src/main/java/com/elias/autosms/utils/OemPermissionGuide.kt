package com.elias.autosms.utils

enum class OemFamily {
    SAMSUNG,
    XIAOMI,
    OPPO,
    ONEPLUS,
    VIVO,
    HUAWEI_HONOR,
    PIXEL,
    MOTOROLA,
    GENERIC
}

enum class SmsStepKey {
    OPEN_SETTINGS,
    RESTRICTED_OVERFLOW_TOP_RIGHT,
    RESTRICTED_XIAOMI_BOTTOM,
    RESTRICTED_HUAWEI_MORE,
    RESTRICTED_GENERIC,
    ALLOW_SMS_PERMISSIONS,
    ALLOW_SMS_XIAOMI_APP_PERMISSIONS,
    RETURN_TO_APP
}

enum class SmsTipKey {
    RESTRICTED_TRY_SMS_FIRST,
    XIAOMI_OTHER_PERMISSIONS
}

enum class BatteryHintKey {
    SAMSUNG,
    XIAOMI,
    OPPO_ONEPLUS,
    MOTOROLA,
    VIVO,
    HUAWEI_HONOR,
    GENERIC
}

data class SmsGuidePlan(
        val oem: OemFamily,
        val includesRestrictedSettings: Boolean,
        val steps: List<SmsStepKey>,
        val tips: List<SmsTipKey>,
        val batteryHint: BatteryHintKey
)

/**
 * Pure Kotlin OEM detection and permission-step selection logic.
 */
object OemPermissionGuide {

    fun detectOem(manufacturer: String?, brand: String? = null): OemFamily {
        val m = manufacturer.orEmpty().trim().lowercase()
        val b = brand.orEmpty().trim().lowercase()
        fun matches(vararg tokens: String) = tokens.any { token -> m.contains(token) || b.contains(token) }

        return when {
            matches("samsung") -> OemFamily.SAMSUNG
            matches("xiaomi", "redmi", "poco") -> OemFamily.XIAOMI
            matches("oneplus") -> OemFamily.ONEPLUS
            matches("oppo", "realme") -> OemFamily.OPPO
            matches("vivo", "iqoo") -> OemFamily.VIVO
            matches("huawei", "honor") -> OemFamily.HUAWEI_HONOR
            matches("google") -> OemFamily.PIXEL
            matches("motorola", "moto") -> OemFamily.MOTOROLA
            else -> OemFamily.GENERIC
        }
    }

    fun batteryHintFor(oem: OemFamily): BatteryHintKey =
            when (oem) {
                OemFamily.SAMSUNG -> BatteryHintKey.SAMSUNG
                OemFamily.XIAOMI -> BatteryHintKey.XIAOMI
                OemFamily.OPPO, OemFamily.ONEPLUS -> BatteryHintKey.OPPO_ONEPLUS
                OemFamily.VIVO -> BatteryHintKey.VIVO
                OemFamily.HUAWEI_HONOR -> BatteryHintKey.HUAWEI_HONOR
                OemFamily.MOTOROLA -> BatteryHintKey.MOTOROLA
                OemFamily.PIXEL, OemFamily.GENERIC -> BatteryHintKey.GENERIC
            }

    fun buildSmsGuide(
            manufacturer: String?,
            brand: String? = null,
            sdkInt: Int,
            restrictedSettingsLikely: Boolean
    ): SmsGuidePlan {
        val oem = detectOem(manufacturer, brand)
        val includeRestricted = restrictedSettingsLikely && sdkInt >= PermissionHealth.API_RESTRICTED_SETTINGS

        val steps = buildList {
            add(SmsStepKey.OPEN_SETTINGS)
            if (includeRestricted) {
                add(
                        when (oem) {
                            OemFamily.XIAOMI -> SmsStepKey.RESTRICTED_XIAOMI_BOTTOM
                            OemFamily.HUAWEI_HONOR -> SmsStepKey.RESTRICTED_HUAWEI_MORE
                            OemFamily.GENERIC -> SmsStepKey.RESTRICTED_GENERIC
                            OemFamily.SAMSUNG,
                            OemFamily.OPPO,
                            OemFamily.ONEPLUS,
                            OemFamily.VIVO,
                            OemFamily.PIXEL,
                            OemFamily.MOTOROLA -> SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT
                        }
                )
            }
            add(
                    if (oem == OemFamily.XIAOMI) {
                        SmsStepKey.ALLOW_SMS_XIAOMI_APP_PERMISSIONS
                    } else {
                        SmsStepKey.ALLOW_SMS_PERMISSIONS
                    }
            )
            add(SmsStepKey.RETURN_TO_APP)
        }

        val tips = buildList {
            if (includeRestricted) add(SmsTipKey.RESTRICTED_TRY_SMS_FIRST)
            if (oem == OemFamily.XIAOMI) add(SmsTipKey.XIAOMI_OTHER_PERMISSIONS)
        }

        return SmsGuidePlan(
                oem = oem,
                includesRestrictedSettings = includeRestricted,
                steps = steps,
                tips = tips,
                batteryHint = batteryHintFor(oem)
        )
    }
}
