package com.utkarsh.taskshaper.data.repository

import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.ProductivityEntryEntity
import com.utkarsh.taskshaper.data.local.ReminderEntity
import com.utkarsh.taskshaper.data.local.StreakEntity
import com.utkarsh.taskshaper.data.local.StreakHistoryEntity
import com.utkarsh.taskshaper.data.local.TaskEntity
import org.json.JSONArray
import org.json.JSONObject

class JsonBackupManager(private val database: AppDatabase) {

    suspend fun clearAllData() {
        database.taskDao().deleteAll()
        database.reminderDao().deleteAll()
        database.productivityEntryDao().deleteAll()
        database.streakDao().deleteAll()
        database.streakHistoryDao().deleteAll()
    }

    suspend fun exportUnifiedJson(): String {
        val root = JSONObject()

        // 1. TaskMan Tasks
        val tasksObj = JSONObject()
        val allTasks = database.taskDao().getAllTasks()
        val tasksByDate = allTasks.groupBy { it.dateKey }
        for ((date, list) in tasksByDate) {
            val arr = JSONArray()
            for (t in list) {
                val item = JSONObject()
                item.put("text", t.text)
                item.put("done", t.isDone)
                item.put("category", t.category)
                item.put("syncId", t.syncId)
                arr.put(item)
            }
            tasksObj.put(date, arr)
        }

        // Reminders
        val remObj = JSONObject()
        val allReminders = database.reminderDao().getAllReminders()
        val remByDate = allReminders.groupBy { it.dateKey }
        for ((date, list) in remByDate) {
            val arr = JSONArray()
            for (r in list) {
                val item = JSONObject()
                item.put("id", r.id)
                item.put("text", r.text)
                item.put("time", r.time)
                item.put("dismissed", r.isDismissed)
                item.put("snoozedUntil", r.snoozedUntil ?: JSONObject.NULL)
                item.put("firedAt", r.firedAt ?: JSONObject.NULL)
                arr.put(item)
            }
            remObj.put(date, arr)
        }
        tasksObj.put("_reminders", remObj)
        root.put("taskman", tasksObj)

        // 2. Productivity Tracker Data
        val prodObj = JSONObject()
        val allEntries = database.productivityEntryDao().getAllEntries()
        val entriesByDate = allEntries.groupBy { it.dateKey }
        for ((date, list) in entriesByDate) {
            val arr = JSONArray()
            for (e in list) {
                val item = JSONObject()
                item.put("title", e.title)
                item.put("sanity", e.sanity)
                item.put("score", e.score)
                item.put("syncId", e.syncId)
                arr.put(item)
            }
            prodObj.put(date, arr)
        }
        root.put("productivity_tracker", prodObj)

        // Streaks
        val streaksRoot = JSONObject()
        val streaksArr = JSONArray()
        val allStreaks = database.streakDao().getAllStreaks()
        for (s in allStreaks) {
            val item = JSONObject()
            item.put("id", s.id)
            item.put("name", s.name)
            item.put("score", s.score)
            item.put("createdDateKey", s.createdDateKey)
            item.put("syncId", s.syncId)
            streaksArr.put(item)
        }
        streaksRoot.put("streaks", streaksArr)

        val historyObj = JSONObject()
        val allHistory = database.streakHistoryDao().getAllHistory()
        val histByDate = allHistory.groupBy { it.dateKey }
        for ((date, list) in histByDate) {
            val dateObj = JSONObject()
            for (h in list) {
                dateObj.put(h.streakId.toString(), h.isChecked)
            }
            historyObj.put(date, dateObj)
        }
        streaksRoot.put("history", historyObj)
        root.put("streaks", streaksRoot)

        return root.toString(2)
    }

    suspend fun importJson(jsonString: String): Boolean {
        return try {
            val root = JSONObject(jsonString)

            // Case 1: Unified JSON
            if (root.has("taskman") || root.has("productivity_tracker") || root.has("streaks")) {
                if (root.has("taskman")) {
                    importTaskManData(root.getJSONObject("taskman"))
                }
                if (root.has("productivity_tracker")) {
                    importProductivityData(root.getJSONObject("productivity_tracker"))
                }
                if (root.has("streaks")) {
                    importStreaksData(root.getJSONObject("streaks"))
                }
                return true
            }

            // Case 2: HabitShaper streaks.json
            if (root.has("streaks") && root.has("history")) {
                importStreaksData(root)
                return true
            }

            // Case 3: TaskMan data.json (contains _reminders or dates with {text, done})
            if (root.has("_reminders")) {
                importTaskManData(root)
                return true
            }

            // Case 4: HabitShaper data.json (date keys mapping to [{title, sanity, score}])
            var looksLikeHabitShaper = false
            for (key in root.keys()) {
                val arr = root.optJSONArray(key)
                if (arr != null && arr.length() > 0) {
                    val first = arr.optJSONObject(0)
                    if (first != null && first.has("sanity") && first.has("score")) {
                        looksLikeHabitShaper = true
                        break
                    }
                }
            }

            if (looksLikeHabitShaper) {
                importProductivityData(root)
                return true
            }

            // Fallback: check if date keys map to {text, done}
            importTaskManData(root)
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun importTaskManData(obj: JSONObject) {
        val taskDao = database.taskDao()
        val reminderDao = database.reminderDao()

        for (dateKey in obj.keys()) {
            if (dateKey == "_reminders") {
                val remObj = obj.getJSONObject(dateKey)
                for (remDate in remObj.keys()) {
                    val remArr = remObj.optJSONArray(remDate) ?: continue
                    for (i in 0 until remArr.length()) {
                        val item = remArr.getJSONObject(i)
                        val id = item.optString("id", "rem_${System.currentTimeMillis()}_$i")
                        val text = item.optString("text", "")
                        val time = item.optString("time", "12:00")
                        val dismissed = item.optBoolean("dismissed", false)
                        val snoozed = if (item.isNull("snoozedUntil")) null else item.optString("snoozedUntil")
                        val fired = if (item.isNull("firedAt")) null else item.optString("firedAt")
                        reminderDao.insertReminder(
                            ReminderEntity(
                                id = id,
                                dateKey = remDate,
                                text = text,
                                time = time,
                                isDismissed = dismissed,
                                snoozedUntil = snoozed,
                                firedAt = fired
                            )
                        )
                    }
                }
            } else {
                val taskArr = obj.optJSONArray(dateKey) ?: continue
                for (i in 0 until taskArr.length()) {
                    val item = taskArr.getJSONObject(i)
                    val text = item.optString("text", "")
                    val done = item.optBoolean("done", false)
                    val category = item.optString("category", "General")
                    val syncId = item.optString("syncId", "").ifEmpty { java.util.UUID.randomUUID().toString() }
                    if (text.isNotEmpty()) {
                        taskDao.insertTask(
                            TaskEntity(
                                dateKey = dateKey,
                                text = text,
                                isDone = done,
                                orderIndex = i,
                                category = category,
                                syncId = syncId
                            )
                        )
                    }
                }
            }
        }
    }

    private suspend fun importProductivityData(obj: JSONObject) {
        val prodDao = database.productivityEntryDao()
        for (dateKey in obj.keys()) {
            val arr = obj.optJSONArray(dateKey) ?: continue
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val title = item.optString("title", "")
                val sanity = item.optInt("sanity", 3)
                val score = item.optInt("score", 1)
                val syncId = item.optString("syncId", "").ifEmpty { java.util.UUID.randomUUID().toString() }
                if (title.isNotEmpty()) {
                    prodDao.insertEntry(
                        ProductivityEntryEntity(
                            dateKey = dateKey,
                            title = title,
                            sanity = sanity,
                            score = score,
                            syncId = syncId
                        )
                    )
                }
            }
        }
    }

    private suspend fun importStreaksData(obj: JSONObject) {
        val streakDao = database.streakDao()
        val historyDao = database.streakHistoryDao()

        val streaksArr = obj.optJSONArray("streaks")
        if (streaksArr != null) {
            for (i in 0 until streaksArr.length()) {
                val item = streaksArr.getJSONObject(i)
                val id = item.optLong("id", System.currentTimeMillis())
                val name = item.optString("name", "Streak")
                val score = item.optInt("score", 1)
                val createdDateKey = item.optString("createdDateKey", "2026-01-01")
                val syncId = item.optString("syncId", "").ifEmpty { java.util.UUID.randomUUID().toString() }
                streakDao.insertStreak(
                    StreakEntity(
                        id = id,
                        name = name,
                        score = score,
                        createdDateKey = createdDateKey,
                        syncId = syncId
                    )
                )
            }
        }

        val historyObj = obj.optJSONObject("history")
        if (historyObj != null) {
            for (dateKey in historyObj.keys()) {
                val dateMap = historyObj.optJSONObject(dateKey) ?: continue
                for (idStr in dateMap.keys()) {
                    val streakId = idStr.toLongOrNull() ?: continue
                    val checked = dateMap.optBoolean(idStr, false)
                    historyDao.setStatus(
                        StreakHistoryEntity(
                            streakId = streakId,
                            dateKey = dateKey,
                            isChecked = checked
                        )
                    )
                }
            }
        }
    }
}
