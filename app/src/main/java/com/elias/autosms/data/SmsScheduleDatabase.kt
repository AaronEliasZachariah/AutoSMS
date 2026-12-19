package com.elias.autosms.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Migration SQL, kept separate so a JVM unit test can run the exact statements. */
internal object MigrationSql {
    val V7_TO_V8 = listOf(
            "ALTER TABLE sms_schedules ADD COLUMN sendIfMissed INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE sms_schedules ADD COLUMN missedCutoffMinutes INTEGER NOT NULL DEFAULT ${SmsSchedule.DEFAULT_CUTOFF_MINUTES}"
    )
    val ADD_NOTIFY_ON_SEND = listOf(
            "ALTER TABLE sms_schedules ADD COLUMN notifyOnSend INTEGER NOT NULL DEFAULT 0"
    )
    val V11_TO_V12 = listOf(
            "ALTER TABLE sms_schedules ADD COLUMN groupId INTEGER",
            "CREATE TABLE IF NOT EXISTS `contact_groups` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `colour` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `group_members` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `groupId` INTEGER NOT NULL, `name` TEXT NOT NULL, `number` TEXT NOT NULL, FOREIGN KEY(`groupId`) REFERENCES `contact_groups`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_group_members_groupId` ON `group_members` (`groupId`)"
    )
    val V12_TO_V13 = listOf(
            "ALTER TABLE sms_schedules ADD COLUMN startDay INTEGER",
            "UPDATE sms_schedules SET startDay = CAST(strftime('%Y%m%d', startDate / 1000, 'unixepoch', 'localtime') AS INTEGER)"
    )
    val DROP_AI_TABLES = listOf(
            "DROP TABLE IF EXISTS auto_reply_rules",
            "DROP TABLE IF EXISTS auto_reply_history",
            "DROP TABLE IF EXISTS context_documents"
    )
}


/**
 * v7  = 1.0–1.4. v8 = shipped in 1.5, 1.6 (code 7, current production) and 1.7 (code 8/9).
 * v9/v10 = unreleased AI auto-reply builds (extra tables; code lives on branch feature/ai-auto-reply).
 * v11 = 1.8: sms_schedules only again (+ notifyOnSend column). Any AI tables from internal
 *       test builds are dropped. Multiple recipients reuse the existing columns (no change).
 * v12 = 1.9: contact groups (contact_groups, group_members) + sms_schedules.groupId.
 * v13 = retain the local calendar date when the time zone changes.
 */
@Database(entities = [SmsSchedule::class, ContactGroup::class, GroupMember::class], version = 13, exportSchema = true)
abstract class SmsScheduleDatabase : RoomDatabase() {

    abstract fun smsScheduleDao(): SmsScheduleDao
    abstract fun groupDao(): GroupDao

    companion object {
        @Volatile private var INSTANCE: SmsScheduleDatabase? = null

        private fun SupportSQLiteDatabase.run(sql: List<String>) = sql.forEach { execSQL(it) }

        // adds the "send late if missed" columns — existing schedules default to on with 2-hour cutoff
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) = db.run(MigrationSql.V7_TO_V8)
        }

        // 1.6 / 1.7 (v8) -> 1.8 (v11)
        private val MIGRATION_8_11 = object : Migration(8, 11) {
            override fun migrate(db: SupportSQLiteDatabase) = db.run(MigrationSql.ADD_NOTIFY_ON_SEND)
        }

        // Internal AI test builds (v9/v10) -> 1.8: drop the AI tables, keep schedules.
        private val MIGRATION_9_11 = object : Migration(9, 11) {
            override fun migrate(db: SupportSQLiteDatabase) =
                    db.run(MigrationSql.DROP_AI_TABLES + MigrationSql.ADD_NOTIFY_ON_SEND)
        }
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) =
                    db.run(MigrationSql.DROP_AI_TABLES + MigrationSql.ADD_NOTIFY_ON_SEND)
        }

        // 1.8 (v11) -> 1.9 (v12): additive only, every schedule is kept as-is.
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) = db.run(MigrationSql.V11_TO_V12)
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) = db.run(MigrationSql.V12_TO_V13)
        }

        internal val ALL_MIGRATIONS: Array<Migration> =
                arrayOf(MIGRATION_7_8, MIGRATION_8_11, MIGRATION_9_11, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13)

        fun getDatabase(context: Context): SmsScheduleDatabase {
            return INSTANCE
                    ?: synchronized(this) {
                        val instance =
                                Room.databaseBuilder(
                                                context.applicationContext,
                                                SmsScheduleDatabase::class.java,
                                                "sms_schedule_database"
                                        )
                                        .addMigrations(*ALL_MIGRATIONS)
                                        // Only pre-release schemas (never shipped) may be wiped.
                                        // v7–v10 always migrate; a missing path must crash
                                        // loudly in testing rather than silently delete schedules.
                                        .fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4, 5, 6)
                                        .fallbackToDestructiveMigrationOnDowngrade(true)
                                        .build()
                        INSTANCE = instance
                        instance
                    }
        }
    }
}
