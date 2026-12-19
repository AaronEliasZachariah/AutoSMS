package com.elias.autosms.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemPermissionGuideTest {

    @Test
    fun detectOemCoversAllSupportedManufacturersAndBrands() {
        assertEquals(OemFamily.SAMSUNG, OemPermissionGuide.detectOem("samsung"))
        assertEquals(OemFamily.SAMSUNG, OemPermissionGuide.detectOem("SAMSUNG", "samsung"))
        assertEquals(OemFamily.XIAOMI, OemPermissionGuide.detectOem("Xiaomi"))
        assertEquals(OemFamily.XIAOMI, OemPermissionGuide.detectOem("unknown", "Redmi"))
        assertEquals(OemFamily.XIAOMI, OemPermissionGuide.detectOem("unknown", "POCO"))
        assertEquals(OemFamily.ONEPLUS, OemPermissionGuide.detectOem("OnePlus"))
        assertEquals(OemFamily.OPPO, OemPermissionGuide.detectOem("OPPO"))
        assertEquals(OemFamily.OPPO, OemPermissionGuide.detectOem("unknown", "realme"))
        assertEquals(OemFamily.VIVO, OemPermissionGuide.detectOem("vivo"))
        assertEquals(OemFamily.VIVO, OemPermissionGuide.detectOem("unknown", "iQOO"))
        assertEquals(OemFamily.HUAWEI_HONOR, OemPermissionGuide.detectOem("HUAWEI"))
        assertEquals(OemFamily.HUAWEI_HONOR, OemPermissionGuide.detectOem("HONOR"))
        assertEquals(OemFamily.PIXEL, OemPermissionGuide.detectOem("Google"))
        assertEquals(OemFamily.MOTOROLA, OemPermissionGuide.detectOem("motorola"))
        assertEquals(OemFamily.MOTOROLA, OemPermissionGuide.detectOem("unknown", "moto"))
        assertEquals(OemFamily.GENERIC, OemPermissionGuide.detectOem("Nothing"))
        assertEquals(OemFamily.GENERIC, OemPermissionGuide.detectOem("", ""))
        assertEquals(OemFamily.GENERIC, OemPermissionGuide.detectOem(null, null))
    }

    @Test
    fun restrictedStepsOrderedBeforeSmsAllowForEveryOemOnApi33Plus() {
        val samples = mapOf(
                OemFamily.SAMSUNG to ("samsung" to SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT),
                OemFamily.XIAOMI to ("Xiaomi" to SmsStepKey.RESTRICTED_XIAOMI_BOTTOM),
                OemFamily.OPPO to ("OPPO" to SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT),
                OemFamily.ONEPLUS to ("OnePlus" to SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT),
                OemFamily.VIVO to ("vivo" to SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT),
                OemFamily.HUAWEI_HONOR to ("HUAWEI" to SmsStepKey.RESTRICTED_HUAWEI_MORE),
                OemFamily.PIXEL to ("Google" to SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT),
                OemFamily.MOTOROLA to ("motorola" to SmsStepKey.RESTRICTED_OVERFLOW_TOP_RIGHT),
                OemFamily.GENERIC to ("Acme" to SmsStepKey.RESTRICTED_GENERIC)
        )

        samples.forEach { (expectedOem, pair) ->
            val (manufacturer, expectedRestrictedStep) = pair
            val plan = OemPermissionGuide.buildSmsGuide(
                    manufacturer = manufacturer,
                    sdkInt = 35,
                    restrictedSettingsLikely = true
            )
            assertEquals(expectedOem, plan.oem)
            assertTrue("Expected restricted steps for $expectedOem", plan.includesRestrictedSettings)
            assertEquals(SmsStepKey.OPEN_SETTINGS, plan.steps.first())
            assertEquals(SmsStepKey.RETURN_TO_APP, plan.steps.last())

            val restrictedIdx = plan.steps.indexOf(expectedRestrictedStep)
            val expectedAllowStep =
                    if (expectedOem == OemFamily.XIAOMI) SmsStepKey.ALLOW_SMS_XIAOMI_APP_PERMISSIONS
                    else SmsStepKey.ALLOW_SMS_PERMISSIONS
            val allowIdx = plan.steps.indexOf(expectedAllowStep)

            assertTrue("Missing restricted step for $expectedOem", restrictedIdx >= 0)
            assertTrue("Missing allow step for $expectedOem", allowIdx >= 0)
            assertTrue("Restricted step must come before allow step for $expectedOem", restrictedIdx < allowIdx)
            assertEquals(SmsStepKey.TRY_SMS_FIRST, plan.steps[1])
            assertEquals(2, restrictedIdx)

            if (expectedOem == OemFamily.XIAOMI) {
                assertTrue(SmsTipKey.XIAOMI_OTHER_PERMISSIONS in plan.tips)
            } else {
                assertFalse(SmsTipKey.XIAOMI_OTHER_PERMISSIONS in plan.tips)
            }
        }
    }

    @Test
    fun noRestrictedStepsBelowApi33() {
        val plan = OemPermissionGuide.buildSmsGuide(
                manufacturer = "samsung",
                sdkInt = 32,
                restrictedSettingsLikely = true
        )
        assertFalse(plan.includesRestrictedSettings)
        assertEquals(
                listOf(
                        SmsStepKey.OPEN_SETTINGS,
                        SmsStepKey.ALLOW_SMS_PERMISSIONS,
                        SmsStepKey.RETURN_TO_APP
                ),
                plan.steps
        )
        assertTrue(plan.tips.isEmpty())
    }

    @Test
    fun noRestrictedStepsForPlayStoreInstall() {
        val plan = OemPermissionGuide.buildSmsGuide(
                manufacturer = "samsung",
                sdkInt = 35,
                restrictedSettingsLikely = false
        )
        assertFalse(plan.includesRestrictedSettings)
        assertEquals(
                listOf(
                        SmsStepKey.OPEN_SETTINGS,
                        SmsStepKey.ALLOW_SMS_PERMISSIONS,
                        SmsStepKey.RETURN_TO_APP
                ),
                plan.steps
        )
        assertTrue(plan.tips.isEmpty())
    }

    @Test
    fun batteryHintsMappedForEveryOem() {
        assertEquals(BatteryHintKey.SAMSUNG, OemPermissionGuide.batteryHintFor(OemFamily.SAMSUNG))
        assertEquals(BatteryHintKey.XIAOMI, OemPermissionGuide.batteryHintFor(OemFamily.XIAOMI))
        assertEquals(BatteryHintKey.OPPO_ONEPLUS, OemPermissionGuide.batteryHintFor(OemFamily.OPPO))
        assertEquals(BatteryHintKey.OPPO_ONEPLUS, OemPermissionGuide.batteryHintFor(OemFamily.ONEPLUS))
        assertEquals(BatteryHintKey.VIVO, OemPermissionGuide.batteryHintFor(OemFamily.VIVO))
        assertEquals(BatteryHintKey.HUAWEI_HONOR, OemPermissionGuide.batteryHintFor(OemFamily.HUAWEI_HONOR))
        assertEquals(BatteryHintKey.GENERIC, OemPermissionGuide.batteryHintFor(OemFamily.PIXEL))
        assertEquals(BatteryHintKey.MOTOROLA, OemPermissionGuide.batteryHintFor(OemFamily.MOTOROLA))
        assertEquals(BatteryHintKey.GENERIC, OemPermissionGuide.batteryHintFor(OemFamily.GENERIC))
    }
}
