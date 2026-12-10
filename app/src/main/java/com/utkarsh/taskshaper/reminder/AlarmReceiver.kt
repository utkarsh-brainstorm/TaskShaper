package com.utkarsh.taskshaper.reminder

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.utkarsh.taskshaper.MainActivity
import com.utkarsh.taskshaper.R
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_ID) ?: return
        val reminderText = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_TEXT) ?: "Task Reminder"
        val reminderTime = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_TIME) ?: ""
        val reminderDate = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_DATE) ?: ""

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "taskshaper:AlarmReceiverWakeLock"
        )
        wakeLock?.acquire(10_000L) // Hold wake lock up to 10 seconds to ensure ringtone notification is dispatched

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = AppDatabase.getInstance(context)
                val allActive = db.reminderDao().getAllActiveReminders()
                val rem = allActive.find { it.id == reminderId }

                if (rem != null && !rem.isDismissed) {
                    val todayKey = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                    if (rem.dateKey < todayKey) {
                        db.reminderDao().dismissReminder(reminderId)
                        return@launch
                    }

                    // Update fired timestamp
                    val nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    db.reminderDao().markReminderFired(reminderId, nowIso)

                    showNotification(context, reminderId, reminderText, reminderTime, reminderDate)
                }
            } finally {
                pendingResult.finish()
                try {
                    if (wakeLock?.isHeld == true) {
                        wakeLock.release()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun showNotification(
        context: Context,
        id: String,
        text: String,
        time: String,
        date: String
    ) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Content intent: open app
        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            id.hashCode(),
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action: Snooze 5 min
        val snoozeIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_SNOOZE
            putExtra(ReminderScheduler.EXTRA_REMINDER_ID, id)
            putExtra(ReminderScheduler.EXTRA_REMINDER_DATE, date)
            putExtra(ReminderScheduler.EXTRA_REMINDER_TEXT, text)
            putExtra(ReminderScheduler.EXTRA_REMINDER_TIME, time)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            id.hashCode() + 1,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action: Dismiss
        val dismissIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_DISMISS
            putExtra(ReminderScheduler.EXTRA_REMINDER_ID, id)
        }
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            id.hashCode() + 2,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Ringtone / Alarm audio sound as requested
        val ringtoneSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        val title = if (time.isNotEmpty()) "⏰ $time — Reminder" else "⏰ Reminder"

        val notification = NotificationCompat.Builder(context, TaskShaperApp.REMINDERS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setSound(ringtoneSound, AudioManager.STREAM_ALARM)
            .setVibrate(longArrayOf(0, 500, 250, 500, 250, 500))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "Snooze 5 min", snoozePendingIntent)
            .addAction(0, "Dismiss", dismissPendingIntent)
            .build()

        notificationManager.notify(id.hashCode(), notification)
    }
}
