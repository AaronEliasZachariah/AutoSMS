package com.elias.autosms.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Room 11 -> 12 migration against the exported schemas (app/schemas, packaged as test assets). */
@RunWith(AndroidJUnit4::class)
class Migration11To12Test {

    private val dbName = "migration-11-12-test"

    @get:Rule
    val helper = MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            SmsScheduleDatabase::class.java
    )

    private fun SupportSQLiteDatabase.insertV11(
            id: Long, name: String, number: String, message: String, hour: Int, minute: Int,
            recurring: Boolean, notify: Boolean
    ) = execSQL(
            "INSERT INTO sms_schedules (id, contactName, phoneNumber, message, hour, minute, frequency, " +
                    "period, periodUnit, isEnabled, isRecurring, startDate, createdAt, sendIfMissed, " +
                    "missedCutoffMinutes, notifyOnSend) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any>(id, name, number, message, hour, minute, "Weekly", 2, "Weeks", 1,
                    if (recurring) 1 else 0, 1_700_000_000_000L + id, 1_690_000_000_000L + id, 0, 45,
                    if (notify) 1 else 0)
    )

    @Test
    fun migrate12To13_preservesLocalDayAndFlags() {
        helper.createDatabase(dbName, 12).use { db ->
            db.insertV11(1, "Local", "123", "Test", 6, 30, recurring = true, notify = true)
        }
        val migration = SmsScheduleDatabase.ALL_MIGRATIONS.single { it.startVersion == 12 }
        helper.runMigrationsAndValidate(dbName, 13, true, migration).use { db ->
            db.query("SELECT startDay, notifyOnSend, isRecurring FROM sms_schedules").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(SmsSchedule.wallDay(1_700_000_000_001L), row.getInt(0))
                assertEquals(1, row.getInt(1))
                assertEquals(1, row.getInt(2))
            }
        }
    }

    @Test
    fun migrate11To12_keepsSchedulesAndAddsGroupTables() {
        helper.createDatabase(dbName, 11).use { db ->
            db.insertV11(1, "Mum", "5551234", "Happy birthday!", 9, 30, recurring = true, notify = true)
            db.insertV11(2, "Dad, Sam", "5554321;5559876", "Dinner at 7", 18, 5, recurring = false, notify = false)
        }

        val migration = SmsScheduleDatabase.ALL_MIGRATIONS.single { it.startVersion == 11 && it.endVersion == 12 }
        // validateDroppedTables = true -> Room checks the result against the exported v12 schema.
        helper.runMigrationsAndValidate(dbName, 12, true, migration).use { db ->
            db.query("SELECT * FROM sms_schedules ORDER BY id").use { c ->
                assertEquals(2, c.count)
                fun str(col: String) = c.getString(c.getColumnIndexOrThrow(col))
                fun num(col: String) = c.getLong(c.getColumnIndexOrThrow(col))

                assertTrue(c.moveToFirst())
                assertEquals(1L, num("id"))
                assertEquals("Mum", str("contactName"))
                assertEquals("5551234", str("phoneNumber"))
                assertEquals("Happy birthday!", str("message"))
                assertEquals(9L, num("hour"))
                assertEquals(30L, num("minute"))
                assertEquals("Weekly", str("frequency"))
                assertEquals(2L, num("period"))
                assertEquals("Weeks", str("periodUnit"))
                assertEquals(1L, num("isEnabled"))
                assertEquals(1L, num("isRecurring"))
                assertEquals(1_700_000_000_001L, num("startDate"))
                assertEquals(1_690_000_000_001L, num("createdAt"))
                assertEquals(0L, num("sendIfMissed"))
                assertEquals(45L, num("missedCutoffMinutes"))
                assertEquals(1L, num("notifyOnSend"))
                assertTrue(c.isNull(c.getColumnIndexOrThrow("groupId")))

                assertTrue(c.moveToNext())
                assertEquals("Dad, Sam", str("contactName"))
                assertEquals("5554321;5559876", str("phoneNumber"))
                assertEquals("Dinner at 7", str("message"))
                assertEquals(18L, num("hour"))
                assertEquals(0L, num("isRecurring"))
                assertEquals(0L, num("notifyOnSend"))
                assertTrue(c.isNull(c.getColumnIndexOrThrow("groupId")))
            }

            // New group tables exist and are usable (incl. FK cascade).
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("INSERT INTO contact_groups (id, name, colour, createdAt) VALUES (1, 'Staff', 255, 1)")
            db.execSQL("INSERT INTO group_members (groupId, name, number) VALUES (1, 'A', '5554')")
            db.execSQL("UPDATE sms_schedules SET groupId = 1 WHERE id = 1")
            db.query("SELECT COUNT(*) FROM group_members").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
            db.execSQL("DELETE FROM contact_groups WHERE id = 1")
            db.query("SELECT COUNT(*) FROM group_members").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }
}
