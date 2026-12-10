package com.utkarsh.taskshaper.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE dateKey = :dateKey ORDER BY isDone ASC, orderIndex ASC, id ASC")
    fun getTasksForDateFlow(dateKey: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE dateKey = :dateKey ORDER BY isDone ASC, orderIndex ASC, id ASC")
    suspend fun getTasksForDate(dateKey: String): List<TaskEntity>

    @Query("SELECT * FROM tasks")
    fun getAllTasksFlow(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE syncId = :syncId LIMIT 1")
    suspend fun getBySyncId(syncId: String): TaskEntity?

    @Query("SELECT * FROM tasks")
    suspend fun getAllTasks(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE isDone = 0 AND dateKey = :dateKey ORDER BY orderIndex ASC, id ASC")
    suspend fun getPendingTasksForDate(dateKey: String): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE isDone = 0 ORDER BY dateKey ASC, orderIndex ASC")
    suspend fun getAllPendingTasks(): List<TaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: TaskEntity): Long

    @Update
    suspend fun updateTask(task: TaskEntity)

    @Delete
    suspend fun deleteTask(task: TaskEntity)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM tasks")
    suspend fun deleteAll()
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders WHERE dateKey = :dateKey AND isDismissed = 0 ORDER BY time ASC")
    fun getRemindersForDateFlow(dateKey: String): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE dateKey = :dateKey AND isDismissed = 0 ORDER BY time ASC")
    suspend fun getRemindersForDate(dateKey: String): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE isDismissed = 0")
    suspend fun getAllActiveReminders(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE isDismissed = 0")
    fun getAllActiveRemindersFlow(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders")
    suspend fun getAllReminders(): List<ReminderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReminder(reminder: ReminderEntity)

    @Update
    suspend fun updateReminder(reminder: ReminderEntity)

    @Query("UPDATE reminders SET isDismissed = 1 WHERE id = :id")
    suspend fun dismissReminder(id: String)

    @Query("UPDATE reminders SET snoozedUntil = :snoozedUntil, firedAt = null WHERE id = :id")
    suspend fun snoozeReminder(id: String, snoozedUntil: String)

    @Query("UPDATE reminders SET firedAt = :firedAt WHERE id = :id")
    suspend fun markReminderFired(id: String, firedAt: String)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM reminders")
    suspend fun deleteAll()
}

@Dao
interface ProductivityEntryDao {
    @Query("SELECT * FROM productivity_entries WHERE dateKey = :dateKey ORDER BY id ASC")
    fun getEntriesForDateFlow(dateKey: String): Flow<List<ProductivityEntryEntity>>

    @Query("SELECT * FROM productivity_entries WHERE dateKey = :dateKey ORDER BY id ASC")
    suspend fun getEntriesForDate(dateKey: String): List<ProductivityEntryEntity>

    @Query("SELECT * FROM productivity_entries ORDER BY dateKey ASC, id ASC")
    fun getAllEntriesFlow(): Flow<List<ProductivityEntryEntity>>

    @Query("SELECT * FROM productivity_entries ORDER BY dateKey ASC, id ASC")
    suspend fun getAllEntries(): List<ProductivityEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: ProductivityEntryEntity): Long

    @Delete
    suspend fun deleteEntry(entry: ProductivityEntryEntity)

    @Query("DELETE FROM productivity_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM productivity_entries")
    suspend fun deleteAll()
}

@Dao
interface StreakDao {
    @Query("SELECT * FROM streaks ORDER BY id ASC")
    fun getAllStreaksFlow(): Flow<List<StreakEntity>>

    @Query("SELECT * FROM streaks ORDER BY id ASC")
    suspend fun getAllStreaks(): List<StreakEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStreak(streak: StreakEntity)

    @Query("DELETE FROM streaks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM streaks")
    suspend fun deleteAll()
}

@Dao
interface StreakHistoryDao {
    @Query("SELECT * FROM streak_history WHERE dateKey = :dateKey")
    fun getHistoryForDateFlow(dateKey: String): Flow<List<StreakHistoryEntity>>

    @Query("SELECT * FROM streak_history WHERE dateKey = :dateKey")
    suspend fun getHistoryForDate(dateKey: String): List<StreakHistoryEntity>

    @Query("SELECT * FROM streak_history WHERE streakId = :streakId AND dateKey = :dateKey LIMIT 1")
    suspend fun getStatus(streakId: Long, dateKey: String): StreakHistoryEntity?

    @Query("SELECT * FROM streak_history WHERE streakId = :streakId")
    suspend fun getHistoryForStreak(streakId: Long): List<StreakHistoryEntity>

    @Query("SELECT * FROM streak_history")
    suspend fun getAllHistory(): List<StreakHistoryEntity>

    @Query("SELECT * FROM streak_history")
    fun getAllHistoryFlow(): Flow<List<StreakHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setStatus(history: StreakHistoryEntity)

    @Update
    suspend fun updateStatus(history: StreakHistoryEntity)

    @Query("DELETE FROM streak_history WHERE streakId = :streakId")
    suspend fun deleteForStreak(streakId: Long)

    @Query("DELETE FROM streak_history")
    suspend fun deleteAll()
}

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_local_clock WHERE id = 1 LIMIT 1")
    suspend fun getLocalClock(): SyncLocalClockEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocalClock(clock: SyncLocalClockEntity)

    @Query("SELECT * FROM sync_peers ORDER BY pairedAtMs ASC")
    fun getAllPeersFlow(): Flow<List<SyncPeerEntity>>

    @Query("SELECT * FROM sync_peers ORDER BY pairedAtMs ASC")
    suspend fun getAllPeers(): List<SyncPeerEntity>

    @Query("SELECT * FROM sync_peers WHERE peerId = :peerId LIMIT 1")
    suspend fun getPeer(peerId: String): SyncPeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: SyncPeerEntity)

    @Query("DELETE FROM sync_peers WHERE peerId = :peerId")
    suspend fun deletePeer(peerId: String)

    @Query("UPDATE sync_peers SET lastHost = :host, lastPort = :port WHERE peerId = :peerId")
    suspend fun updatePeerEndpoint(peerId: String, host: String?, port: Int)

    @Query("UPDATE sync_peers SET autoSyncEnabled = :enabled WHERE peerId = :peerId")
    suspend fun setPeerAutoSync(peerId: String, enabled: Boolean)

    @Query("SELECT COALESCE(MAX(seq), 0) FROM change_log")
    suspend fun getMaxChangeSeq(): Long

    @Query("SELECT COUNT(*) FROM change_log WHERE seq > :sinceSeq")
    suspend fun getPendingChangeCount(sinceSeq: Long): Int
}
