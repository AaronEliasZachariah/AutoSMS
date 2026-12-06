package com.elias.autosms.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v8  = shipped in 1.7 (sms_schedules only).
 * v9/v10 = unreleased AI auto-reply builds (extra tables; code lives on branch feature/ai-auto-reply).
 * v11 = 1.8: sms_schedules only again (+ notifyOnSend column). Any AI tables from internal
 *       test builds are dropped. Multiple recipients reuse the existing columns (no change).
 * If the AI feature is merged back later, bump to v12 and recreate its tables in a 11->12 migration.
 */
@Database(entities = [SmsSchedule::class], version = 11, exportSchema = false)
abstract class SmsScheduleDatabase : RoomDatabase() {

    abstract fun smsScheduleDao(): SmsScheduleDao

    companion object {
        @Volatile private var INSTANCE: SmsScheduleDatabase? = null

        // adds the "send late if missed" columns — existing schedules default to on with 2-hour cutoff
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_schedules ADD COLUMN sendIfMissed INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE sms_schedules ADD COLUMN missedCutoffMinutes INTEGER NOT NULL DEFAULT ${SmsSchedule.DEFAULT_CUTOFF_MINUTES}")
            }
        }

        private fun addNotifyOnSend(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE sms_schedules ADD COLUMN notifyOnSend INTEGER NOT NULL DEFAULT 0")
        }

        // 1.7 (v8) -> 1.8 (v11)
        private val MIGRATION_8_11 = object : Migration(8, 11) {
            override fun migrate(db: SupportSQLiteDatabase) = addNotifyOnSend(db)
        }

        // Internal AI test builds (v9/v10) -> 1.8: drop the AI tables, keep schedules.
        private fun dropAiTables(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS auto_reply_rules")
            db.execSQL("DROP TABLE IF EXISTS auto_reply_history")
            db.execSQL("DROP TABLE IF EXISTS context_documents")
        }
        private val MIGRATION_9_11 = object : Migration(9, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                dropAiTables(db)
                addNotifyOnSend(db)
            }
        }
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                dropAiTables(db)
                addNotifyOnSend(db)
            }
        }

        fun getDatabase(context: Context): SmsScheduleDatabase {
            return INSTANCE
                    ?: synchronized(this) {
                        val instance =
                                Room.databaseBuilder(
                                                context.applicationContext,
                                                SmsScheduleDatabase::class.java,
                                                "sms_schedule_database"
                                        )
                                        .addMigrations(
                                                MIGRATION_7_8,
                                                MIGRATION_8_11,
                                                MIGRATION_9_11,
                                                MIGRATION_10_11
                                        )
                                        .fallbackToDestructiveMigration(dropAllTables = true)
                                        .build()
                        INSTANCE = instance
                        instance
                    }
        }
    }
}
