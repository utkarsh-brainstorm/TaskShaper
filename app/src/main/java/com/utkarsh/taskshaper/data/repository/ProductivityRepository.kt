package com.utkarsh.taskshaper.data.repository

import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.ProductivityEntryEntity
import com.utkarsh.taskshaper.data.local.StreakEntity
import com.utkarsh.taskshaper.data.local.StreakHistoryEntity
import com.utkarsh.taskshaper.domain.calculations.ProductivityCalculator
import com.utkarsh.taskshaper.domain.calculations.StreakScoreInput
import com.utkarsh.taskshaper.domain.calculations.TaskScoreInput
import com.utkarsh.taskshaper.domain.models.DayProductivity
import com.utkarsh.taskshaper.domain.models.StreakInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class ProductivityRepository(private val database: AppDatabase) {

    private val entryDao = database.productivityEntryDao()
    private val streakDao = database.streakDao()
    private val streakHistoryDao = database.streakHistoryDao()
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    fun todayKey(): String = LocalDate.now().format(dateFormatter)

    fun getEntriesForDateFlow(dateKey: String): Flow<List<ProductivityEntryEntity>> {
        return entryDao.getEntriesForDateFlow(dateKey)
    }

    suspend fun getEntriesForDate(dateKey: String): List<ProductivityEntryEntity> {
        return entryDao.getEntriesForDate(dateKey)
    }

    fun getAllEntriesFlow(): Flow<List<ProductivityEntryEntity>> = entryDao.getAllEntriesFlow()

    suspend fun addEntry(dateKey: String, title: String, sanity: Int, score: Int): Long {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return -1L
        val clampedSanity = sanity.coerceIn(1, 3)
        val clampedScore = score.coerceIn(1, 5)
        return entryDao.insertEntry(
            ProductivityEntryEntity(
                dateKey = dateKey,
                title = trimmed,
                sanity = clampedSanity,
                score = clampedScore
            )
        )
    }

    suspend fun deleteEntry(entry: ProductivityEntryEntity) {
        entryDao.deleteEntry(entry)
    }

    suspend fun deleteEntryById(id: Long) {
        entryDao.deleteById(id)
    }

    fun getAllStreaksFlow(): Flow<List<StreakEntity>> = streakDao.getAllStreaksFlow()

    suspend fun getAllStreaks(): List<StreakEntity> = streakDao.getAllStreaks()

    suspend fun addStreak(name: String, score: Int): Long {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return -1L
        val id = System.currentTimeMillis()
        val createdDateKey = todayKey()
        streakDao.insertStreak(
            StreakEntity(
                id = id,
                name = trimmed,
                score = score,
                createdDateKey = createdDateKey
            )
        )
        return id
    }

    suspend fun deleteStreak(id: Long) {
        streakDao.deleteById(id)
        streakHistoryDao.deleteForStreak(id)
    }

    suspend fun toggleStreak(streakId: Long, dateKey: String) {
        val existing = streakHistoryDao.getStatus(streakId, dateKey)
        val newStatus = !(existing?.isChecked ?: false)
        if (existing != null) {
            streakHistoryDao.updateStatus(
                existing.copy(
                    isChecked = newStatus,
                    updatedAt = System.currentTimeMillis()
                )
            )
        } else {
            streakHistoryDao.setStatus(
                StreakHistoryEntity(
                    streakId = streakId,
                    dateKey = dateKey,
                    isChecked = newStatus,
                    syncId = java.util.UUID.randomUUID().toString(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun getStreakStatus(streakId: Long, dateKey: String): Boolean {
        return streakHistoryDao.getStatus(streakId, dateKey)?.isChecked ?: false
    }

    suspend fun getStreakCount(streakId: Long, dateKey: String): Int {
        val allHistory = streakHistoryDao.getHistoryForStreak(streakId)
        val historyMap = allHistory.associate { it.dateKey to it.isChecked }
        return ProductivityCalculator.calculateStreakCount(dateKey) { checkDateStr ->
            historyMap[checkDateStr] ?: false
        }
    }

    suspend fun getStreaksInfoForDate(dateKey: String): List<StreakInfo> {
        val streaks = streakDao.getAllStreaks()
        return streaks.map { streak ->
            val checked = getStreakStatus(streak.id, dateKey)
            val count = getStreakCount(streak.id, dateKey)
            StreakInfo(
                id = streak.id,
                name = streak.name,
                score = streak.score,
                createdAt = streak.createdDateKey,
                isCheckedOnDate = checked,
                currentStreakCount = count,
                fireDisplay = ProductivityCalculator.formatFireEmojis(count)
            )
        }
    }

    suspend fun calculateMetric(dateKey: String): Float {
        val today = todayKey()
        val tasks = entryDao.getEntriesForDate(dateKey).map { TaskScoreInput(it.sanity, it.score) }
        val streaks = streakDao.getAllStreaks()
        val streakInputs = streaks.map { streak ->
            val checked = getStreakStatus(streak.id, dateKey)
            StreakScoreInput(
                id = streak.id,
                score = streak.score,
                createdDateString = streak.createdDateKey,
                isCheckedOnDate = checked
            )
        }
        return ProductivityCalculator.calculateMetric(tasks, streakInputs, dateKey, today)
    }

    suspend fun getDayProductivity(dateKey: String): DayProductivity {
        val metric = calculateMetric(dateKey)
        val (r, g, b) = ProductivityCalculator.metricToRgb(metric)
        val tasksCount = entryDao.getEntriesForDate(dateKey).size
        val streaksCount = streakDao.getAllStreaks().size
        return DayProductivity(
            dateKey = dateKey,
            metric = metric,
            r = r,
            g = g,
            b = b,
            tasksCount = tasksCount,
            streaksCount = streaksCount
        )
    }

    /**
     * Flow emitting the last 7 days (today is index 0, yesterday index 1, ... up to -6 days).
     * Re-calculates whenever entries, streaks, or streak history change.
     */
    fun getLast7DaysProductivityFlow(): Flow<List<DayProductivity>> {
        return combine(
            entryDao.getAllEntriesFlow(),
            streakDao.getAllStreaksFlow(),
            streakHistoryDao.getAllHistoryFlow()
        ) { _, _, _ ->
            val today = LocalDate.now()
            val list = mutableListOf<DayProductivity>()
            for (i in 0 until 7) {
                val d = today.minusDays(i.toLong()).format(dateFormatter)
                list.add(getDayProductivity(d))
            }
            list
        }
    }
}
