package com.elias.autosms.utils

import com.elias.autosms.data.PhoneNumbers

/**
 * Pure Kotlin mapper for "Send a test text" results (no Android framework dependencies).
 */
enum class TestSmsOutcome {
    SENT,
    NO_SERVICE,
    RADIO_OFF,
    LIMIT_EXCEEDED,
    FAILED,
    TIMED_OUT
}

object TestSmsResultMapper {
    // Mirrors Activity.RESULT_OK and SmsManager.RESULT_ERROR_* constants.
    const val RESULT_OK = -1
    const val RESULT_ERROR_GENERIC_FAILURE = 1
    const val RESULT_ERROR_RADIO_OFF = 2
    const val RESULT_ERROR_NULL_PDU = 3
    const val RESULT_ERROR_NO_SERVICE = 4
    const val RESULT_ERROR_LIMIT_EXCEEDED = 5

    fun mapResultCode(resultCode: Int?): TestSmsOutcome =
            when (resultCode) {
                null -> TestSmsOutcome.TIMED_OUT
                RESULT_OK -> TestSmsOutcome.SENT
                RESULT_ERROR_RADIO_OFF -> TestSmsOutcome.RADIO_OFF
                RESULT_ERROR_NO_SERVICE -> TestSmsOutcome.NO_SERVICE
                RESULT_ERROR_LIMIT_EXCEEDED -> TestSmsOutcome.LIMIT_EXCEEDED
                else -> TestSmsOutcome.FAILED
            }

    fun isValidTestNumber(raw: String): Boolean =
            PhoneNumbers.isValid(raw)
}
