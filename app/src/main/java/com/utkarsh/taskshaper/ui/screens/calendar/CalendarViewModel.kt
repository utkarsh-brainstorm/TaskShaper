package com.utkarsh.taskshaper.ui.screens.calendar

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.data.local.ProductivityEntryEntity
import com.utkarsh.taskshaper.data.local.ReminderEntity
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.data.preferences.CalendarDisplayMode
import com.utkarsh.taskshaper.domain.calculations.HeatMapCalculator
import com.utkarsh.taskshaper.domain.models.DayProductivity
import com.utkarsh.taskshaper.domain.models.HeatMapColor
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

data class CalendarUiState(
    val currentYearMonth: YearMonth = YearMonth.now(),
    val selectedDateKey: String = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
    val todayKey: String = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
    val isPastDate: Boolean = false,
    val isToday: Boolean = true,
    val calendarMode: CalendarDisplayMode = CalendarDisplayMode.HEATMAP,
    val heatMapData: Map<String, HeatMapColor> = emptyMap(),
    val productivityData: Map<String, DayProductivity> = emptyMap(),
    val selectedTasks: List<TaskEntity> = emptyList(),
    val selectedReminders: List<ReminderEntity> = emptyList(),
    val selectedEntries: List<ProductivityEntryEntity> = emptyList(),
    val dayProductivity: DayProductivity? = null,
    val newTaskText: String = "",
    val selectedCategory: com.utkarsh.taskshaper.domain.models.TaskCategory = com.utkarsh.taskshaper.domain.models.TaskCategory.GENERAL
)

class CalendarViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TaskShaperApp
    private val taskRepo = app.taskManRepository
    private val prodRepo = app.productivityRepository
    private val userPrefs = app.userPreferences
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private val _uiState = MutableStateFlow(CalendarUiState())
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    init {
        // Observe calendar display mode
        viewModelScope.launch {
            userPrefs.calendarModeFlow.collect { mode ->
                _uiState.update { it.copy(calendarMode = mode) }
            }
        }

        // Observe all tasks and entries to update month heat maps
        viewModelScope.launch {
            taskRepo.getAllTasksFlow().collect {
                refreshMonthData()
            }
        }
        viewModelScope.launch {
            prodRepo.getAllEntriesFlow().collect {
                refreshMonthData()
            }
        }
        viewModelScope.launch {
            prodRepo.getAllStreaksFlow().collect {
                refreshMonthData()
            }
        }

        selectDate(_uiState.value.todayKey)
    }

    fun selectDate(dateKey: String) {
        val today = LocalDate.now().format(dateFormatter)
        _uiState.update {
            it.copy(
                selectedDateKey = dateKey,
                isPastDate = dateKey < today,
                isToday = dateKey == today
            )
        }

        viewModelScope.launch {
            taskRepo.getTasksForDateFlow(dateKey).collect { tasks ->
                _uiState.update { it.copy(selectedTasks = tasks) }
            }
        }
        viewModelScope.launch {
            taskRepo.getRemindersForDateFlow(dateKey).collect { reminders ->
                _uiState.update { it.copy(selectedReminders = reminders) }
            }
        }
        viewModelScope.launch {
            prodRepo.getEntriesForDateFlow(dateKey).collect { entries ->
                _uiState.update { it.copy(selectedEntries = entries) }
                val prod = prodRepo.getDayProductivity(dateKey)
                _uiState.update { it.copy(dayProductivity = prod) }
            }
        }
    }

    fun previousMonth() {
        _uiState.update { it.copy(currentYearMonth = it.currentYearMonth.minusMonths(1)) }
        refreshMonthData()
    }

    fun nextMonth() {
        _uiState.update { it.copy(currentYearMonth = it.currentYearMonth.plusMonths(1)) }
        refreshMonthData()
    }

    fun setCalendarMode(mode: CalendarDisplayMode) {
        viewModelScope.launch {
            userPrefs.setCalendarMode(mode)
        }
    }

    fun setNewTaskText(text: String) {
        _uiState.update { it.copy(newTaskText = text) }
    }

    fun setSelectedCategory(category: com.utkarsh.taskshaper.domain.models.TaskCategory) {
        _uiState.update { it.copy(selectedCategory = category) }
    }

    fun addTask() {
        val text = _uiState.value.newTaskText.trim()
        val dateKey = _uiState.value.selectedDateKey
        if (text.isEmpty() || _uiState.value.isPastDate) return

        viewModelScope.launch {
            taskRepo.addTask(dateKey, text, _uiState.value.selectedCategory.id)
            _uiState.update { it.copy(newTaskText = "") }
            refreshMonthData()
            notifyDataChanged()
        }
    }

    fun toggleTask(task: TaskEntity) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            taskRepo.toggleTask(task)
            refreshMonthData()
            notifyDataChanged()
        }
    }

    fun deleteTask(task: TaskEntity) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            taskRepo.deleteTask(task)
            refreshMonthData()
            notifyDataChanged()
        }
    }

    fun dismissReminder(reminder: ReminderEntity) {
        viewModelScope.launch {
            taskRepo.dismissReminder(reminder.id)
            app.reminderScheduler.cancelReminder(reminder.id)
            notifyDataChanged()
        }
    }

    private fun notifyDataChanged() {
        try {
            app.autoBackupManager.triggerAutoBackup()
            app.wifiSyncManager.onLocalDataChanged()
        } catch (_: Throwable) {}
    }

    private fun refreshMonthData() {
        viewModelScope.launch {
            val ym = _uiState.value.currentYearMonth
            val daysInMonth = ym.lengthOfMonth()

            val newHeatMap = mutableMapOf<String, HeatMapColor>()
            val newProductivity = mutableMapOf<String, DayProductivity>()

            for (d in 1..daysInMonth) {
                val key = ym.atDay(d).format(dateFormatter)

                // Heat map calculation
                val tasks = taskRepo.getTasksForDate(key)
                val total = tasks.size
                val done = tasks.count { it.isDone }
                newHeatMap[key] = HeatMapCalculator.calculateDayHeatMap(total, done)

                // Productivity calculation
                newProductivity[key] = prodRepo.getDayProductivity(key)
            }

            _uiState.update {
                it.copy(
                    heatMapData = newHeatMap,
                    productivityData = newProductivity
                )
            }
        }
    }
}
