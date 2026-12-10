package com.utkarsh.taskshaper.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TaskEntity::class,
        ReminderEntity::class,
        ProductivityEntryEntity::class,
        StreakEntity::class,
        StreakHistoryEntity::class,
        SyncControlEntity::class,
        SyncLocalClockEntity::class,
        SyncPeerEntity::class,
        ChangeLogEntity::class,
        TombstoneEntity::class,
        RowMetadataEntity::class,
        AppliedChangeEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun taskDao(): TaskDao
    abstract fun reminderDao(): ReminderDao
    abstract fun productivityEntryDao(): ProductivityEntryDao
    abstract fun streakDao(): StreakDao
    abstract fun streakHistoryDao(): StreakHistoryDao
    abstract fun syncDao(): SyncDao

    companion object {
        const val SCHEMA_VERSION = 3

        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN category TEXT NOT NULL DEFAULT 'General'")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val uuidSql = "lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)),2) || '-' || hex(randomblob(2)) || '-' || hex(randomblob(6)))"
                val nowMs = System.currentTimeMillis()

                // 1. Add syncId & updatedAt to all 5 domain tables and backfill existing rows
                db.execSQL("ALTER TABLE tasks ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE tasks SET syncId = $uuidSql, updatedAt = createdAt WHERE syncId = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_tasks_syncId ON tasks(syncId)")

                db.execSQL("ALTER TABLE reminders ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE reminders ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE reminders SET syncId = id, updatedAt = CASE WHEN scheduledTimestamp > 0 THEN scheduledTimestamp ELSE $nowMs END WHERE syncId = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_reminders_syncId ON reminders(syncId)")

                db.execSQL("ALTER TABLE productivity_entries ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE productivity_entries ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE productivity_entries SET syncId = $uuidSql, updatedAt = createdAt WHERE syncId = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_productivity_entries_syncId ON productivity_entries(syncId)")

                db.execSQL("ALTER TABLE streaks ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE streaks ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE streaks SET syncId = $uuidSql, updatedAt = id WHERE syncId = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_streaks_syncId ON streaks(syncId)")

                db.execSQL("ALTER TABLE streak_history ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE streak_history ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE streak_history SET syncId = $uuidSql, updatedAt = $nowMs WHERE syncId = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_streak_history_syncId ON streak_history(syncId)")

                // 2. Create Sync Metadata & CDC Tables (matching Room entity definitions identically)
                db.execSQL("CREATE TABLE IF NOT EXISTS sync_control (id INTEGER NOT NULL PRIMARY KEY, isApplyingRemote INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS sync_local_clock (id INTEGER NOT NULL PRIMARY KEY, nodeId TEXT NOT NULL, deviceName TEXT NOT NULL, lastMs INTEGER NOT NULL, counter INTEGER NOT NULL, schemaVersion INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS sync_peers (peerId TEXT NOT NULL PRIMARY KEY, peerName TEXT NOT NULL, platform TEXT NOT NULL, sharedSecretHex TEXT NOT NULL, lastHost TEXT, lastPort INTEGER NOT NULL, lastAckedOutSeq INTEGER NOT NULL, lastInSeqSeen INTEGER NOT NULL, lastSyncAtMs INTEGER NOT NULL, lastDigest TEXT, autoSyncEnabled INTEGER NOT NULL, pairedAtMs INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS change_log (seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tableName TEXT NOT NULL, rowSyncId TEXT NOT NULL, opType TEXT NOT NULL, hlcTs TEXT NOT NULL, changedAtMs INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_change_log_tableName_rowSyncId ON change_log(tableName, rowSyncId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS tombstones (tableName TEXT NOT NULL, rowSyncId TEXT NOT NULL, deletedHlc TEXT NOT NULL, deletedAtMs INTEGER NOT NULL, PRIMARY KEY(tableName, rowSyncId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS row_metadata (tableName TEXT NOT NULL, rowSyncId TEXT NOT NULL, hlcTs TEXT NOT NULL, originNode TEXT NOT NULL, PRIMARY KEY(tableName, rowSyncId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS applied_changes (changeId TEXT NOT NULL PRIMARY KEY, sourceNodeId TEXT NOT NULL, sourceSeq INTEGER NOT NULL, appliedAtMs INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_applied_changes_sourceNodeId_sourceSeq ON applied_changes(sourceNodeId, sourceSeq)")

                // 3. Initialize clock, install CDC triggers, and capture baseline for existing rows
                SyncSchemaTriggers.installTriggersAndInit(db)
                SyncSchemaTriggers.captureUnloggedBaseline(db)
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "taskshaper.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .addCallback(object : Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            SyncSchemaTriggers.installTriggersAndInit(db)
                        }

                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            SyncSchemaTriggers.installTriggersAndInit(db)
                            SyncSchemaTriggers.captureUnloggedBaseline(db)
                        }
                    })
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .setJournalMode(JournalMode.TRUNCATE)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
