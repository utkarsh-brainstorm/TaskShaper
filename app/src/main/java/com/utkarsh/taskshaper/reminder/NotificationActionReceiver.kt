package com.utkarsh.taskshaper.reminder

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Handle Smart Notification Task Complete action
        if (action == ACTION_MARK_TASK_DONE) {
            val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
            val notifId = intent.getIntExtra(IntelligentReminderEngine.EXTRA_NOTIFICATION_ID, (99000 + taskId).toInt())
            notificationManager.cancel(notifId)

            if (taskId != -1L) {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val db = AppDatabase.getInstance(context)
                        val tasks = db.taskDao().getAllTasks()
                        val target = tasks.find { it.id == taskId }
                        if (target != null) {
                            db.taskDao().updateTask(target.copy(isDone = true))
                            try {
                                TaskShaperApp.instance.autoBackupManager.triggerAutoBackup()
                                TaskShaperApp.instance.wifiSyncManager.onLocalDataChanged()
                            } catch (_: Exception) {}
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            return
        }

        // Handle Timed Reminder Snooze / Dismiss
        val reminderId = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_ID) ?: return
        notificationManager.cancel(reminderId.hashCode())

        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = AppDatabase.getInstance(context)
                when (action) {
                    ACTION_SNOOZE -> {
                        val snoozeMinutes = 5L
                        val snoozedTime = LocalDateTime.now().plusMinutes(snoozeMinutes)
                        val isoString = snoozedTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                        db.reminderDao().snoozeReminder(reminderId, isoString)

                        // Reschedule alarm for snooze expiration
                        val triggerMillis = snoozedTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        val scheduler = ReminderScheduler(context)
                        val all = db.reminderDao().getAllActiveReminders()
                        val rem = all.find { it.id == reminderId }
                        if (rem != null) {
                            scheduler.scheduleReminder(rem.copy(snoozedUntil = isoString, firedAt = null))
                        }
                    }
                    ACTION_DISMISS -> {
                        db.reminderDao().dismissReminder(reminderId)
                        val scheduler = ReminderScheduler(context)
                        scheduler.cancelReminder(reminderId)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_SNOOZE = "com.utkarsh.taskshaper.ACTION_SNOOZE"
        const val ACTION_DISMISS = "com.utkarsh.taskshaper.ACTION_DISMISS"
        const val ACTION_MARK_TASK_DONE = "com.utkarsh.taskshaper.ACTION_MARK_TASK_DONE"
        const val EXTRA_TASK_ID = "extra_task_id"
    }
}
