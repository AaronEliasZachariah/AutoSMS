package com.elias.autosms.data

/** Outcome of looking up a schedule's group at send time. */
sealed interface GroupResolution {
    data class Ready(
            val groupName: String,
            val recipients: List<Recipient>,
            val invalidCount: Int = 0
    ) : GroupResolution

    data class Empty(
            val groupName: String,
            val invalidCount: Int = 0
    ) : GroupResolution

    data object Deleted : GroupResolution
}

object GroupResolver {

    /**
     * Reads the group and its members as they are NOW, so edits made after the schedule
     * was saved apply to the next send. Members without a number are ignored and the same
     * number is never included twice (one person, one SMS).
     */
    suspend fun resolve(
            groupId: Long,
            findGroup: suspend (Long) -> ContactGroup?,
            findMembers: suspend (Long) -> List<GroupMember>,
            countryIso: String? = null
    ): GroupResolution {
        val group = findGroup(groupId) ?: return GroupResolution.Deleted
        val seen = HashSet<String>()
        var invalidCount = 0
        val recipients = findMembers(groupId).mapNotNull { m ->
            val sanitized = PhoneNumbers.sanitize(m.number)
            if (sanitized == null) {
                if (m.number.isNotBlank()) invalidCount++
                return@mapNotNull null
            }
            val key = PhoneNumbers.dedupeKey(sanitized, countryIso)
            if (key.isEmpty() || !seen.add(key)) null
            else Recipient(m.name.trim().ifBlank { sanitized }, sanitized)
        }
        return if (recipients.isEmpty()) GroupResolution.Empty(group.name, invalidCount = invalidCount)
        else GroupResolution.Ready(group.name, recipients, invalidCount = invalidCount)
    }
}
