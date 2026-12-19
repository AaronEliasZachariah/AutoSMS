package com.elias.autosms.receiver

import android.app.AlarmManager
import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootReceiverPolicyTest {

    @Test
    fun shouldRescheduleMatchesAllRequiredSystemActions() {
        assertTrue(BootReceiver.shouldReschedule(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootReceiver.shouldReschedule("com.htc.intent.action.QUICKBOOT_POWERON"))
        assertTrue(BootReceiver.shouldReschedule("android.intent.action.QUICKBOOT_POWERON"))
        assertTrue(BootReceiver.shouldReschedule(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(BootReceiver.shouldReschedule(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
        assertTrue(BootReceiver.shouldReschedule(Intent.ACTION_TIME_CHANGED))
        assertTrue(BootReceiver.shouldReschedule(Intent.ACTION_TIMEZONE_CHANGED))
    }

    @Test
    fun shouldRescheduleIgnoresNullAndUnrelatedActions() {
        assertFalse(BootReceiver.shouldReschedule(null))
        assertFalse(BootReceiver.shouldReschedule(""))
        assertFalse(BootReceiver.shouldReschedule(Intent.ACTION_BATTERY_LOW))
        assertFalse(BootReceiver.shouldReschedule(Intent.ACTION_SCREEN_ON))
    }
}
