package com.elias.autosms.data

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Upgrades every schema that ever shipped (v7: 1.0–1.4, v8: 1.5/1.6/1.7, v11: 1.8) plus the
 * internal AI builds (v9/v10) to v12 (1.9, contact groups) with the app's real migration SQL, then checks the result
 * against Room's exported v12 schema (the same columns/types/nullability/PK that Room
 * validates on open) and that every existing schedule survives.
 *
 * Runs on the JVM with sqlite-jdbc; the old CREATE statements are Room's own v11
 * createSql minus the columns each later version added (the entity was otherwise
 * unchanged since v7, see git history of SmsSchedule.kt).
 */
class MigrationTest {

    private fun schemaOf(version: Int) = JSONObject(
            File("schemas/com.elias.autosms.data.SmsScheduleDatabase/$version.json").readText()
    ).getJSONObject("database")

    private fun entityOf(schema: JSONObject, table: String) =
            (0 until schema.getJSONArray("entities").length())
                    .map { schema.getJSONArray("entities").getJSONObject(it) }
                    .single { it.getString("tableName") == table }

    // v11 is the base the pre-1.9 CREATE statements are derived from; v12 is the target.
    private val entity = entityOf(schemaOf(11), "sms_schedules")
    private val entityV12 = entityOf(schemaOf(12), "sms_schedules")

    private data class Col(val name: String, val affinity: String, val notNull: Boolean, val pk: Int)

    private fun expectedColumns(entity: JSONObject = entityV12): Set<Col> {
        val pkCols = entity.getJSONObject("primaryKey").getJSONArray("columnNames")
        val fields = entity.getJSONArray("fields")
        return (0 until fields.length()).map { i ->
            val f = fields.getJSONObject(i)
            val name = f.getString("columnName")
            val pk = (0 until pkCols.length()).indexOfFirst { pkCols.getString(it) == name } + 1
            Col(name, f.getString("affinity"), f.optBoolean("notNull", false), pk)
        }.toSet()
    }

    /** Room's v11 CREATE TABLE with the given columns removed. */
    private fun createSqlWithout(vararg cols: String): String {
        var sql = entity.getString("createSql").replace("\${TABLE_NAME}", "sms_schedules")
        for (c in cols) {
            val re = Regex(""",\s*`$c`[^,)]*""")
            assertTrue("column $c not found in createSql", re.containsMatchIn(sql))
            sql = sql.replace(re, "")
        }
        return sql
    }

    private val v7Create get() = createSqlWithout("sendIfMissed", "missedCutoffMinutes", "notifyOnSend")
    private val v8Create get() = createSqlWithout("notifyOnSend")
    private val aiTables = listOf(
            "CREATE TABLE IF NOT EXISTS `auto_reply_rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `displayName` TEXT NOT NULL, `phoneNumber` TEXT NOT NULL, `systemPrompt` TEXT NOT NULL, `isEnabled` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `auto_reply_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `ruleId` INTEGER, `phoneNumber` TEXT NOT NULL, `inboundText` TEXT NOT NULL, `replyText` TEXT, `status` TEXT NOT NULL, `errorMessage` TEXT, `timestamp` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `context_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `isEnabled` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
    )

    private fun open(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    /** Same algorithm Room uses (MigrationContainer.findMigrationPath for upgrades). */
    private fun migrationSqlPath(from: Int, to: Int): List<String> {
        val byStart = SmsScheduleDatabase.ALL_MIGRATIONS.groupBy { it.startVersion }
        val sql = mutableListOf<String>()
        var v = from
        while (v < to) {
            val m = byStart[v]?.filter { it.endVersion <= to }?.maxByOrNull { it.endVersion }
                    ?: throw AssertionError("No migration path from v$v (started at v$from)")
            sql += when (m.startVersion to m.endVersion) {
                7 to 8 -> MigrationSql.V7_TO_V8
                8 to 11 -> MigrationSql.ADD_NOTIFY_ON_SEND
                9 to 11, 10 to 11 -> MigrationSql.DROP_AI_TABLES + MigrationSql.ADD_NOTIFY_ON_SEND
                11 to 12 -> MigrationSql.V11_TO_V12
                else -> throw AssertionError("Test doesn't know migration ${m.startVersion}->${m.endVersion}")
            }
            v = m.endVersion
        }
        return sql
    }

    private fun Connection.actualColumns(table: String = "sms_schedules"): Set<Col> =
            createStatement().use { st ->
                st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                    val out = mutableSetOf<Col>()
                    while (rs.next()) {
                        out += Col(rs.getString("name"), rs.getString("type").uppercase(), rs.getInt("notnull") == 1, rs.getInt("pk"))
                    }
                    out
                }
            }

    private fun Connection.tableExists(name: String): Boolean =
            createStatement().use { st ->
                st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='$name'").use { it.next() }
            }

    private fun insertLegacyRows(c: Connection, hasMissedCols: Boolean) {
        val extraCols = if (hasMissedCols) ", sendIfMissed, missedCutoffMinutes" else ""
        val extraVals = if (hasMissedCols) ", 0, 30" else ""
        c.exec("INSERT INTO sms_schedules (id, contactName, phoneNumber, message, hour, minute, frequency, period, periodUnit, isEnabled, isRecurring, startDate, createdAt$extraCols) " +
                "VALUES (1, 'Mum', '+61400000001', 'Happy birthday!', 9, 0, 'Monthly', 1, 'Days', 1, 1, 1700000000000, 1700000000000$extraVals)")
        c.exec("INSERT INTO sms_schedules (id, contactName, phoneNumber, message, hour, minute, frequency, period, periodUnit, isEnabled, isRecurring, startDate, createdAt$extraCols) " +
                "VALUES (2, '0400 000 002', '0400 000 002', 'One-off', 18, 30, '', 1, 'Days', 0, 0, 1710000000000, 1710000000000$extraVals)")
    }

    private fun upgradeAndVerify(from: Int) {
        open().use { c ->
            when (from) {
                7 -> c.exec(v7Create)
                8 -> c.exec(v8Create)
                9, 10 -> { c.exec(v8Create); aiTables.forEach { c.exec(it) } }
                11 -> c.exec(entity.getString("createSql").replace("\${TABLE_NAME}", "sms_schedules"))
            }
            insertLegacyRows(c, hasMissedCols = from >= 8)

            migrationSqlPath(from, 12).forEach { c.exec(it) }

            assertEquals("v$from -> v12 schema mismatch", expectedColumns(), c.actualColumns())
            assertGroupTablesMatchSchema(c)
            c.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM sms_schedules WHERE groupId IS NOT NULL").use {
                    it.next(); assertEquals("existing schedules must not gain a group", 0, it.getInt(1))
                }
            }
            listOf("auto_reply_rules", "auto_reply_history", "context_documents").forEach {
                assertFalse("$it should be dropped (from v$from)", c.tableExists(it))
            }
            c.createStatement().use { st ->
                st.executeQuery("SELECT * FROM sms_schedules ORDER BY id").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Mum", rs.getString("contactName"))
                    assertEquals("+61400000001", rs.getString("phoneNumber"))
                    assertEquals("Happy birthday!", rs.getString("message"))
                    assertEquals("Monthly", rs.getString("frequency"))
                    assertEquals(1, rs.getInt("isEnabled"))
                    assertEquals(1700000000000L, rs.getLong("startDate"))
                    assertEquals(0, rs.getInt("notifyOnSend"))
                    if (from == 7) {
                        assertEquals(1, rs.getInt("sendIfMissed"))
                        assertEquals(SmsSchedule.DEFAULT_CUTOFF_MINUTES, rs.getInt("missedCutoffMinutes"))
                    } else {
                        assertEquals(0, rs.getInt("sendIfMissed"))
                        assertEquals(30, rs.getInt("missedCutoffMinutes"))
                    }
                    assertTrue(rs.next())
                    assertEquals("0400 000 002", rs.getString("phoneNumber"))
                    assertEquals(0, rs.getInt("isEnabled"))
                    assertFalse(rs.next())
                }
            }
        }
    }

    /** contact_groups / group_members / index must match Room's exported v12 schema. */
    private fun assertGroupTablesMatchSchema(c: Connection) {
        val schema12 = schemaOf(12)
        for (table in listOf("contact_groups", "group_members")) {
            assertEquals("$table columns", expectedColumns(entityOf(schema12, table)), c.actualColumns(table))
        }
        val members = entityOf(schema12, "group_members")
        val fk = members.getJSONArray("foreignKeys").getJSONObject(0)
        assertEquals("CASCADE", fk.getString("onDelete"))
        c.createStatement().use { st ->
            st.executeQuery("PRAGMA foreign_key_list(`group_members`)").use { rs ->
                assertTrue(rs.next())
                assertEquals("contact_groups", rs.getString("table"))
                assertEquals("groupId", rs.getString("from"))
                assertEquals("CASCADE", rs.getString("on_delete"))
            }
            st.executeQuery("SELECT name FROM sqlite_master WHERE type='index' AND name='index_group_members_groupId'")
                    .use { assertTrue("groupId index missing", it.next()) }
        }
    }

    @Test fun v7_1_0to1_4_upgradesTo12() = upgradeAndVerify(7)
    @Test fun v8_1_6and1_7_upgradesTo12() = upgradeAndVerify(8)
    @Test fun v9_internalAi_upgradesTo12() = upgradeAndVerify(9)
    @Test fun v10_internalAi_upgradesTo12() = upgradeAndVerify(10)

    /** The real 1.8 -> 1.9 path: every schedule (incl. multi-recipient and notifyOnSend) survives. */
    @Test fun v11_1_8_upgradesTo12_keepingRows() {
        open().use { c ->
            c.exec(entity.getString("createSql").replace("\${TABLE_NAME}", "sms_schedules"))
            c.exec("INSERT INTO sms_schedules (id, contactName, phoneNumber, message, hour, minute, frequency, period, periodUnit, isEnabled, isRecurring, startDate, createdAt, sendIfMissed, missedCutoffMinutes, notifyOnSend) " +
                    "VALUES (1, 'Mum', '+61400000001', 'Happy birthday!', 9, 0, 'Yearly', 1, 'Days', 1, 1, 1700000000000, 1700000000000, 0, 30, 1)")
            c.exec("INSERT INTO sms_schedules (id, contactName, phoneNumber, message, hour, minute, frequency, period, periodUnit, isEnabled, isRecurring, startDate, createdAt, sendIfMissed, missedCutoffMinutes, notifyOnSend) " +
                    "VALUES (2, 'Ann;Bob', '0400 000 003;0400 000 004', 'Team news', 17, 45, 'Weekly', 1, 'Days', 1, 1, 1710000000000, 1710000000000, 1, 120, 0)")

            migrationSqlPath(11, 12).forEach { c.exec(it) }

            assertEquals(expectedColumns(), c.actualColumns())
            assertGroupTablesMatchSchema(c)
            c.createStatement().use { st ->
                st.executeQuery("SELECT * FROM sms_schedules ORDER BY id").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Mum", rs.getString("contactName"))
                    assertEquals("Yearly", rs.getString("frequency"))
                    assertEquals(1, rs.getInt("notifyOnSend"))
                    assertEquals(0, rs.getInt("sendIfMissed"))
                    assertEquals(30, rs.getInt("missedCutoffMinutes"))
                    rs.getLong("groupId"); assertTrue(rs.wasNull())
                    assertTrue(rs.next())
                    assertEquals("Ann;Bob", rs.getString("contactName"))
                    assertEquals("0400 000 003;0400 000 004", rs.getString("phoneNumber"))
                    assertEquals(17, rs.getInt("hour"))
                    rs.getLong("groupId"); assertTrue(rs.wasNull())
                    assertFalse(rs.next())
                }
            }

            // New tables are usable: a schedule can point at a group, deleting the group
            // cascades to its members and leaves the schedule alone.
            c.exec("PRAGMA foreign_keys = ON")
            c.exec("INSERT INTO contact_groups (id, name, colour, createdAt) VALUES (1, 'Staff', -14575885, 1720000000000)")
            c.exec("INSERT INTO group_members (groupId, name, number) VALUES (1, 'Ann Lee', '0400 000 003'), (1, '', '0400 000 004')")
            c.exec("UPDATE sms_schedules SET groupId = 1 WHERE id = 2")
            c.exec("DELETE FROM contact_groups WHERE id = 1")
            c.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM group_members").use { it.next(); assertEquals(0, it.getInt(1)) }
                st.executeQuery("SELECT COUNT(*) FROM sms_schedules").use { it.next(); assertEquals(2, it.getInt(1)) }
            }
        }
    }

    @Test fun legacySingleRecipientRowsReadUnchanged() {
        val s = SmsSchedule(contactName = "Mum", phoneNumber = "+61400000001", message = "hi", hour = 9, minute = 0)
        assertEquals(listOf(Recipient("Mum", "+61400000001")), s.recipients())
        val (names, numbers) = SmsSchedule.packRecipients(listOf(Recipient("A;B", "1"), Recipient("C", "2")))
        assertEquals("A,B;C", names)
        assertEquals("1;2", numbers)
    }

    @Test fun v12To13PreservesTheOriginalInstantAndAddsALocalDay() {
        java.sql.DriverManager.getConnection("jdbc:sqlite::memory:").use { c ->
            c.exec(entityV12.getString("createSql").replace("\${TABLE_NAME}", "sms_schedules"))
            c.exec("INSERT INTO sms_schedules (id, contactName, phoneNumber, message, hour, minute, frequency, period, periodUnit, isEnabled, isRecurring, startDate, createdAt, sendIfMissed, missedCutoffMinutes, notifyOnSend) " +
                    "VALUES (1, 'A', '1234', 'Test', 9, 0, 'Daily', 1, 'Days', 1, 1, 1700000000000, 1700000000000, 1, 120, 0)")
            MigrationSql.V12_TO_V13.forEach { c.exec(it) }
            assertEquals(expectedColumns(entityOf(schemaOf(13), "sms_schedules")), c.actualColumns())
            c.createStatement().executeQuery("SELECT startDate, startDay FROM sms_schedules").use { row ->
                assertTrue(row.next())
                assertEquals(1700000000000L, row.getLong(1))
                assertEquals(SmsSchedule.wallDay(row.getLong(1)), row.getInt(2))
            }
        }
    }
}
