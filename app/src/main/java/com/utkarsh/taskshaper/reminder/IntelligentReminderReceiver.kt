package com.utkarsh.taskshaper.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log

class IntelligentReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.d("IntelligentReceiver", "Received action: $action")

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "taskshaper:IntelligentReminderWakeLock"
        )
        wakeLock?.acquire(5_000L) // 5s wake lock to process smart check

        try {
            when (action) {
                Intent.ACTION_USER_PRESENT -> {
                    // User just unlocked device
                    IntelligentReminderEngine.onUserPresent(context)
                }
                IntelligentReminderEngine.ACTION_SMART_EVALUATE -> {
                    // Periodic smart evaluation
                    IntelligentReminderEngine.onPeriodicCheck(context)
                }
            }
        } finally {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            } catch (_: Exception) {}
        }
    }
}
