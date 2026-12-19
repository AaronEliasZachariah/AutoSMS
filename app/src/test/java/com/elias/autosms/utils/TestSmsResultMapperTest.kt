package com.elias.autosms.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TestSmsResultMapperTest {

    @Test
    fun mapsAllResultCodesAndTimeout() {
        assertEquals(TestSmsOutcome.SENT, TestSmsResultMapper.mapResultCode(TestSmsResultMapper.RESULT_OK))
        assertEquals(TestSmsOutcome.NO_SERVICE, TestSmsResultMapper.mapResultCode(TestSmsResultMapper.RESULT_ERROR_NO_SERVICE))
        assertEquals(TestSmsOutcome.RADIO_OFF, TestSmsResultMapper.mapResultCode(TestSmsResultMapper.RESULT_ERROR_RADIO_OFF))
        assertEquals(TestSmsOutcome.LIMIT_EXCEEDED, TestSmsResultMapper.mapResultCode(TestSmsResultMapper.RESULT_ERROR_LIMIT_EXCEEDED))
        assertEquals(TestSmsOutcome.FAILED, TestSmsResultMapper.mapResultCode(TestSmsResultMapper.RESULT_ERROR_GENERIC_FAILURE))
        assertEquals(TestSmsOutcome.FAILED, TestSmsResultMapper.mapResultCode(TestSmsResultMapper.RESULT_ERROR_NULL_PDU))
        assertEquals(TestSmsOutcome.FAILED, TestSmsResultMapper.mapResultCode(99))
        assertEquals(TestSmsOutcome.TIMED_OUT, TestSmsResultMapper.mapResultCode(null))
    }

    @Test
    fun validatesPhoneNumbersByDigitCount() {
        assertFalse(TestSmsResultMapper.isValidTestNumber(""))
        assertFalse(TestSmsResultMapper.isValidTestNumber("12"))
        assertFalse(TestSmsResultMapper.isValidTestNumber("abc"))
        assertTrue(TestSmsResultMapper.isValidTestNumber("555"))
        assertTrue(TestSmsResultMapper.isValidTestNumber("+61 400 123 456"))
    }
}
