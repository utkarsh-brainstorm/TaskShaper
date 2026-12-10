package com.utkarsh.taskshaper

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.utkarsh.taskshaper.data.preferences.AppThemeMode
import com.utkarsh.taskshaper.ui.navigation.MainAppContainer
import com.utkarsh.taskshaper.ui.theme.TaskShaperTheme

class MainActivity : ComponentActivity() {

    private var hasRequestedPermission = false

    private val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            Log.d("MainActivity", "Notification permission result: $isGranted")
            checkAndRequestBatteryOptimization()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Only prompt for permissions once upon fresh application launch
        if (savedInstanceState == null) {
            askNotificationPermission()
        }

        setContent {
            val app = (applicationContext as? TaskShaperApp) ?: TaskShaperApp.instance
            val userPrefs = app.userPreferences
            val themeMode by userPrefs.themeModeFlow.collectAsState(initial = AppThemeMode.SYSTEM)

            TaskShaperTheme(themeMode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainAppContainer()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            (applicationContext as? TaskShaperApp)?.wifiSyncManager?.refreshNetworkState()
        } catch (_: Throwable) {}
    }

    override fun onPause() {
        super.onPause()
        try {
            (applicationContext as? TaskShaperApp)?.autoBackupManager?.triggerAutoBackup()
        } catch (_: Throwable) {}
    }

    override fun onStop() {
        super.onStop()
        try {
            (applicationContext as? TaskShaperApp)?.autoBackupManager?.triggerAutoBackup()
        } catch (_: Throwable) {}
    }

    private fun askNotificationPermission() {
        if (hasRequestedPermission) return
        hasRequestedPermission = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    checkAndRequestBatteryOptimization()
                }
            } catch (e: Throwable) {
                Log.e("MainActivity", "Error requesting notification permission", e)
            }
        } else {
            checkAndRequestBatteryOptimization()
        }
    }

    private fun checkAndRequestBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(packageName)) {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
            } catch (e: Throwable) {
                Log.w("MainActivity", "Error requesting battery optimization exemption", e)
            }
        }
    }
}
