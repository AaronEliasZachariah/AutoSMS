package com.elias.autosms.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Manifest-declared non-exported receiver for SmsManager SENT callbacks.
 *
 * Using an explicit component Intent targeting this receiver avoids Samsung One UI / Android 14+
 * delivery delays/drops seen with dynamic RECEIVER_NOT_EXPORTED receivers on implicit actions.
 */
class SmsSentReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra(EXTRA_TOKEN)
        if (token.isNullOrEmpty()) {
            Log.w(TAG, "Received SMS sent callback with missing token")
            return
        }
        val part = intent.getIntExtra(EXTRA_PART, 0)
        val dispatched = SmsSentCallbackRegistry.dispatch(token, part, resultCode)
        if (!dispatched) {
            Log.d(TAG, "Ignored late/stale SMS sent callback (token=$token, part=$part, result=$resultCode)")
        }
    }

    companion object {
        private const val TAG = "SmsSentReceiver"
        const val ACTION_SMS_SENT = "com.elias.autosms.ACTION_SMS_SENT"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_PART = "part"
    }
}
