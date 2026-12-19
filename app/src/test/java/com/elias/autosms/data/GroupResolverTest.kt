package com.elias.autosms.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupResolverTest {

    private val groups = mutableMapOf<Long, ContactGroup>()
    private val members = mutableListOf<GroupMember>()

    private fun resolve(id: Long, countryIso: String? = null) = runBlocking {
        GroupResolver.resolve(
                id,
                { groups[it] },
                { gid -> members.filter { it.groupId == gid } },
                countryIso = countryIso
        )
    }

    private fun group(id: Long, name: String) { groups[id] = ContactGroup(id, name, 0xFF1E88E5.toInt()) }
    private fun member(gid: Long, name: String, number: String) {
        members += GroupMember(id = members.size + 1L, groupId = gid, name = name, number = number)
    }

    @Test fun resolvesMembersAtSendTime_editsApplyToLaterSends() {
        group(1, "Staff")
        member(1, "Ann Lee", "0400 000 001")
        member(1, "Bob", "0400 000 002")
        val first = resolve(1) as GroupResolution.Ready
        assertEquals(listOf("Ann Lee", "Bob"), first.recipients.map { it.name })

        // Group edited after the schedule was saved: next send sees the change.
        members.removeAll { it.name == "Bob" }
        member(1, "Cy", "0400 000 003")
        val second = resolve(1) as GroupResolution.Ready
        assertEquals(listOf("Ann Lee", "Cy"), second.recipients.map { it.name })
        assertEquals(listOf("0400000001", "0400000003"), second.recipients.map { it.number })
    }

    @Test fun onlyTheSchedulesGroupIsUsed() {
        group(1, "A"); group(2, "B")
        member(1, "Ann", "111"); member(2, "Bob", "222")
        assertEquals(listOf("222"), (resolve(2) as GroupResolution.Ready).recipients.map { it.number })
    }

    @Test fun emptyGroupIsReportedNotSent() {
        group(1, "Staff")
        assertEquals(GroupResolution.Empty("Staff"), resolve(1))
    }

    @Test fun membersWithBlankNumbersCountAsEmpty() {
        group(1, "Staff")
        member(1, "Ann", "  ")
        assertTrue(resolve(1) is GroupResolution.Empty)
    }

    @Test fun deletedGroupIsReported() {
        group(1, "Staff")
        member(1, "Ann", "0400 000 001")
        groups.remove(1)
        assertEquals(GroupResolution.Deleted, resolve(1))
    }

    @Test fun duplicateNumbersAreSentOnce_andBlankNamesFallBackToNumber() {
        group(1, "Staff")
        member(1, "Ann", "0400 000 001")
        member(1, "Ann (work)", "0400000001")
        member(1, "", "0400 000 009")
        val r = (resolve(1) as GroupResolution.Ready).recipients
        assertEquals(listOf(Recipient("Ann", "0400000001"), Recipient("0400000009", "0400000009")), r)
        // a number-only member gets no first name for {name}
        assertEquals("Hi", MergeTags.apply("Hi {name}", r[1].name))
    }

    @Test fun sanitisesBidiAndDtmfAndDedupesLocalVsInternational() {
        group(1, "AU Team")
        member(1, "Alice", "\u202A0412\u00A0345\u00A0678;123\u202C")
        member(1, "Alice (mobile)", "+61 412-345-678")
        member(1, "Invalid", "Call me")
        member(1, "Bob", "+61 400 111 222,99")

        val res = resolve(1, countryIso = "AU") as GroupResolution.Ready
        assertEquals(
                listOf(
                        Recipient("Alice", "0412345678"),
                        Recipient("Bob", "+61400111222")
                ),
                res.recipients
        )
        assertEquals(1, res.invalidCount)
    }

    @Test fun reportsInvalidCountWhenAllMembersAreInvalidVsGenuinelyEmpty() {
        group(1, "AllInvalid")
        member(1, "Bad1", "Call me")
        member(1, "Bad2", "12")
        member(1, "Blank", "   ")
        val invalidRes = resolve(1) as GroupResolution.Empty
        assertEquals(2, invalidRes.invalidCount)

        group(2, "Empty")
        val emptyRes = resolve(2) as GroupResolution.Empty
        assertEquals(0, emptyRes.invalidCount)
    }
}
