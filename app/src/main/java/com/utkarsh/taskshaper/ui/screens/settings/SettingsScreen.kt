package com.utkarsh.taskshaper.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.data.preferences.AppThemeMode
import com.utkarsh.taskshaper.domain.models.SanityLevel
import com.utkarsh.taskshaper.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        modifier = modifier
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Theme Setting
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Appearance",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ThemeOption(
                                label = "System",
                                isSelected = state.themeMode == AppThemeMode.SYSTEM,
                                onClick = { viewModel.setThemeMode(AppThemeMode.SYSTEM) },
                                modifier = Modifier.weight(1f)
                            )
                            ThemeOption(
                                label = "Light",
                                isSelected = state.themeMode == AppThemeMode.LIGHT,
                                onClick = { viewModel.setThemeMode(AppThemeMode.LIGHT) },
                                modifier = Modifier.weight(1f)
                            )
                            ThemeOption(
                                label = "Dark",
                                isSelected = state.themeMode == AppThemeMode.DARK,
                                onClick = { viewModel.setThemeMode(AppThemeMode.DARK) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Permissions Status
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Notifications & Reminders",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        PermissionRow(
                            label = "Notifications",
                            status = if (state.areNotificationsEnabled) "Allowed" else "Blocked",
                            isGranted = state.areNotificationsEnabled,
                            onFix = {
                                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                context.startActivity(intent)
                            }
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        PermissionRow(
                            label = "Exact Alarms",
                            status = if (state.canScheduleExactAlarms) "Allowed" else "Restricted",
                            isGranted = state.canScheduleExactAlarms,
                            onFix = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    context.startActivity(intent)
                                }
                            }
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        PermissionRow(
                            label = "Background Execution",
                            status = if (state.isIgnoringBatteryOptimizations) "Unrestricted" else "Restricted",
                            isGranted = state.isIgnoringBatteryOptimizations,
                            onFix = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    context.startActivity(intent)
                                }
                            }
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        PermissionRow(
                            label = "Auto-Start & App Settings",
                            status = "Configure",
                            isGranted = true,
                            onFix = {
                                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            }
                        )

                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "Intelligent Smart Nudges",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Reminds tasks at optimal times: Work during 9-5, Study in evenings & Sundays, and when opening your phone. Anti-spam protected (max 2/hour).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.isIntelligentRemindersEnabled,
                                onCheckedChange = { viewModel.setIntelligentRemindersEnabled(it) }
                            )
                        }
                    }
                }
            }

            // P2P Wi-Fi Sync (Decentralized Two-Peer SQLite Synchronization)
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Wifi,
                                    contentDescription = "P2P Sync",
                                    tint = if (state.syncRuntime.isWifiConnected) GoodGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "P2P Device Sync",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(SquircleBadge)
                                    .background(
                                        if (state.syncRuntime.isWifiConnected) GoodGreen.copy(alpha = 0.14f)
                                        else MaterialTheme.colorScheme.surface
                                    )
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = state.syncRuntime.connectionMode,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (state.syncRuntime.isWifiConnected) GoodGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = state.syncRuntime.lastStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (state.syncRuntime.localNodeId.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            val ipDisplay = if (state.syncRuntime.localIps.isNotEmpty()) {
                                "IP ${state.syncRuntime.localIps.joinToString(", ")}"
                            } else {
                                "No local IP"
                            }
                            Text(
                                text = "${state.syncRuntime.localDeviceName} • $ipDisplay • Port ${state.syncRuntime.listenPort} • ID ${state.syncRuntime.localNodeId.take(8)}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                            )
                            state.syncRuntime.lastConvergenceDigest?.let { digest ->
                                Text(
                                    text = "State Digest: ${digest.take(12)}…",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.triggerDiscoveryAndSync() },
                                enabled = !state.syncRuntime.isSyncing,
                                modifier = Modifier.weight(1f),
                                shape = SquircleMedium
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (state.syncRuntime.isSyncing) "Syncing..." else "Scan & Sync", fontSize = 13.sp)
                            }
                            OutlinedButton(
                                onClick = { viewModel.openManualPairDialog() },
                                modifier = Modifier.weight(1f),
                                shape = SquircleMedium
                            ) {
                                Text("Pair by IP", fontSize = 13.sp)
                            }
                        }

                        // Nearby Discovered Devices (Unpaired)
                        val unknownPeers = state.syncRuntime.discoveredPeers.filter { !it.isPaired }
                        if (unknownPeers.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Nearby Devices Found on Wi-Fi",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                unknownPeers.forEach { disc ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(SquircleMedium)
                                            .background(MaterialTheme.colorScheme.surface)
                                            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = disc.deviceName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "${disc.platform.uppercase()} • ${disc.host}:${disc.port}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TextButton(
                                                onClick = { viewModel.ignoreDiscoveredPeer(disc.nodeId) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                            ) {
                                                Text("Ignore", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Button(
                                                onClick = { viewModel.connectAndPairPeer(disc) },
                                                shape = SquircleSmall,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text("Connect", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Trusted Paired Devices
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "Trusted Paired Devices (${state.pairedPeers.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        if (state.pairedPeers.isEmpty()) {
                            Text(
                                text = "No paired devices yet. Connect both devices to the same Wi-Fi to discover and pair once. Unpaired devices are strictly blocked.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                state.pairedPeers.forEach { peer ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(SquircleMedium)
                                            .background(MaterialTheme.colorScheme.surface)
                                            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = peer.peerName,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                val endpoint = peer.lastHost?.let { "$it:${peer.lastPort}" } ?: "Endpoint pending"
                                                Text(
                                                    text = "${peer.platform.uppercase()} • $endpoint",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(
                                                    onClick = { viewModel.syncWithPeerNow(peer.peerId) },
                                                    enabled = state.syncRuntime.isWifiConnected && !state.syncRuntime.isSyncing,
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Refresh,
                                                        contentDescription = "Sync now",
                                                        tint = GoodGreen,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { viewModel.requestUnpairPeer(peer) },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.LinkOff,
                                                        contentDescription = "Unpair device",
                                                        tint = BadRed.copy(alpha = 0.85f),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Auto-sync on Wi-Fi",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Switch(
                                                checked = peer.autoSyncEnabled,
                                                onCheckedChange = { viewModel.togglePeerAutoSync(peer.peerId, it) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Data Management
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Data & Storage",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Local SQLite database: taskshaper.db. Privacy-first, 100% offline storage. Persistent auto-backups are maintained across app updates in Download/TaskShaper_Persistent_Backup.json.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    viewModel.manualBackup { success, message ->
                                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = SquircleMedium
                            ) {
                                Text("Backup Now")
                            }

                            OutlinedButton(
                                onClick = {
                                    viewModel.manualRestore { success, message ->
                                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = SquircleMedium
                            ) {
                                Text("Restore Backup")
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.exportData { json ->
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("TaskShaper Backup", json))
                                        Toast.makeText(context, "Exported JSON copied to clipboard!", Toast.LENGTH_LONG).show()

                                        // Share intent
                                        val sendIntent = Intent().apply {
                                            action = Intent.ACTION_SEND
                                            putExtra(Intent.EXTRA_TEXT, json)
                                            type = "application/json"
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Export TaskShaper Data"))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = SquircleMedium
                            ) {
                                Text("Export JSON")
                            }

                            OutlinedButton(
                                onClick = { viewModel.openImportDialog() },
                                modifier = Modifier.weight(1f),
                                shape = SquircleMedium
                            ) {
                                Text("Import JSON")
                            }
                        }
                    }
                }
            }

            // Manage Habits & Streaks (Protected from main screens)
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Manage Habits & Streaks",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Box(
                                modifier = Modifier
                                    .clip(SquircleBadge)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "Protected",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "To protect your ongoing momentum, streaks and habit logs cannot be deleted from the main screens. Manage or remove them safely here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        // Streaks Sub-section
                        Text(
                            text = "Habit Streaks (${state.streaks.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        if (state.streaks.isEmpty()) {
                            Text(
                                text = "No habit streaks created yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.streaks.forEach { streak ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(SquircleMedium)
                                            .background(MaterialTheme.colorScheme.surface)
                                            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = streak.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "Impact Score: ${streak.score}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.requestDeleteStreak(streak) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete streak",
                                                tint = BadRed.copy(alpha = 0.8f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Habit Entries Sub-section
                        Text(
                            text = "Logged Habit Entries (${state.habitEntries.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        if (state.habitEntries.isEmpty()) {
                            Text(
                                text = "No logged habits recorded yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.habitEntries.take(15).forEach { entry ->
                                    val sanity = SanityLevel.fromValue(entry.sanity)
                                    val sanityColor = when (sanity) {
                                        SanityLevel.GOOD -> GoodGreen
                                        SanityLevel.BAD -> BadRed
                                        SanityLevel.NEUTRAL -> NeutralOrange
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(SquircleMedium)
                                            .background(MaterialTheme.colorScheme.surface)
                                            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = entry.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = entry.dateKey,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = "${sanity.emoji} ${sanity.label} (★${entry.score})",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = sanityColor
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { viewModel.requestDeleteHabitEntry(entry) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete habit entry",
                                                tint = BadRed.copy(alpha = 0.8f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                                if (state.habitEntries.size > 15) {
                                    Text(
                                        text = "+ ${state.habitEntries.size - 15} older entries stored",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Danger Zone
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Danger Zone",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = BadRed
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Permanently deletes all tasks, reminders, streaks, and habit logs. Cannot be undone.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { viewModel.openClearDataDialog() },
                            colors = ButtonDefaults.buttonColors(containerColor = BadRed, contentColor = Color.White),
                            shape = SquircleMedium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Clear All Data", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // About & Credits
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = SquircleCard
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "About TaskShaper",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        AboutRow("App Version", "1.2.2 (API 26–34)")
                        AboutRow("Package ID", "com.utkarsh.taskshaper")
                        AboutRow("Architecture", "Kotlin • Compose • Room v3 • P2P ChaCha20 Sync")
                        AboutRow("Origin", "HabitShaper + TaskMan GNOME Extensions")
                        AboutRow("Design", "Continuous Apple Squircle Curves • Neutral Themes")
                        AboutRow("Author", "Utkarsh Yadav")
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // Confirmation Dialog for Clear All Data
    if (state.isClearDataDialogOpen) {
        AlertDialog(
            onDismissRequest = { viewModel.closeClearDataDialog() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Clear All Tasks & Habits?") },
            text = {
                Text("Permanently deletes all tasks, reminders, streaks, and productivity logs. This action cannot be undone.")
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmClearAllData() },
                    shape = SquircleMedium,
                    colors = ButtonDefaults.buttonColors(containerColor = BadRed, contentColor = Color.White)
                ) {
                    Text("Delete Everything")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeClearDataDialog() }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Import JSON Dialog
    if (state.isImportDialogOpen) {
        AlertDialog(
            onDismissRequest = { viewModel.closeImportDialog() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Import JSON Data") },
            text = {
                Column {
                    Text(
                        text = "Paste TaskMan or HabitShaper data.json content here:",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.importInputText,
                        onValueChange = { viewModel.setImportInputText(it) },
                        placeholder = { Text("{\"2026-03-23\": [...]}") },
                        shape = SquircleMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        maxLines = 8
                    )
                    state.importStatusMessage?.let { msg ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            color = BadRed
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.executeImport() },
                    enabled = state.importInputText.trim().isNotEmpty(),
                    shape = SquircleMedium
                ) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeImportDialog() }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete Streak Confirmation Dialog
    state.streakToDelete?.let { streak ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelDeleteStreak() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Delete Habit Streak?") },
            text = {
                Text("Are you sure you want to permanently delete \"${streak.name}\"? All history for this streak will be removed.")
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDeleteStreak() },
                    shape = SquircleMedium,
                    colors = ButtonDefaults.buttonColors(containerColor = BadRed, contentColor = Color.White)
                ) {
                    Text("Delete Streak")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelDeleteStreak() }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete Habit Entry Confirmation Dialog
    state.entryToDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelDeleteHabitEntry() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Delete Logged Habit?") },
            text = {
                Text("Are you sure you want to permanently delete \"${entry.title}\" logged on ${entry.dateKey}? Your daily productivity score will be recalculated.")
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDeleteHabitEntry() },
                    shape = SquircleMedium,
                    colors = ButtonDefaults.buttonColors(containerColor = BadRed, contentColor = Color.White)
                ) {
                    Text("Delete Entry")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelDeleteHabitEntry() }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Manual Pair by IP Dialog
    if (state.isManualPairDialogOpen) {
        AlertDialog(
            onDismissRequest = { viewModel.closeManualPairDialog() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Pair Device by IP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter the local Wi-Fi IP address and port shown on your GNOME desktop TaskShaper extension:",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = state.manualPairHost,
                        onValueChange = { viewModel.setManualPairHost(it) },
                        label = { Text("IP Address") },
                        placeholder = { Text("192.168.1.42") },
                        singleLine = true,
                        shape = SquircleMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.manualPairPort,
                        onValueChange = { viewModel.setManualPairPort(it) },
                        label = { Text("TCP Port") },
                        placeholder = { Text("47822") },
                        singleLine = true,
                        shape = SquircleMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.submitManualPair() },
                    enabled = state.manualPairHost.trim().isNotEmpty(),
                    shape = SquircleMedium
                ) {
                    Text("Connect & Pair")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeManualPairDialog() }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Unpair Confirmation Dialog
    state.peerToUnpair?.let { peer ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelUnpairPeer() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Unpair \"${peer.peerName}\"?") },
            text = {
                Text("This device will no longer be authorized to connect or sync automatically with TaskShaper. Your local data remains intact.")
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmUnpairPeer() },
                    shape = SquircleMedium,
                    colors = ButtonDefaults.buttonColors(containerColor = BadRed, contentColor = Color.White)
                ) {
                    Text("Unpair")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelUnpairPeer() }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ThemeOption(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (isSelected) MaterialTheme.colorScheme.surface else Color.Transparent
    val textCol = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier
            .clip(SquircleMedium)
            .background(bg)
            .then(
                if (isSelected) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                else Modifier
            )
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = textCol
        )
    }
}

@Composable
private fun PermissionRow(
    label: String,
    status: String,
    isGranted: Boolean,
    onFix: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(text = label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text = status,
                fontSize = 12.sp,
                color = if (isGranted) GoodGreen else BadRed,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (!isGranted) {
            OutlinedButton(
                onClick = onFix,
                shape = SquircleSmall,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("Enable", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
    }
}
