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
            installerPackage: String? = PermissionHealth.PLAY_STORE_PACKAGE,
            hibernationStatus: HibernationStatus = HibernationStatus.DISABLED
    ) = PermissionSnapshot(
            sdkInt = sdkInt,
            smsGranted = smsGranted,
            smsWasDeniedBefore = smsWasDeniedBefore,
            shouldShowSmsRationale = shouldShowSmsRationale,
            notificationsGranted = notificationsGranted,
            exactAlarmsGranted = exactAlarmsGranted,
            batteryUnrestricted = batteryUnrestricted,
            installerPackage = installerPackage,
            hibernationStatus = hibernationStatus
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
        listOf(null, "", "   ", "com.android.shell", "com.sec.android.app.samsungapps",
                "com.hihonor.appmarket", "com.xiaomi.market").forEach {
            assertFalse(PermissionHealth.isRestrictedSettingsLikely(35, false, it))
        }
        listOf(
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
                        installerPackage = "com.google.android.packageinstaller"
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
                            installerPackage = "com.google.android.packageinstaller"
                    )
            )
        }
        assertTrue(afterDenial.isRestrictedSettingsLikely)
        assertTrue(afterDenial.shouldShowSettingsSteps)
    }

    @Test
    fun hibernationStatusMappingAndReporting() {
        assertEquals(
                HibernationStatus.DISABLED,
                PermissionHealth.mapUnusedAppRestrictionsStatus(PermissionHealth.UNUSED_APP_DISABLED)
        )
        assertEquals(
                HibernationStatus.ENABLED,
                PermissionHealth.mapUnusedAppRestrictionsStatus(PermissionHealth.UNUSED_APP_API_30_BACKPORT)
        )
        assertEquals(
                HibernationStatus.ENABLED,
                PermissionHealth.mapUnusedAppRestrictionsStatus(PermissionHealth.UNUSED_APP_API_30)
        )
        assertEquals(
                HibernationStatus.ENABLED,
                PermissionHealth.mapUnusedAppRestrictionsStatus(PermissionHealth.UNUSED_APP_API_31)
        )
        assertEquals(
                HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN,
                PermissionHealth.mapUnusedAppRestrictionsStatus(0)
        )
        assertEquals(
                HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN,
                PermissionHealth.mapUnusedAppRestrictionsStatus(1)
        )

        val enabled = PermissionHealth.evaluate(snapshot(hibernationStatus = HibernationStatus.ENABLED))
        assertTrue(enabled.hibernationNeedsAction)
        assertTrue(AppPermission.HIBERNATION_DISABLED in enabled.missingOptional)
        assertFalse(enabled.isAllHealthy)

        val disabled = PermissionHealth.evaluate(snapshot(hibernationStatus = HibernationStatus.DISABLED))
        assertFalse(disabled.hibernationNeedsAction)
        assertFalse(AppPermission.HIBERNATION_DISABLED in disabled.missingOptional)
        assertTrue(disabled.isAllHealthy)

        val unknown = PermissionHealth.evaluate(snapshot(hibernationStatus = HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN))
        assertFalse(unknown.hibernationNeedsAction)
        assertFalse(AppPermission.HIBERNATION_DISABLED in unknown.missingOptional)
    }

    @Test
    fun criticalBannerReflectsOnlySmsAndExactAlarms() {
        val healthy = PermissionHealth.evaluate(snapshot())
        assertEquals(CriticalBannerState.NONE, healthy.criticalBanner)
        assertFalse(healthy.hasCriticalIssue)

        val onlyBatteryMissing = PermissionHealth.evaluate(snapshot(batteryUnrestricted = false))
        assertEquals(CriticalBannerState.NONE, onlyBatteryMissing.criticalBanner)
        assertFalse(onlyBatteryMissing.hasCriticalIssue)

        val onlyHibernationEnabled = PermissionHealth.evaluate(snapshot(hibernationStatus = HibernationStatus.ENABLED))
        assertEquals(CriticalBannerState.NONE, onlyHibernationEnabled.criticalBanner)
        assertFalse(onlyHibernationEnabled.hasCriticalIssue)

        val smsOff = PermissionHealth.evaluate(snapshot(smsGranted = false, exactAlarmsGranted = false))
        assertEquals(CriticalBannerState.SMS_OFF, smsOff.criticalBanner)
        assertTrue(smsOff.hasCriticalIssue)

        val exactOff = PermissionHealth.evaluate(snapshot(smsGranted = true, exactAlarmsGranted = false, sdkInt = 34))
        assertEquals(CriticalBannerState.EXACT_ALARMS_OFF, exactOff.criticalBanner)
        assertTrue(exactOff.hasCriticalIssue)

        val exactIgnoredPre31 = PermissionHealth.evaluate(snapshot(smsGranted = true, exactAlarmsGranted = false, sdkInt = 30))
        assertEquals(CriticalBannerState.NONE, exactIgnoredPre31.criticalBanner)
    }

    @Test
    fun defaultSmsSimNeedsActionAddsOptionalItemWithoutCriticalBanner() {
        val report =
                PermissionHealth.evaluate(
                        snapshot().copy(defaultSmsSimNeedsAction = true)
                )
        assertTrue(report.defaultSmsSimNeedsAction)
        assertTrue(AppPermission.DEFAULT_SMS_SIM in report.missingOptional)
        assertFalse(report.isAllHealthy)
        assertEquals(CriticalBannerState.NONE, report.criticalBanner)
        assertFalse(report.hasCriticalIssue)
    }
    @Test fun firstDismissalIsNotPermanent() {
        assertFalse(PermissionHealth.needsSettings(false, false, 1))
        assertFalse(PermissionHealth.needsSettings(true, true, 2))
        assertTrue(PermissionHealth.needsSettings(true, false, 2))
        assertTrue(PermissionHealth.needsSettings(false, false, 2))
    }
}
