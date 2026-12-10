package com.utkarsh.taskshaper.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.ReminderEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class ReminderScheduler(private val context: Context) {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    fun scheduleReminder(reminder: ReminderEntity) {
        if (reminder.isDismissed || alarmManager == null) return

        val triggerAtMillis = calculateTriggerMillis(reminder)
        if (triggerAtMillis <= System.currentTimeMillis()) return

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_REMINDER_ID, reminder.id)
            putExtra(EXTRA_REMINDER_TEXT, reminder.text)
            putExtra(EXTRA_REMINDER_TIME, reminder.time)
            putExtra(EXTRA_REMINDER_DATE, reminder.dateKey)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            reminder.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
        } catch (e: SecurityException) {
            alarmManager.set(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
            )
        }
    }

    fun cancelReminder(reminderId: String) {
        if (alarmManager == null) return
        val intent = Intent(context, AlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            reminderId.hashCode(),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    fun rescheduleAllActiveReminders() {
        CoroutineScope(Dispatchers.IO).launch {
            val db = AppDatabase.getInstance(context)
            val active = db.reminderDao().getAllActiveReminders()
            val todayKey = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
            for (rem in active) {
                if (rem.dateKey < todayKey) {
                    // Auto-dismiss past reminders so they are never scheduled
                    db.reminderDao().dismissReminder(rem.id)
                } else {
                    scheduleReminder(rem)
                }
            }
        }
    }

    companion object {
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
        const val EXTRA_REMINDER_TEXT = "extra_reminder_text"
        const val EXTRA_REMINDER_TIME = "extra_reminder_time"
        const val EXTRA_REMINDER_DATE = "extra_reminder_date"

        fun calculateTriggerMillis(reminder: ReminderEntity): Long {
            // Check if snoozed
            reminder.snoozedUntil?.let { snoozedIso ->
                try {
                    val snoozedDt = LocalDateTime.parse(snoozedIso, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    val millis = snoozedDt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    if (millis > System.currentTimeMillis()) return millis
                } catch (_: Exception) {}
            }

            return try {
                val date = LocalDate.parse(reminder.dateKey, DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                val time = LocalTime.parse(reminder.time, DateTimeFormatter.ofPattern("HH:mm"))
                LocalDateTime.of(date, time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            } catch (_: Exception) {
                System.currentTimeMillis()
            }
        }
    }
}
