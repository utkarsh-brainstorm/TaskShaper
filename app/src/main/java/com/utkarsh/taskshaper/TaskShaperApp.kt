package com.utkarsh.taskshaper

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.preferences.UserPreferences
import com.utkarsh.taskshaper.data.repository.AutoBackupManager
import com.utkarsh.taskshaper.data.repository.JsonBackupManager
import com.utkarsh.taskshaper.data.repository.ProductivityRepository
import com.utkarsh.taskshaper.data.repository.TaskManRepository
import com.utkarsh.taskshaper.reminder.ReminderScheduler
import com.utkarsh.taskshaper.sync.WifiSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class TaskShaperApp : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var taskManRepository: TaskManRepository
        private set

    lateinit var productivityRepository: ProductivityRepository
        private set

    lateinit var jsonBackupManager: JsonBackupManager
        private set

    lateinit var autoBackupManager: AutoBackupManager
        private set

    lateinit var userPreferences: UserPreferences
        private set

    lateinit var reminderScheduler: ReminderScheduler
        private set

    lateinit var wifiSyncManager: WifiSyncManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        try {
            database = AppDatabase.getInstance(this)
            taskManRepository = TaskManRepository(database)
            productivityRepository = ProductivityRepository(database)
            jsonBackupManager = JsonBackupManager(database)
            autoBackupManager = AutoBackupManager(this, database)
            userPreferences = UserPreferences(this)
            reminderScheduler = ReminderScheduler(this)
            wifiSyncManager = WifiSyncManager(this, database)

            // Auto-restore database synchronously if empty before any UI reads data (ensures persistence across installs/updates)
            runBlocking(Dispatchers.IO) {
                autoBackupManager.autoRestoreIfEmptySync()
            }

            createNotificationChannel()
            reminderScheduler.rescheduleAllActiveReminders()
            com.utkarsh.taskshaper.reminder.IntelligentReminderEngine.scheduleNextSmartEvaluation(this, delayMinutes = 20)
            wifiSyncManager.startLifecycleObserver()
        } catch (e: Throwable) {
            android.util.Log.e("TaskShaperApp", "Error during app initialization", e)
        }
    }

    private fun createNotificationChannel() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val notificationManager = getSystemService(NotificationManager::class.java)

                // Clean up legacy notification channel so new ringtone audio attributes take effect
                try {
                    notificationManager?.deleteNotificationChannel("taskshaper_reminders_channel")
                } catch (_: Exception) {}

                val ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()

                val remindersChannel = NotificationChannel(
                    REMINDERS_CHANNEL_ID,
                    "TaskMan Reminders & Alarms",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Timed ringtone reminders and alarms for scheduled tasks"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 500, 250, 500, 250, 500)
                    setSound(ringtoneUri, audioAttributes)
                    enableLights(true)
                    lightColor = Color.WHITE
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                }
                notificationManager?.createNotificationChannel(remindersChannel)

                // Intelligent Smart Nudges Channel
                val smartChannel = NotificationChannel(
                    com.utkarsh.taskshaper.reminder.IntelligentReminderEngine.NOTIFICATION_CHANNEL_ID,
                    "Intelligent Task Nudges",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Context-aware, non-spamming smart nudges for work (9-5), study (evenings/Sundays), and active device usage"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 200, 150, 200)
                    enableLights(true)
                }
                notificationManager?.createNotificationChannel(smartChannel)

                // P2P Wi-Fi Sync & Pairing Channel
                val syncChannel = NotificationChannel(
                    WifiSyncManager.SYNC_CHANNEL_ID,
                    "P2P Wi-Fi Sync & Pairing",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts when a nearby TaskShaper desktop/device requests pairing on Wi-Fi"
                    enableVibration(true)
                }
                notificationManager?.createNotificationChannel(syncChannel)
            }
        } catch (e: Throwable) {
            android.util.Log.e("TaskShaperApp", "Failed to create notification channel", e)
        }
    }

    companion object {
        const val REMINDERS_CHANNEL_ID = "taskshaper_reminders_ringtone_v2"

        lateinit var instance: TaskShaperApp
            private set
    }
}
