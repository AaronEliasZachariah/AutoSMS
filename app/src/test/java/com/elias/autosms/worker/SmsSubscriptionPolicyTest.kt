package com.elias.autosms.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsSubscriptionPolicyTest {

    @Test
    fun isDeviceSmsCapableRequiresFeatureCapabilityAndReadySim() {
        assertTrue(
                SmsSubscriptionPolicy.isDeviceSmsCapable(
                        hasTelephonyFeature = true,
                        isSmsCapable = true,
                        hasReadySim = true
                )
        )
        assertFalse(
                SmsSubscriptionPolicy.isDeviceSmsCapable(
                        hasTelephonyFeature = false,
                        isSmsCapable = true,
                        hasReadySim = true
                )
        )
        assertFalse(
                SmsSubscriptionPolicy.isDeviceSmsCapable(
                        hasTelephonyFeature = true,
                        isSmsCapable = false,
                        hasReadySim = true
                )
        )
        assertFalse(
                SmsSubscriptionPolicy.isDeviceSmsCapable(
                        hasTelephonyFeature = true,
                        isSmsCapable = true,
                        hasReadySim = false
                )
        )
    }

    @Test
    fun prefersValidDefaultSmsSubscriptionId() {
        val res =
                SmsSubscriptionPolicy.resolveSubscription(
                        defaultSmsSubId = 2,
                        defaultSubId = 1,
                        readySimCount = 2,
                        allowDefaultSimFallback = false
                )
        assertEquals(2, res.subscriptionId)
        assertEquals(SubscriptionResolutionKind.EXPLICIT_SMS_DEFAULT, res.kind)
        assertFalse(res.usedFallback)
        assertFalse(res.needsDefaultSmsSimSelection)
        assertEquals(
                0,
                SmsSubscriptionPolicy.resolveSubscriptionId(defaultSmsSubId = 0, defaultSubId = 1)
        )
    }

    @Test
    fun singleSimFallsBackToDefaultSubscriptionIdWhenSmsUnset() {
        val res =
                SmsSubscriptionPolicy.resolveSubscription(
                        defaultSmsSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID,
                        defaultSubId = 3,
                        readySimCount = 1,
                        allowDefaultSimFallback = false
                )
        assertEquals(3, res.subscriptionId)
        assertEquals(SubscriptionResolutionKind.SINGLE_SIM_FALLBACK, res.kind)
        assertTrue(res.usedFallback)
        assertFalse(res.needsDefaultSmsSimSelection)
        assertEquals(
                4,
                SmsSubscriptionPolicy.resolveSubscriptionId(
                        defaultSmsSubId = SmsSubscriptionPolicy.DEFAULT_SUBSCRIPTION_ID,
                        defaultSubId = 4,
                        readySimCount = 1
                )
        )
    }

    @Test
    fun dualSimAskEveryTimeRequiresOptInBeforeFallingBack() {
        val blocked =
                SmsSubscriptionPolicy.resolveSubscription(
                        defaultSmsSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID,
                        defaultSubId = 3,
                        readySimCount = 2,
                        allowDefaultSimFallback = false
                )
        assertNull(blocked.subscriptionId)
        assertEquals(SubscriptionResolutionKind.AMBIGUOUS_DUAL_SIM, blocked.kind)
        assertTrue(blocked.needsDefaultSmsSimSelection)
        assertFalse(blocked.usedFallback)

        val optedIn =
                SmsSubscriptionPolicy.resolveSubscription(
                        defaultSmsSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID,
                        defaultSubId = 3,
                        readySimCount = 2,
                        allowDefaultSimFallback = true
                )
        assertEquals(3, optedIn.subscriptionId)
        assertEquals(SubscriptionResolutionKind.OPTED_IN_DEFAULT_FALLBACK, optedIn.kind)
        assertTrue(optedIn.usedFallback)
        assertFalse(optedIn.needsDefaultSmsSimSelection)
    }

    @Test
    fun returnsNullWhenNeitherSubscriptionIdIsConcrete() {
        assertNull(
                SmsSubscriptionPolicy.resolveSubscriptionId(
                        defaultSmsSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID,
                        defaultSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID
                )
        )
        assertNull(
                SmsSubscriptionPolicy.resolveSubscriptionId(
                        defaultSmsSubId = SmsSubscriptionPolicy.DEFAULT_SUBSCRIPTION_ID,
                        defaultSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID
                )
        )
        assertNull(
                SmsSubscriptionPolicy.resolveSubscriptionId(
                        defaultSmsSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID,
                        defaultSubId = SmsSubscriptionPolicy.DEFAULT_SUBSCRIPTION_ID
                )
        )
    }
}
