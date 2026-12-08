package com.elias.autosms.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageForTest {
    private fun schedule(groupId: Long?) = SmsSchedule(
            contactName = "x", phoneNumber = "1", message = "Hi {name}!",
            hour = 9, minute = 0, groupId = groupId
    )

    @Test fun nonGroupScheduleSendsMessageVerbatim() =
            assertEquals("Hi {name}!", schedule(null).messageFor("Ann Lee"))

    @Test fun groupScheduleMergesFirstName() =
            assertEquals("Hi Ann!", schedule(1).messageFor("Ann Lee"))
}
