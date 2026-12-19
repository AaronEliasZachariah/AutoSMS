package com.elias.autosms.worker

import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

/**
 * Pure Kotlin subscription selection policy (no Android framework dependencies).
 */
object SmsSubscriptionPolicy {
    // Mirrors SubscriptionManager.INVALID_SUBSCRIPTION_ID and DEFAULT_SUBSCRIPTION_ID.
    const val INVALID_SUBSCRIPTION_ID = -1
    const val DEFAULT_SUBSCRIPTION_ID = Int.MAX_VALUE

    /**
     * Picks the SMS subscription ID to send from:
     * 1. [defaultSmsSubId] if explicitly valid.
     * 2. [defaultSubId] fallback (helps dual-SIM phones set to "Ask every time").
     * 3. null if neither is a valid concrete subscription ID.
     */
    fun resolveSubscriptionId(defaultSmsSubId: Int, defaultSubId: Int): Int? =
            when {
                isConcreteSubscriptionId(defaultSmsSubId) -> defaultSmsSubId
                isConcreteSubscriptionId(defaultSubId) -> defaultSubId
                else -> null
            }

    private fun isConcreteSubscriptionId(subId: Int): Boolean =
            subId >= 0 && subId != DEFAULT_SUBSCRIPTION_ID
}

/**
 * Resolves an [SmsManager] for the device's default SMS subscription, returning null on
 * Wi-Fi-only tablets / devices without SMS capability instead of throwing.
 */
object SmsManagerProvider {
    fun resolve(context: Context): SmsManager? {
        val defaultSmsSubId =
                try {
                    SubscriptionManager.getDefaultSmsSubscriptionId()
                } catch (_: Exception) {
                    SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID
                }
        val defaultSubId =
                try {
                    SubscriptionManager.getDefaultSubscriptionId()
                } catch (_: Exception) {
                    SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID
                }
        val subId = SmsSubscriptionPolicy.resolveSubscriptionId(defaultSmsSubId, defaultSubId)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java) ?: return null
            if (subId != null) {
                try {
                    base.createForSubscriptionId(subId)
                } catch (_: Exception) {
                    base
                }
            } else {
                base
            }
        } else {
            try {
                @Suppress("DEPRECATION")
                if (subId != null) {
                    SmsManager.getSmsManagerForSubscriptionId(subId)
                } else {
                    SmsManager.getDefault()
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
