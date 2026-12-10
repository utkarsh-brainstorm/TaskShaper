package com.utkarsh.taskshaper.ui.screens.settings

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.data.local.ProductivityEntryEntity
import com.utkarsh.taskshaper.data.local.StreakEntity
import com.utkarsh.taskshaper.data.local.SyncPeerEntity
import com.utkarsh.taskshaper.data.preferences.AppThemeMode
import com.utkarsh.taskshaper.sync.DiscoveredPeer
import com.utkarsh.taskshaper.sync.SyncRuntimeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val areNotificationsEnabled: Boolean = true,
    val canScheduleExactAlarms: Boolean = true,
    val isIgnoringBatteryOptimizations: Boolean = true,
    val isIntelligentRemindersEnabled: Boolean = true,
    val isClearDataDialogOpen: Boolean = false,
    val exportedJsonString: String? = null,
    val isImportDialogOpen: Boolean = false,
    val importInputText: String = "",
    val importStatusMessage: String? = null,
    val streaks: List<StreakEntity> = emptyList(),
    val habitEntries: List<ProductivityEntryEntity> = emptyList(),
    val streakToDelete: StreakEntity? = null,
    val entryToDelete: ProductivityEntryEntity? = null,
    // P2P Wi-Fi Sync state
    val syncRuntime: SyncRuntimeState = SyncRuntimeState(),
    val pairedPeers: List<SyncPeerEntity> = emptyList(),
    val isManualPairDialogOpen: Boolean = false,
    val manualPairHost: String = "",
    val manualPairPort: String = "47822",
    val peerToUnpair: SyncPeerEntity? = null
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TaskShaperApp
    private val userPrefs = app.userPreferences
    private val backupManager = app.jsonBackupManager
    private val autoBackupManager = app.autoBackupManager
    private val prodRepo = app.productivityRepository
    private val syncDao = app.database.syncDao()
    private val syncManager = app.wifiSyncManager

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            userPrefs.themeModeFlow.collect { theme ->
                _uiState.update { it.copy(themeMode = theme) }
            }
        }
        viewModelScope.launch {
            prodRepo.getAllStreaksFlow().collect { streaks ->
                _uiState.update { it.copy(streaks = streaks) }
            }
        }
        viewModelScope.launch {
            prodRepo.getAllEntriesFlow().collect { entries ->
                _uiState.update { it.copy(habitEntries = entries) }
            }
        }
        viewModelScope.launch {
            syncDao.getAllPeersFlow().collect { peers ->
                _uiState.update { it.copy(pairedPeers = peers) }
            }
        }
        viewModelScope.launch {
            syncManager.state.collect { runtime ->
                _uiState.update { it.copy(syncRuntime = runtime) }
            }
        }
        checkPermissions()
    }

    fun checkPermissions() {
        val context = getApplication<Application>()
        val notifEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val exactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager?.canScheduleExactAlarms() ?: true
        } else {
            true
        }
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOptimized = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } else {
            true
        }
        val isIntelligentEnabled = com.utkarsh.taskshaper.reminder.IntelligentReminderEngine.isEnabled(context)
        _uiState.update {
            it.copy(
                areNotificationsEnabled = notifEnabled,
                canScheduleExactAlarms = exactAlarms,
                isIgnoringBatteryOptimizations = batteryOptimized,
                isIntelligentRemindersEnabled = isIntelligentEnabled
            )
        }
    }

    fun setIntelligentRemindersEnabled(enabled: Boolean) {
        val context = getApplication<Application>()
        com.utkarsh.taskshaper.reminder.IntelligentReminderEngine.setEnabled(context, enabled)
        _uiState.update { it.copy(isIntelligentRemindersEnabled = enabled) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            userPrefs.setThemeMode(mode)
        }
    }

    fun manualBackup(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val (success, message) = autoBackupManager.saveBackupNow()
            onResult(success, message)
        }
    }

    fun manualRestore(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val restored = autoBackupManager.autoRestoreIfEmptySync()
            if (restored) {
                onResult(true, "Data restored from persistent backup successfully!")
            } else {
                if (autoBackupManager.hasAnyData()) {
                    onResult(false, "Database already has active data. Clear data first if you want to restore.")
                } else {
                    onResult(false, "No backup file found in Downloads or storage.")
                }
            }
        }
    }

    fun openClearDataDialog() {
        _uiState.update { it.copy(isClearDataDialogOpen = true) }
    }

    fun closeClearDataDialog() {
        _uiState.update { it.copy(isClearDataDialogOpen = false) }
    }

    fun confirmClearAllData() {
        viewModelScope.launch {
            backupManager.clearAllData()
            closeClearDataDialog()
            syncManager.onLocalDataChanged()
        }
    }

    fun exportData(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = backupManager.exportUnifiedJson()
            _uiState.update { it.copy(exportedJsonString = json) }
            onReady(json)
        }
    }

    fun openImportDialog() {
        _uiState.update { it.copy(isImportDialogOpen = true, importInputText = "", importStatusMessage = null) }
    }

    fun closeImportDialog() {
        _uiState.update { it.copy(isImportDialogOpen = false) }
    }

    fun setImportInputText(text: String) {
        _uiState.update { it.copy(importInputText = text) }
    }

    fun executeImport() {
        val text = _uiState.value.importInputText.trim()
        if (text.isEmpty()) return

        viewModelScope.launch {
            val success = backupManager.importJson(text)
            if (success) {
                _uiState.update {
                    it.copy(
                        isImportDialogOpen = false,
                        importInputText = "",
                        importStatusMessage = "Data successfully imported!"
                    )
                }
                syncManager.onLocalDataChanged()
            } else {
                _uiState.update { it.copy(importStatusMessage = "Failed to parse JSON data. Please verify format.") }
            }
        }
    }

    fun clearImportMessage() {
        _uiState.update { it.copy(importStatusMessage = null) }
    }

    // Protected Deletions for Habits & Streaks
    fun requestDeleteStreak(streak: StreakEntity) {
        _uiState.update { it.copy(streakToDelete = streak) }
    }

    fun cancelDeleteStreak() {
        _uiState.update { it.copy(streakToDelete = null) }
    }

    fun confirmDeleteStreak() {
        val streak = _uiState.value.streakToDelete ?: return
        viewModelScope.launch {
            prodRepo.deleteStreak(streak.id)
            _uiState.update { it.copy(streakToDelete = null) }
            syncManager.onLocalDataChanged()
        }
    }

    fun requestDeleteHabitEntry(entry: ProductivityEntryEntity) {
        _uiState.update { it.copy(entryToDelete = entry) }
    }

    fun cancelDeleteHabitEntry() {
        _uiState.update { it.copy(entryToDelete = null) }
    }

    fun confirmDeleteHabitEntry() {
        val entry = _uiState.value.entryToDelete ?: return
        viewModelScope.launch {
            prodRepo.deleteEntry(entry)
            _uiState.update { it.copy(entryToDelete = null) }
            syncManager.onLocalDataChanged()
        }
    }

    // ── P2P Wi-Fi Sync Actions ──

    fun triggerDiscoveryAndSync() {
        syncManager.triggerManualDiscoveryAndSync()
    }

    fun connectAndPairPeer(peer: DiscoveredPeer) {
        syncManager.initiatePairing(peer.host, peer.port)
    }

    fun ignoreDiscoveredPeer(nodeId: String) {
        syncManager.ignoreDiscoveredPeer(nodeId)
    }

    fun syncWithPeerNow(peerId: String) {
        viewModelScope.launch {
            syncManager.syncWithPairedPeer(peerId)
        }
    }

    fun togglePeerAutoSync(peerId: String, enabled: Boolean) {
        viewModelScope.launch {
            syncDao.setPeerAutoSync(peerId, enabled)
        }
    }

    fun openManualPairDialog() {
        _uiState.update { it.copy(isManualPairDialogOpen = true, manualPairHost = "", manualPairPort = "47822") }
    }

    fun closeManualPairDialog() {
        _uiState.update { it.copy(isManualPairDialogOpen = false) }
    }

    fun setManualPairHost(host: String) {
        _uiState.update { it.copy(manualPairHost = host) }
    }

    fun setManualPairPort(port: String) {
        _uiState.update { it.copy(manualPairPort = port) }
    }

    fun submitManualPair() {
        val host = _uiState.value.manualPairHost.trim()
        val port = _uiState.value.manualPairPort.trim().toIntOrNull() ?: 47822
        if (host.isEmpty()) return
        closeManualPairDialog()
        syncManager.initiatePairing(host, port)
    }

    fun requestUnpairPeer(peer: SyncPeerEntity) {
        _uiState.update { it.copy(peerToUnpair = peer) }
    }

    fun cancelUnpairPeer() {
        _uiState.update { it.copy(peerToUnpair = null) }
    }

    fun confirmUnpairPeer() {
        val peer = _uiState.value.peerToUnpair ?: return
        viewModelScope.launch {
            syncManager.syncEngine.deletePeer(peer.peerId)
            _uiState.update { it.copy(peerToUnpair = null) }
        }
    }
}
