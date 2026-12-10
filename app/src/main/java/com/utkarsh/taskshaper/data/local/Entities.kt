package com.utkarsh.taskshaper.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "tasks",
    indices = [
        Index(value = ["dateKey"]),
        Index(value = ["syncId"], unique = true)
    ]
)
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dateKey: String,
    val text: String,
    val isDone: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val orderIndex: Int = 0,
    val category: String = "General",
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "reminders",
    indices = [
        Index(value = ["dateKey"]),
        Index(value = ["isDismissed"]),
        Index(value = ["syncId"], unique = true)
    ]
)
data class ReminderEntity(
    @PrimaryKey val id: String,
    val dateKey: String,
    val text: String,
    val time: String,
    val isDismissed: Boolean = false,
    val snoozedUntil: String? = null,
    val firedAt: String? = null,
    val scheduledTimestamp: Long = 0L,
    val syncId: String = id,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "productivity_entries",
    indices = [
        Index(value = ["dateKey"]),
        Index(value = ["syncId"], unique = true)
    ]
)
data class ProductivityEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dateKey: String,
    val title: String,
    val sanity: Int, // 1=Good, 2=Bad, 3=Neutral
    val score: Int,  // 1 to 5
    val createdAt: Long = System.currentTimeMillis(),
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "streaks",
    indices = [Index(value = ["syncId"], unique = true)]
)
data class StreakEntity(
    @PrimaryKey val id: Long, // timestamp
    val name: String,
    val score: Int,
    val createdDateKey: String,
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "streak_history",
    indices = [
        Index(value = ["streakId", "dateKey"], unique = true),
        Index(value = ["syncId"], unique = true)
    ]
)
data class StreakHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val streakId: Long,
    val dateKey: String,
    val isChecked: Boolean,
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis()
)

// ── Decentralized Two-Peer SQLite Synchronization Metadata Entities ──

@Entity(tableName = "sync_control")
data class SyncControlEntity(
    @PrimaryKey val id: Int = 1,
    val isApplyingRemote: Int = 0
)

@Entity(tableName = "sync_local_clock")
data class SyncLocalClockEntity(
    @PrimaryKey val id: Int = 1,
    val nodeId: String,
    val deviceName: String,
    val lastMs: Long,
    val counter: Long,
    val schemaVersion: Int = 3
)

@Entity(tableName = "sync_peers")
data class SyncPeerEntity(
    @PrimaryKey val peerId: String,
    val peerName: String,
    val platform: String, // "android" or "gnome"
    val sharedSecretHex: String,
    val lastHost: String? = null,
    val lastPort: Int = 47822,
    val lastAckedOutSeq: Long = 0L,
    val lastInSeqSeen: Long = 0L,
    val lastSyncAtMs: Long = 0L,
    val lastDigest: String? = null,
    val autoSyncEnabled: Boolean = true,
    val pairedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "change_log",
    indices = [Index(value = ["tableName", "rowSyncId"])]
)
data class ChangeLogEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val tableName: String,
    val rowSyncId: String,
    val opType: String, // "INSERT", "UPDATE", "DELETE"
    val hlcTs: String,
    val changedAtMs: Long
)

@Entity(
    tableName = "tombstones",
    primaryKeys = ["tableName", "rowSyncId"]
)
data class TombstoneEntity(
    val tableName: String,
    val rowSyncId: String,
    val deletedHlc: String,
    val deletedAtMs: Long
)

@Entity(
    tableName = "row_metadata",
    primaryKeys = ["tableName", "rowSyncId"]
)
data class RowMetadataEntity(
    val tableName: String,
    val rowSyncId: String,
    val hlcTs: String,
    val originNode: String
)

@Entity(
    tableName = "applied_changes",
    indices = [Index(value = ["sourceNodeId", "sourceSeq"])]
)
data class AppliedChangeEntity(
    @PrimaryKey val changeId: String, // "<sourceNodeId>:<seq>"
    val sourceNodeId: String,
    val sourceSeq: Long,
    val appliedAtMs: Long
)
