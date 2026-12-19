package com.elias.autosms.receiver

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.elias.autosms.repository.SmsScheduleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (shouldReschedule(intent.action)) {
            // Use goAsync() to keep the BroadcastReceiver alive during async work
            val pendingResult = goAsync()

            // Use SupervisorJob so failures don't cancel sibling coroutines
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                try {
                    val repository = SmsScheduleRepository(context.applicationContext)
                    repository.rescheduleAllEnabled()
                } catch (e: Exception) {
                    Log.e("BootReceiver", "Failed to reschedule after ${intent.action}", e)
                } finally {
                    // Always finish the pending result to prevent ANR
                    pendingResult.finish()
                }
            }
        }
    }

    companion object {
        private val RESCHEDULE_ACTIONS = setOf(
                Intent.ACTION_BOOT_COMPLETED,
                "com.htc.intent.action.QUICKBOOT_POWERON",
                "android.intent.action.QUICKBOOT_POWERON",
                Intent.ACTION_MY_PACKAGE_REPLACED,
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED
        )

        /** Pure helper so the handled broadcast actions can be unit-tested. */
        fun shouldReschedule(action: String?): Boolean = action != null && action in RESCHEDULE_ACTIONS
    }
}
