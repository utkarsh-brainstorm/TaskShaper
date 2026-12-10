package com.utkarsh.taskshaper.reminder

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.utkarsh.taskshaper.MainActivity
import com.utkarsh.taskshaper.R
import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.domain.models.TaskCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object IntelligentReminderEngine {

    private const val TAG = "SmartReminderEngine"
    private const val PREFS_NAME = "taskshaper_smart_prefs"
    const val NOTIFICATION_CHANNEL_ID = "taskshaper_intelligent_nudges"
    const val ACTION_SMART_EVALUATE = "com.utkarsh.taskshaper.ACTION_SMART_EVALUATE"
    const val EXTRA_NOTIFICATION_ID = "smart_notif_id"

    private const val KEY_ENABLED = "smart_reminders_enabled"
    private const val KEY_LAST_UNLOCK_TIME = "last_unlock_time"
    private const val KEY_LAST_SMART_NOTIF_TIME = "last_smart_notif_time"
    private const val KEY_RECENT_TIMESTAMPS = "recent_notif_timestamps"
    private const val KEY_LAST_TASK_ID = "last_notified_task_id"

    // Anti-spam rules
    private const val MAX_NOTIFICATIONS_PER_HOUR = 2
    private const val MIN_COOLDOWN_MILLIS = 15 * 60 * 1000L // At least 15 min between smart notifications
    private const val LONG_TIME_IDLE_MILLIS = 35 * 60 * 1000L // 35+ min idle counts as "opening phone after long time"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) {
            scheduleNextSmartEvaluation(context, delayMinutes = 25)
        } else {
            cancelNextSmartEvaluation(context)
        }
    }

    /**
     * Called when user unlocks device (ACTION_USER_PRESENT).
     */
    fun onUserPresent(context: Context) {
        val prefs = getPrefs(context)
        val now = System.currentTimeMillis()
        val lastUnlock = prefs.getLong(KEY_LAST_UNLOCK_TIME, 0L)
        prefs.edit().putLong(KEY_LAST_UNLOCK_TIME, now).apply()

        val isOpeningAfterLongTime = lastUnlock > 0L && (now - lastUnlock) >= LONG_TIME_IDLE_MILLIS

        CoroutineScope(Dispatchers.IO).launch {
            evaluateAndNotify(
                context = context,
                triggerReason = if (isOpeningAfterLongTime) TriggerReason.OPENING_AFTER_LONG_TIME else TriggerReason.DEVICE_ACTIVE
            )
        }
    }

    /**
     * Periodic smart evaluator trigger.
     */
    fun onPeriodicCheck(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            evaluateAndNotify(context, TriggerReason.PERIODIC_CHECK)
        }
    }

    enum class TriggerReason {
        OPENING_AFTER_LONG_TIME,
        DEVICE_ACTIVE,
        PERIODIC_CHECK
    }

    /**
     * Evaluates whether anti-spam allows notification, selects optimal candidate task
     * matching time-of-day & category rules, and dispatches notification.
     */
    suspend fun evaluateAndNotify(
        context: Context,
        triggerReason: TriggerReason
    ) {
        val prefs = getPrefs(context)
        val nowMillis = System.currentTimeMillis()
        val nowLdt = LocalDateTime.now()

        // 1. Check if feature is enabled
        if (!isEnabled(context)) {
            Log.d(TAG, "Intelligent reminders disabled; skipping.")
            return
        }

        // 2. Strict Anti-Spam Check: max 2 notifications per hour + 15 min cooldown
        if (!canNotify(prefs, nowMillis)) {
            Log.d(TAG, "Anti-spam limits active (max 2/hour or cooldown); skipping notification.")
            scheduleNextSmartEvaluation(context, delayMinutes = 25)
            return
        }

        // 3. Sleep protection: do not notify between 23:00 and 07:00
        val currentHour = nowLdt.hour
        if (currentHour >= 23 || currentHour < 7) {
            Log.d(TAG, "Quiet hours (11 PM - 7 AM); skipping.")
            scheduleNextSmartEvaluation(context, delayMinutes = 60)
            return
        }

        // 4. Retrieve pending tasks for today only (past tasks are locked/read-only and must never be notified)
        val db = AppDatabase.getInstance(context)
        val todayKey = nowLdt.toLocalDate().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val pendingToday = db.taskDao().getPendingTasksForDate(todayKey)

        if (pendingToday.isEmpty()) {
            Log.d(TAG, "No pending tasks found for today ($todayKey); skipping.")
            scheduleNextSmartEvaluation(context, delayMinutes = 45)
            return
        }

        // 5. Category-aware matching (only among today's pending tasks)
        val lastNotifiedTaskId = prefs.getLong(KEY_LAST_TASK_ID, -1L)
        val bestTask = selectBestTask(pendingToday, nowLdt, lastNotifiedTaskId, todayKey = todayKey)

        if (bestTask == null) {
            Log.d(TAG, "No eligible tasks matching current category time window for today.")
            scheduleNextSmartEvaluation(context, delayMinutes = 30)
            return
        }

        // 6. Post the smart notification!
        postSmartNotification(context, bestTask, triggerReason, nowLdt)
        recordNotificationSent(prefs, nowMillis, bestTask.id)

        // 7. Schedule next evaluation (25-35 minutes)
        scheduleNextSmartEvaluation(context, delayMinutes = 30)
    }

    /**
     * Selects the highest priority task based on category timing constraints.
     */
    fun selectBestTask(
        tasks: List<TaskEntity>,
        nowLdt: LocalDateTime,
        lastNotifiedId: Long,
        todayKey: String? = null
    ): TaskEntity? {
        val eligibleTasks = tasks.filter { task ->
            !task.isDone && (todayKey == null || task.dateKey >= todayKey) && run {
                val cat = TaskCategory.fromString(task.category)
                cat.isOptimalNotificationTime(nowLdt)
            }
        }

        if (eligibleTasks.isEmpty()) return null

        // Priority weighting based on category and time context
        val sorted = eligibleTasks.sortedWith(
            compareByDescending<TaskEntity> { task ->
                val cat = TaskCategory.fromString(task.category)
                when (cat) {
                    // During Work window (9-5 weekdays), Work tasks have utmost priority
                    TaskCategory.WORK -> if (cat.isOptimalNotificationTime(nowLdt)) 100 else 0
                    // During Study window (evenings / Sundays), Study tasks have utmost priority
                    TaskCategory.STUDY -> if (cat.isOptimalNotificationTime(nowLdt)) 95 else 0
                    TaskCategory.HEALTH -> 50
                    TaskCategory.PERSONAL -> 40
                    TaskCategory.GENERAL -> 30
                }
            }.thenBy { it.id == lastNotifiedId } // Prefer tasks not just notified
        )

        return sorted.firstOrNull()
    }

    private fun canNotify(prefs: SharedPreferences, nowMillis: Long): Boolean {
        // Cooldown check: at least 15 min between smart nudges
        val lastNotif = prefs.getLong(KEY_LAST_SMART_NOTIF_TIME, 0L)
        if (lastNotif > 0L && (nowMillis - lastNotif) < MIN_COOLDOWN_MILLIS) {
            return false
        }

        // Rolling 1-hour anti-spam window check
        val oneHourAgo = nowMillis - (60 * 60 * 1000L)
        val timestampsStr = prefs.getString(KEY_RECENT_TIMESTAMPS, "") ?: ""
        val recentCount = timestampsStr.split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .count { it > oneHourAgo }

        return recentCount < MAX_NOTIFICATIONS_PER_HOUR
    }

    private fun recordNotificationSent(prefs: SharedPreferences, nowMillis: Long, taskId: Long) {
        val oneHourAgo = nowMillis - (60 * 60 * 1000L)
        val timestampsStr = prefs.getString(KEY_RECENT_TIMESTAMPS, "") ?: ""
        val validTimestamps = timestampsStr.split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { it > oneHourAgo }
            .toMutableList()

        validTimestamps.add(nowMillis)

        prefs.edit()
            .putString(KEY_RECENT_TIMESTAMPS, validTimestamps.joinToString(","))
            .putLong(KEY_LAST_SMART_NOTIF_TIME, nowMillis)
            .putLong(KEY_LAST_TASK_ID, taskId)
            .apply()
    }

    private fun postSmartNotification(
        context: Context,
        task: TaskEntity,
        triggerReason: TriggerReason,
        nowLdt: LocalDateTime
    ) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val category = TaskCategory.fromString(task.category)

        // Dynamic, contextual title
        val title = when (triggerReason) {
            TriggerReason.OPENING_AFTER_LONG_TIME -> {
                when (category) {
                    TaskCategory.WORK -> "⚡ Back online • 💼 Work Priority"
                    TaskCategory.STUDY -> "⚡ Welcome back • 📚 Study Focus"
                    else -> "⚡ Next Priority Task"
                }
            }
            TriggerReason.DEVICE_ACTIVE -> {
                when (category) {
                    TaskCategory.WORK -> "💼 Work Hours Focus (9–5)"
                    TaskCategory.STUDY -> "📚 Study Reminder"
                    TaskCategory.HEALTH -> "🏃 Health & Wellbeing"
                    TaskCategory.PERSONAL -> "👤 Personal Task"
                    TaskCategory.GENERAL -> "🎯 Today's Next Task"
                }
            }
            TriggerReason.PERIODIC_CHECK -> {
                when (category) {
                    TaskCategory.WORK -> "💼 Work Milestone"
                    TaskCategory.STUDY -> "📚 Evening Study Session"
                    else -> "🎯 Intelligent Task Reminder"
                }
            }
        }

        // Content intent: open Today screen
        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            task.id.toInt(),
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action: Mark Done
        val markDoneIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_TASK_DONE
            putExtra(NotificationActionReceiver.EXTRA_TASK_ID, task.id)
            putExtra(EXTRA_NOTIFICATION_ID, 99000 + task.id.toInt())
        }
        val markDonePendingIntent = PendingIntent.getBroadcast(
            context,
            (task.id + 7000).toInt(),
            markDoneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("${category.icon} ${task.text}")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${category.icon} ${task.text}\nCategory: ${category.displayName}"))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "✓ Mark Done", markDonePendingIntent)
            .addAction(0, "Open App", contentPendingIntent)
            .build()

        notificationManager.notify(99000 + task.id.toInt(), notification)
        Log.i(TAG, "Intelligent notification sent for task ${task.id} (${category.displayName}): ${task.text}")
    }

    fun scheduleNextSmartEvaluation(context: Context, delayMinutes: Int = 30) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val triggerAt = System.currentTimeMillis() + (delayMinutes * 60 * 1000L)

            val intent = Intent(context, IntelligentReminderReceiver::class.java).apply {
                action = ACTION_SMART_EVALUATE
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                88881,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to schedule smart evaluation", e)
        }
    }

    private fun cancelNextSmartEvaluation(context: Context) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, IntelligentReminderReceiver::class.java).apply {
                action = ACTION_SMART_EVALUATE
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                88881,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pendingIntent != null) {
                alarmManager.cancel(pendingIntent)
                pendingIntent.cancel()
            }
        } catch (_: Exception) {}
    }
}
