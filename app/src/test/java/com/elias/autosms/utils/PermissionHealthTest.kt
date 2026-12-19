package com.elias.autosms.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionHealthTest {

    private fun snapshot(
            sdkInt: Int = 35,
            smsGranted: Boolean = true,
            smsWasDeniedBefore: Boolean = false,
            shouldShowSmsRationale: Boolean = false,
            notificationsGranted: Boolean = true,
            exactAlarmsGranted: Boolean = true,
            batteryUnrestricted: Boolean = true,
            installerPackage: String? = PermissionHealth.PLAY_STORE_PACKAGE
    ) = PermissionSnapshot(
            sdkInt = sdkInt,
            smsGranted = smsGranted,
            smsWasDeniedBefore = smsWasDeniedBefore,
            shouldShowSmsRationale = shouldShowSmsRationale,
            notificationsGranted = notificationsGranted,
            exactAlarmsGranted = exactAlarmsGranted,
            batteryUnrestricted = batteryUnrestricted,
            installerPackage = installerPackage
    )

    @Test
    fun allHealthyAcrossApiLevels() {
        listOf(24, 30, 31, 32, 33, 35).forEach { sdk ->
            val report = PermissionHealth.evaluate(snapshot(sdkInt = sdk))
            assertTrue("Expected healthy on API $sdk", report.isAllHealthy)
            assertTrue(report.missingRequired.isEmpty())
            assertTrue(report.missingOptional.isEmpty())
            assertFalse(report.isSmsPermanentlyDenied)
            assertFalse(report.isRestrictedSettingsLikely)
            assertFalse(report.shouldShowSettingsSteps)
        }
    }

    @Test
    fun notificationsOnlyMissingOnApi33Plus() {
        val api32 = PermissionHealth.evaluate(snapshot(sdkInt = 32, notificationsGranted = false))
        assertTrue(api32.notificationsGranted)
        assertFalse(AppPermission.POST_NOTIFICATIONS in api32.missingOptional)

        val api33 = PermissionHealth.evaluate(snapshot(sdkInt = 33, notificationsGranted = false))
        assertFalse(api33.notificationsGranted)
        assertTrue(AppPermission.POST_NOTIFICATIONS in api33.missingOptional)
    }

    @Test
    fun exactAlarmsOnlyMissingOnApi31Plus() {
        val api30 = PermissionHealth.evaluate(snapshot(sdkInt = 30, exactAlarmsGranted = false))
        assertTrue(api30.exactAlarmsGranted)
        assertFalse(AppPermission.EXACT_ALARMS in api30.missingOptional)

        val api31 = PermissionHealth.evaluate(snapshot(sdkInt = 31, exactAlarmsGranted = false))
        assertFalse(api31.exactAlarmsGranted)
        assertTrue(AppPermission.EXACT_ALARMS in api31.missingOptional)
    }

    @Test
    fun missingSmsAndBatteryAreReportedCorrectly() {
        val report = PermissionHealth.evaluate(
                snapshot(
                        sdkInt = 35,
                        smsGranted = false,
                        notificationsGranted = false,
                        exactAlarmsGranted = false,
                        batteryUnrestricted = false
                )
        )
        assertEquals(listOf(AppPermission.SEND_SMS), report.missingRequired)
        assertEquals(
                listOf(
                        AppPermission.POST_NOTIFICATIONS,
                        AppPermission.EXACT_ALARMS,
                        AppPermission.BATTERY_UNRESTRICTED
                ),
                report.missingOptional
        )
        assertEquals(4, report.missingAll.size)
        assertFalse(report.isAllHealthy)
    }

    @Test
    fun permanentlyDeniedDetection() {
        // Never denied + rationale false -> first time asking, NOT permanently denied.
        val firstAsk = PermissionHealth.evaluate(
                snapshot(smsGranted = false, smsWasDeniedBefore = false, shouldShowSmsRationale = false)
        )
        assertFalse(firstAsk.isSmsPermanentlyDenied)
        assertFalse(firstAsk.shouldShowSettingsSteps)

        // Denied once + rationale true -> soft denial, can ask again.
        val softDenial = PermissionHealth.evaluate(
                snapshot(smsGranted = false, smsWasDeniedBefore = true, shouldShowSmsRationale = true)
        )
        assertFalse(softDenial.isSmsPermanentlyDenied)
        assertFalse(softDenial.shouldShowSettingsSteps)

        // Denied + rationale false -> permanently denied, show Settings steps.
        val permDenied = PermissionHealth.evaluate(
                snapshot(smsGranted = false, smsWasDeniedBefore = true, shouldShowSmsRationale = false)
        )
        assertTrue(permDenied.isSmsPermanentlyDenied)
        assertTrue(permDenied.shouldShowSettingsSteps)

        // Granted overrides previous denial flags.
        val granted = PermissionHealth.evaluate(
                snapshot(smsGranted = true, smsWasDeniedBefore = true, shouldShowSmsRationale = false)
        )
        assertFalse(granted.isSmsPermanentlyDenied)
        assertFalse(granted.shouldShowSettingsSteps)
    }

    @Test
    fun restrictedSettingsDetection() {
        // Below API 33: never restricted.
        assertFalse(
                PermissionHealth.isRestrictedSettingsLikely(
                        sdkInt = 32,
                        smsGranted = false,
                        installerPackage = null
                )
        )
        // Play Store install: not restricted.
        assertFalse(
                PermissionHealth.isRestrictedSettingsLikely(
                        sdkInt = 33,
                        smsGranted = false,
                        installerPackage = PermissionHealth.PLAY_STORE_PACKAGE
                )
        )
        // Already granted: not restricted.
        assertFalse(
                PermissionHealth.isRestrictedSettingsLikely(
                        sdkInt = 35,
                        smsGranted = true,
                        installerPackage = null
                )
        )
        // Non-store installers on API 33+: restricted likely.
        listOf(
                null,
                "",
                "   ",
                "com.google.android.packageinstaller",
                "com.samsung.android.packageinstaller"
        ).forEach { installer ->
            assertTrue(
                    "Expected restricted for installer='$installer'",
                    PermissionHealth.isRestrictedSettingsLikely(
                            sdkInt = 33,
                            smsGranted = false,
                            installerPackage = installer
                    )
            )
        }
    }

    @Test
    fun shouldShowSettingsStepsWaitsForDenialEvenWhenRestrictedLikely() {
        val beforeAsk = PermissionHealth.evaluate(
                snapshot(
                        sdkInt = 35,
                        smsGranted = false,
                        smsWasDeniedBefore = false,
                        shouldShowSmsRationale = false,
                        installerPackage = null
                )
        )
        assertTrue(beforeAsk.isRestrictedSettingsLikely)
        assertFalse(beforeAsk.shouldShowSettingsSteps)

        val afterDenial = beforeAsk.let {
            PermissionHealth.evaluate(
                    snapshot(
                            sdkInt = 35,
                            smsGranted = false,
                            smsWasDeniedBefore = true,
                            shouldShowSmsRationale = false,
                            installerPackage = null
                    )
            )
        }
        assertTrue(afterDenial.isRestrictedSettingsLikely)
        assertTrue(afterDenial.shouldShowSettingsSteps)
    }
}
