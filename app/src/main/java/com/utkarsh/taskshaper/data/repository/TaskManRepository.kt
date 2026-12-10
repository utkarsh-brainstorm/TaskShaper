package com.utkarsh.taskshaper.data.repository

import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.ReminderEntity
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.domain.models.DayTaskStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class TaskManRepository(private val database: AppDatabase) {

    private val taskDao = database.taskDao()
    private val reminderDao = database.reminderDao()
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    fun todayKey(): String = LocalDate.now().format(dateFormatter)

    fun isPastDate(dateKey: String): Boolean = dateKey < todayKey()

    fun getTasksForDateFlow(dateKey: String): Flow<List<TaskEntity>> {
        return taskDao.getTasksForDateFlow(dateKey)
    }

    suspend fun getTasksForDate(dateKey: String): List<TaskEntity> {
        return taskDao.getTasksForDate(dateKey)
    }

    fun getAllTasksFlow(): Flow<List<TaskEntity>> = taskDao.getAllTasksFlow()

    fun getLast7DaysTaskStatusFlow(): Flow<List<DayTaskStatus>> {
        return taskDao.getAllTasksFlow().map { allTasks ->
            val today = LocalDate.now()
            val tasksByDate = allTasks.groupBy { it.dateKey }
            val list = mutableListOf<DayTaskStatus>()
            for (i in 0 until 7) {
                val d = today.minusDays(i.toLong()).format(dateFormatter)
                val dayTasks = tasksByDate[d] ?: emptyList()
                val total = dayTasks.size
                val done = dayTasks.count { it.isDone }
                list.add(DayTaskStatus(dateKey = d, totalTasks = total, doneTasks = done))
            }
            list
        }
    }

    suspend fun addTask(dateKey: String, text: String, category: String = "General"): Long {
        if (isPastDate(dateKey)) return -1L
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return -1L
        return taskDao.insertTask(
            TaskEntity(
                dateKey = dateKey,
                text = trimmed,
                isDone = false,
                category = category
            )
        )
    }

    suspend fun toggleTask(task: TaskEntity) {
        if (isPastDate(task.dateKey)) return
        taskDao.updateTask(task.copy(isDone = !task.isDone, updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteTask(task: TaskEntity) {
        if (isPastDate(task.dateKey)) return
        taskDao.deleteTask(task)
    }

    fun getRemindersForDateFlow(dateKey: String): Flow<List<ReminderEntity>> {
        return reminderDao.getRemindersForDateFlow(dateKey)
    }

    suspend fun getRemindersForDate(dateKey: String): List<ReminderEntity> {
        return reminderDao.getRemindersForDate(dateKey)
    }

    fun getAllActiveRemindersFlow(): Flow<List<ReminderEntity>> = reminderDao.getAllActiveRemindersFlow()

    suspend fun getAllActiveReminders(): List<ReminderEntity> = reminderDao.getAllActiveReminders()

    suspend fun addReminder(
        dateKey: String,
        text: String,
        time: String,
        scheduledTimestamp: Long
    ): ReminderEntity? {
        if (isPastDate(dateKey)) return null
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        val id = "rem_${System.currentTimeMillis()}_${(1000..9999).random()}"
        val entity = ReminderEntity(
            id = id,
            dateKey = dateKey,
            text = trimmed,
            time = time,
            isDismissed = false,
            scheduledTimestamp = scheduledTimestamp
        )
        reminderDao.insertReminder(entity)
        return entity
    }

    suspend fun dismissReminder(id: String) {
        reminderDao.dismissReminder(id)
    }

    suspend fun snoozeReminder(id: String, minutes: Int = 5): String {
        val snoozedTime = LocalDateTime.now().plusMinutes(minutes.toLong())
        val isoString = snoozedTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        reminderDao.snoozeReminder(id, isoString)
        return isoString
    }

    suspend fun markReminderFired(id: String) {
        val firedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        reminderDao.markReminderFired(id, firedAt)
    }

    suspend fun deleteReminder(id: String) {
        reminderDao.deleteById(id)
    }
}
