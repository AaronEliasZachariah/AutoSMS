package com.elias.autosms.worker

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.elias.autosms.utils.AppPrefs

enum class SubscriptionResolutionKind {
    EXPLICIT_SMS_DEFAULT,
    SINGLE_SIM_FALLBACK,
    OPTED_IN_DEFAULT_FALLBACK,
    AMBIGUOUS_DUAL_SIM,
    NO_CONCRETE_SUBSCRIPTION
}

data class SubscriptionResolution(
        val subscriptionId: Int?,
        val kind: SubscriptionResolutionKind
) {
    val usedFallback: Boolean
        get() =
                kind == SubscriptionResolutionKind.SINGLE_SIM_FALLBACK ||
                        kind == SubscriptionResolutionKind.OPTED_IN_DEFAULT_FALLBACK

    val needsDefaultSmsSimSelection: Boolean
        get() = kind == SubscriptionResolutionKind.AMBIGUOUS_DUAL_SIM
}

data class DualSimSmsStatus(
        val readySimCount: Int,
        val hasExplicitDefaultSmsSim: Boolean,
        val allowFallback: Boolean
) {
    val isAskEveryTimeDualSim: Boolean
        get() = readySimCount > 1 && !hasExplicitDefaultSmsSim

    val needsUserAction: Boolean
        get() = isAskEveryTimeDualSim && !allowFallback
}

sealed class SmsManagerResolution {
    data class Ready(
            val smsManager: SmsManager,
            val usedFallback: Boolean,
            val simDisplayName: String?
    ) : SmsManagerResolution()

    data object NeedsDefaultSmsSim : SmsManagerResolution()
    data object Unavailable : SmsManagerResolution()
}

/**
 * Pure Kotlin device capability and subscription selection policy (no Android framework deps).
 */
object SmsSubscriptionPolicy {
    // Mirrors SubscriptionManager.INVALID_SUBSCRIPTION_ID and DEFAULT_SUBSCRIPTION_ID.
    const val INVALID_SUBSCRIPTION_ID = -1
    const val DEFAULT_SUBSCRIPTION_ID = Int.MAX_VALUE

    fun isDeviceSmsCapable(
            hasTelephonyFeature: Boolean,
            isSmsCapable: Boolean,
            hasReadySim: Boolean
    ): Boolean = hasTelephonyFeature && isSmsCapable && hasReadySim

    fun isConcreteSubscriptionId(subId: Int): Boolean =
            subId >= 0 && subId != DEFAULT_SUBSCRIPTION_ID

    /**
     * Picks the SMS subscription ID to send from:
     * 1. [defaultSmsSubId] if explicitly valid.
     * 2. On multi-SIM phones with no explicit default SMS SIM ("Ask every time"), returns
     *    [SubscriptionResolutionKind.AMBIGUOUS_DUAL_SIM] unless the user explicitly opted in
     *    via [allowDefaultSimFallback] and [defaultSubId] is concrete.
     * 3. On single-SIM devices, falls back to [defaultSubId] if concrete.
     */
    fun resolveSubscription(
            defaultSmsSubId: Int,
            defaultSubId: Int,
            readySimCount: Int = 1,
            allowDefaultSimFallback: Boolean = false
    ): SubscriptionResolution =
            when {
                isConcreteSubscriptionId(defaultSmsSubId) ->
                    SubscriptionResolution(defaultSmsSubId, SubscriptionResolutionKind.EXPLICIT_SMS_DEFAULT)
                readySimCount > 1 ->
                    if (allowDefaultSimFallback && isConcreteSubscriptionId(defaultSubId)) {
                        SubscriptionResolution(defaultSubId, SubscriptionResolutionKind.OPTED_IN_DEFAULT_FALLBACK)
                    } else {
                        SubscriptionResolution(null, SubscriptionResolutionKind.AMBIGUOUS_DUAL_SIM)
                    }
                isConcreteSubscriptionId(defaultSubId) ->
                    SubscriptionResolution(defaultSubId, SubscriptionResolutionKind.SINGLE_SIM_FALLBACK)
                else ->
                    SubscriptionResolution(null, SubscriptionResolutionKind.NO_CONCRETE_SUBSCRIPTION)
            }

    fun resolveSubscriptionId(
            defaultSmsSubId: Int,
            defaultSubId: Int,
            readySimCount: Int = 1,
            allowDefaultSimFallback: Boolean = false
    ): Int? =
            resolveSubscription(
                            defaultSmsSubId = defaultSmsSubId,
                            defaultSubId = defaultSubId,
                            readySimCount = readySimCount,
                            allowDefaultSimFallback = allowDefaultSimFallback
                    )
                    .subscriptionId
}

/**
 * Checks device SMS capability and resolves an [SmsManager] for the chosen SMS subscription.
 * Avoids silently sending on Wi-Fi-only tablets, phones with no ready SIM, or ambiguous
 * dual-SIM devices set to "Ask every time" without user opt-in.
 */
object SmsManagerProvider {

    fun getDualSimSmsStatus(context: Context): DualSimSmsStatus {
        val tm =
                try {
                    context.getSystemService(TelephonyManager::class.java)
                } catch (_: Exception) {
                    null
                }
        val readySims = if (tm != null) readySimCount(tm) else 0
        val defaultSmsSubId = readDefaultSmsSubscriptionId()
        return DualSimSmsStatus(
                readySimCount = readySims,
                hasExplicitDefaultSmsSim = SmsSubscriptionPolicy.isConcreteSubscriptionId(defaultSmsSubId),
                allowFallback = AppPrefs.isDefaultSimFallbackAllowed(context)
        )
    }

    fun resolveWithDetails(context: Context): SmsManagerResolution {
        val pm = context.packageManager
        val telephonyFeature =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PackageManager.FEATURE_TELEPHONY_MESSAGING
                } else {
                    PackageManager.FEATURE_TELEPHONY
                }
        val hasTelephonyFeature =
                try {
                    pm.hasSystemFeature(telephonyFeature)
                } catch (_: Exception) {
                    false
                }
        val tm =
                try {
                    context.getSystemService(TelephonyManager::class.java)
                } catch (_: Exception) {
                    null
                }
        val isSmsCapable =
                try {
                    tm?.isSmsCapable == true
                } catch (_: Exception) {
                    false
                }
        val readySims = if (tm != null) readySimCount(tm) else 0

        if (!SmsSubscriptionPolicy.isDeviceSmsCapable(
                        hasTelephonyFeature = hasTelephonyFeature,
                        isSmsCapable = isSmsCapable,
                        hasReadySim = readySims > 0
                )
        ) {
            return SmsManagerResolution.Unavailable
        }

        val defaultSmsSubId = readDefaultSmsSubscriptionId()
        val defaultSubId = readDefaultSubscriptionId()
        val allowFallback = AppPrefs.isDefaultSimFallbackAllowed(context)
        val subResolution =
                SmsSubscriptionPolicy.resolveSubscription(
                        defaultSmsSubId = defaultSmsSubId,
                        defaultSubId = defaultSubId,
                        readySimCount = readySims,
                        allowDefaultSimFallback = allowFallback
                )
        if (subResolution.needsDefaultSmsSimSelection) {
            return SmsManagerResolution.NeedsDefaultSmsSim
        }

        val subId = subResolution.subscriptionId
        val manager =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val base = context.getSystemService(SmsManager::class.java) ?: return SmsManagerResolution.Unavailable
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
                } ?: return SmsManagerResolution.Unavailable

        val simName = if (subResolution.usedFallback) simDisplayNameFor(context, subId) else null
        return SmsManagerResolution.Ready(
                smsManager = manager,
                usedFallback = subResolution.usedFallback,
                simDisplayName = simName
        )
    }

    fun resolve(context: Context): SmsManager? =
            (resolveWithDetails(context) as? SmsManagerResolution.Ready)?.smsManager

    private fun readDefaultSmsSubscriptionId(): Int =
            try {
                SubscriptionManager.getDefaultSmsSubscriptionId()
            } catch (_: Exception) {
                SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID
            }

    private fun readDefaultSubscriptionId(): Int =
            try {
                SubscriptionManager.getDefaultSubscriptionId()
            } catch (_: Exception) {
                SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID
            }

    private fun readySimCount(tm: TelephonyManager): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val slots =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            tm.activeModemCount
                        } else {
                            @Suppress("DEPRECATION")
                            tm.phoneCount
                        }
                if (slots <= 0) {
                    if (tm.simState == TelephonyManager.SIM_STATE_READY) 1 else 0
                } else {
                    var ready = 0
                    for (slot in 0 until slots) {
                        if (tm.getSimState(slot) == TelephonyManager.SIM_STATE_READY) ready++
                    }
                    ready
                }
            } else {
                if (tm.simState == TelephonyManager.SIM_STATE_READY) 1 else 0
            }
        } catch (_: Exception) {
            try {
                if (tm.simState == TelephonyManager.SIM_STATE_READY) 1 else 0
            } catch (_: Exception) {
                0
            }
        }
    }

    private fun simDisplayNameFor(context: Context, subId: Int?): String? =
            try {
                val base = context.getSystemService(TelephonyManager::class.java) ?: return null
                val tm =
                        if (subId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            base.createForSubscriptionId(subId) ?: base
                        } else {
                            base
                        }
                tm.simOperatorName?.takeIf { it.isNotBlank() }
                        ?: tm.networkOperatorName?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
}
