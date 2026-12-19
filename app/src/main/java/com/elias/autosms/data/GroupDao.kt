package com.elias.autosms.data

import androidx.lifecycle.LiveData
import androidx.room.*

@Dao
interface GroupDao {

    @Query("""SELECT g.id AS id, g.name AS name, g.colour AS colour, g.createdAt AS createdAt,
              (SELECT COUNT(*) FROM group_members m WHERE m.groupId = g.id) AS memberCount
              FROM contact_groups g ORDER BY g.name COLLATE NOCASE""")
    fun observeGroupsWithCount(): LiveData<List<GroupWithCount>>

    @Query("""SELECT g.id AS id, g.name AS name, g.colour AS colour, g.createdAt AS createdAt,
              (SELECT COUNT(*) FROM group_members m WHERE m.groupId = g.id) AS memberCount
              FROM contact_groups g ORDER BY g.name COLLATE NOCASE""")
    suspend fun getGroupsWithCount(): List<GroupWithCount>

    @Query("SELECT * FROM contact_groups WHERE id = :id")
    suspend fun getGroup(id: Long): ContactGroup?

    @Query("SELECT * FROM contact_groups WHERE id = :id")
    fun observeGroup(id: Long): LiveData<ContactGroup?>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY id")
    suspend fun getMembers(groupId: Long): List<GroupMember>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY id")
    fun observeMembers(groupId: Long): LiveData<List<GroupMember>>

    @Insert
    suspend fun insertGroup(group: ContactGroup): Long

    @Update
    suspend fun updateGroup(group: ContactGroup)

    /** Members are removed too (ON DELETE CASCADE). */
    @Query("DELETE FROM contact_groups WHERE id = :id")
    suspend fun deleteGroup(id: Long)

    @Insert
    suspend fun insertMember(member: GroupMember): Long

    @Query("DELETE FROM group_members WHERE id = :id")
    suspend fun deleteMember(id: Long)

    @Query("SELECT COUNT(*) FROM sms_schedules WHERE groupId = :groupId")
    suspend fun countSchedulesUsing(groupId: Long): Int

    @androidx.room.Transaction
    suspend fun saveGroup(group: ContactGroup, members: List<GroupMember>, original: Set<Long>): Long {
        val id = if (group.id == 0L) insertGroup(group) else {
            check(getGroup(group.id) != null)
            updateGroup(group)
            group.id
        }
        val kept = members.mapTo(mutableSetOf()) { it.id }
        (original - kept).forEach { deleteMember(it) }
        members.filter { it.id == 0L }.forEach { insertMember(it.copy(groupId = id)) }
        return id
    }
}
