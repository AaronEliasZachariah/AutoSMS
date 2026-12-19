package com.elias.autosms.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsSubscriptionPolicyTest {

    @Test
    fun prefersValidDefaultSmsSubscriptionId() {
        assertEquals(
                2,
                SmsSubscriptionPolicy.resolveSubscriptionId(defaultSmsSubId = 2, defaultSubId = 1)
        )
        assertEquals(
                0,
                SmsSubscriptionPolicy.resolveSubscriptionId(defaultSmsSubId = 0, defaultSubId = 1)
        )
    }

    @Test
    fun fallsBackToDefaultSubscriptionIdWhenSmsIsAskEveryTime() {
        assertEquals(
                3,
                SmsSubscriptionPolicy.resolveSubscriptionId(
                        defaultSmsSubId = SmsSubscriptionPolicy.INVALID_SUBSCRIPTION_ID,
                        defaultSubId = 3
                )
        )
        assertEquals(
                4,
                SmsSubscriptionPolicy.resolveSubscriptionId(
                        defaultSmsSubId = SmsSubscriptionPolicy.DEFAULT_SUBSCRIPTION_ID,
                        defaultSubId = 4
                )
        )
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
