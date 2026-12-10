package com.utkarsh.taskshaper.ui.screens.today

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.data.local.ProductivityEntryEntity
import com.utkarsh.taskshaper.data.local.ReminderEntity
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.domain.models.DayProductivity
import com.utkarsh.taskshaper.domain.models.DayTaskStatus
import com.utkarsh.taskshaper.domain.models.SanityLevel
import com.utkarsh.taskshaper.domain.models.StreakInfo
import com.utkarsh.taskshaper.domain.models.TaskCategory
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class EntryMode {
    TASK, REMINDER
}

enum class ProductivityInputStep {
    STEP_TITLE,
    STEP_SANITY,
    STEP_SCORE
}

data class TodayUiState(
    val selectedDateKey: String = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
    val todayKey: String = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
    val isPastDate: Boolean = false,
    val isToday: Boolean = true,
    val sevenDayProductivity: List<DayProductivity> = emptyList(),
    val sevenDayTaskStatus: List<DayTaskStatus> = emptyList(),
    val dayProductivity: DayProductivity? = null,
    val tasks: List<TaskEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
    val productivityEntries: List<ProductivityEntryEntity> = emptyList(),
    val streaks: List<StreakInfo> = emptyList(),
    // Active Tab in Today Screen: 0 = Tasks & Reminders (TaskMan), 1 = Habits & Productivity (HabitShaper)
    val activeSectionIndex: Int = 0,
    // TaskMan quick input state
    val entryMode: EntryMode = EntryMode.TASK,
    val taskInputText: String = "",
    val customTimeText: String = "",
    val selectedTaskCategory: TaskCategory = TaskCategory.GENERAL,
    // Future Task Calendar Dialog state
    val isFutureTaskCalendarOpen: Boolean = false,
    val futureTaskSelectedDateKey: String = LocalDate.now().plusDays(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
    val futureTaskInputText: String = "",
    val futureTaskCategory: TaskCategory = TaskCategory.GENERAL,
    val futureTaskSuccessMessage: String? = null,
    // HabitShaper 3-step input state
    val prodStep: ProductivityInputStep = ProductivityInputStep.STEP_TITLE,
    val prodTitle: String = "",
    val prodSanity: SanityLevel? = null,
    val prodScore: Int = 0,
    // Streak dialog
    val isAddStreakDialogOpen: Boolean = false,
    val newStreakName: String = "",
    val newStreakScore: String = "3"
)

class TodayViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TaskShaperApp
    private val taskRepo = app.taskManRepository
    private val prodRepo = app.productivityRepository
    private val reminderScheduler = app.reminderScheduler
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private val _uiState = MutableStateFlow(TodayUiState())
    val uiState: StateFlow<TodayUiState> = _uiState.asStateFlow()

    init {
        observeSevenDays()
        observeSevenDaysTasks()
        selectDate(_uiState.value.todayKey)
    }

    private fun observeSevenDaysTasks() {
        viewModelScope.launch {
            taskRepo.getLast7DaysTaskStatusFlow().collect { days ->
                _uiState.update { it.copy(sevenDayTaskStatus = days) }
            }
        }
    }

    private fun observeSevenDays() {
        viewModelScope.launch {
            prodRepo.getLast7DaysProductivityFlow().collect { days ->
                _uiState.update { it.copy(sevenDayProductivity = days) }
                // Also update current day's productivity
                val current = prodRepo.getDayProductivity(_uiState.value.selectedDateKey)
                _uiState.update { it.copy(dayProductivity = current) }
            }
        }
    }

    fun selectDate(dateKey: String) {
        val today = LocalDate.now().format(dateFormatter)
        val isPast = dateKey < today
        val isToday = dateKey == today

        _uiState.update {
            it.copy(
                selectedDateKey = dateKey,
                isPastDate = isPast,
                isToday = isToday
            )
        }

        viewModelScope.launch {
            // Observe tasks
            taskRepo.getTasksForDateFlow(dateKey).collect { tasks ->
                _uiState.update { it.copy(tasks = tasks) }
            }
        }

        viewModelScope.launch {
            // Observe reminders
            taskRepo.getRemindersForDateFlow(dateKey).collect { reminders ->
                _uiState.update { it.copy(reminders = reminders) }
            }
        }

        viewModelScope.launch {
            // Observe productivity entries
            prodRepo.getEntriesForDateFlow(dateKey).collect { entries ->
                _uiState.update { it.copy(productivityEntries = entries) }
                refreshProductivityAndStreaks()
            }
        }

        viewModelScope.launch {
            // Observe streaks
            prodRepo.getAllStreaksFlow().collect {
                refreshProductivityAndStreaks()
            }
        }
    }

    private suspend fun refreshProductivityAndStreaks() {
        val dateKey = _uiState.value.selectedDateKey
        val streaks = prodRepo.getStreaksInfoForDate(dateKey)
        val dayProd = prodRepo.getDayProductivity(dateKey)
        _uiState.update {
            it.copy(
                streaks = streaks,
                dayProductivity = dayProd
            )
        }
    }

    fun setActiveSection(index: Int) {
        _uiState.update { it.copy(activeSectionIndex = index) }
    }

    // ── TaskMan Actions ──

    fun setEntryMode(mode: EntryMode) {
        _uiState.update { it.copy(entryMode = mode) }
    }

    fun setTaskInputText(text: String) {
        _uiState.update { it.copy(taskInputText = text) }
    }

    fun setCustomTimeText(text: String) {
        _uiState.update { it.copy(customTimeText = text) }
    }

    fun setSelectedTaskCategory(category: TaskCategory) {
        _uiState.update { it.copy(selectedTaskCategory = category) }
    }

    fun addTask() {
        val state = _uiState.value
        val text = state.taskInputText.trim()
        if (text.isEmpty() || state.isPastDate) return

        viewModelScope.launch {
            taskRepo.addTask(state.selectedDateKey, text, state.selectedTaskCategory.id)
            _uiState.update { it.copy(taskInputText = "") }
            notifyDataChanged()
        }
    }

    fun toggleTask(task: TaskEntity) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            taskRepo.toggleTask(task)
            notifyDataChanged()
        }
    }

    fun deleteTask(task: TaskEntity) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            taskRepo.deleteTask(task)
            notifyDataChanged()
        }
    }

    // ── Future Task Calendar Actions (Opened from Main Landing Day Badge) ──

    fun openFutureTaskCalendar(initialDateKey: String? = null) {
        val defaultDate = initialDateKey ?: LocalDate.now().plusDays(1).format(dateFormatter)
        _uiState.update {
            it.copy(
                isFutureTaskCalendarOpen = true,
                futureTaskSelectedDateKey = defaultDate,
                futureTaskInputText = "",
                futureTaskCategory = TaskCategory.GENERAL,
                futureTaskSuccessMessage = null
            )
        }
    }

    fun closeFutureTaskCalendar() {
        _uiState.update {
            it.copy(
                isFutureTaskCalendarOpen = false,
                futureTaskSuccessMessage = null
            )
        }
    }

    fun setFutureTaskSelectedDate(dateKey: String) {
        _uiState.update {
            it.copy(
                futureTaskSelectedDateKey = dateKey,
                futureTaskSuccessMessage = null
            )
        }
    }

    fun setFutureTaskInputText(text: String) {
        _uiState.update { it.copy(futureTaskInputText = text) }
    }

    fun setFutureTaskCategory(category: TaskCategory) {
        _uiState.update { it.copy(futureTaskCategory = category) }
    }

    fun addFutureTask() {
        val state = _uiState.value
        val text = state.futureTaskInputText.trim()
        if (text.isEmpty()) return

        viewModelScope.launch {
            taskRepo.addTask(state.futureTaskSelectedDateKey, text, state.futureTaskCategory.id)
            val parsedDate = try {
                LocalDate.parse(state.futureTaskSelectedDateKey, dateFormatter)
            } catch (_: Exception) {
                LocalDate.now()
            }
            val formattedDate = parsedDate.format(DateTimeFormatter.ofPattern("MMM dd"))
            _uiState.update {
                it.copy(
                    futureTaskInputText = "",
                    futureTaskSuccessMessage = "✓ Task assigned to $formattedDate"
                )
            }
            notifyDataChanged()
        }
    }

    fun clearFutureTaskSuccessMessage() {
        _uiState.update { it.copy(futureTaskSuccessMessage = null) }
    }

    fun addReminderRelative(minutes: Int) {
        val state = _uiState.value
        val text = state.taskInputText.trim()
        if (text.isEmpty() || state.isPastDate) return

        val targetDateTime = LocalDateTime.now().plusMinutes(minutes.toLong())
        val timeStr = targetDateTime.format(DateTimeFormatter.ofPattern("HH:mm"))
        val scheduledMillis = targetDateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        viewModelScope.launch {
            val rem = taskRepo.addReminder(state.selectedDateKey, text, timeStr, scheduledMillis)
            if (rem != null) {
                reminderScheduler.scheduleReminder(rem)
            }
            _uiState.update { it.copy(taskInputText = "", entryMode = EntryMode.TASK) }
            notifyDataChanged()
        }
    }

    fun addReminderExact(timeStr: String) {
        val state = _uiState.value
        val text = state.taskInputText.trim()
        if (text.isEmpty() || state.isPastDate) return

        try {
            val date = LocalDate.parse(state.selectedDateKey, dateFormatter)
            val time = LocalTime.parse(timeStr, DateTimeFormatter.ofPattern("HH:mm"))
            val dt = LocalDateTime.of(date, time)
            val scheduledMillis = dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

            viewModelScope.launch {
                val rem = taskRepo.addReminder(state.selectedDateKey, text, timeStr, scheduledMillis)
                if (rem != null) {
                    reminderScheduler.scheduleReminder(rem)
                }
                _uiState.update { it.copy(taskInputText = "", customTimeText = "", entryMode = EntryMode.TASK) }
                notifyDataChanged()
            }
        } catch (_: Exception) {}
    }

    fun dismissReminder(reminder: ReminderEntity) {
        viewModelScope.launch {
            taskRepo.dismissReminder(reminder.id)
            reminderScheduler.cancelReminder(reminder.id)
            notifyDataChanged()
        }
    }

    // ── HabitShaper Productivity Logging Actions (3 Steps) ──

    fun setProdTitle(title: String) {
        _uiState.update { it.copy(prodTitle = title) }
    }

    fun proceedToSanityStep() {
        val title = _uiState.value.prodTitle.trim()
        if (title.isNotEmpty()) {
            _uiState.update { it.copy(prodStep = ProductivityInputStep.STEP_SANITY) }
        }
    }

    fun selectSanityAndProceed(sanity: SanityLevel) {
        _uiState.update {
            it.copy(
                prodSanity = sanity,
                prodStep = ProductivityInputStep.STEP_SCORE
            )
        }
    }

    fun selectScoreAndFinish(score: Int) {
        val state = _uiState.value
        val title = state.prodTitle.trim()
        val sanity = state.prodSanity ?: SanityLevel.GOOD

        viewModelScope.launch {
            prodRepo.addEntry(state.selectedDateKey, title, sanity.value, score)
            _uiState.update {
                it.copy(
                    prodStep = ProductivityInputStep.STEP_TITLE,
                    prodTitle = "",
                    prodSanity = null,
                    prodScore = 0
                )
            }
            refreshProductivityAndStreaks()
            notifyDataChanged()
        }
    }

    fun cancelProductivityInput() {
        _uiState.update {
            it.copy(
                prodStep = ProductivityInputStep.STEP_TITLE,
                prodTitle = "",
                prodSanity = null,
                prodScore = 0
            )
        }
    }

    fun deleteProductivityEntry(entry: ProductivityEntryEntity) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            prodRepo.deleteEntry(entry)
            refreshProductivityAndStreaks()
            notifyDataChanged()
        }
    }

    // ── Streak Actions ──

    fun toggleStreak(streak: StreakInfo) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            prodRepo.toggleStreak(streak.id, _uiState.value.selectedDateKey)
            refreshProductivityAndStreaks()
            notifyDataChanged()
        }
    }

    fun openAddStreakDialog() {
        _uiState.update {
            it.copy(
                isAddStreakDialogOpen = true,
                newStreakName = "",
                newStreakScore = "3"
            )
        }
    }

    fun closeAddStreakDialog() {
        _uiState.update { it.copy(isAddStreakDialogOpen = false) }
    }

    fun setNewStreakName(name: String) {
        _uiState.update { it.copy(newStreakName = name) }
    }

    fun setNewStreakScore(score: String) {
        _uiState.update { it.copy(newStreakScore = score) }
    }

    fun saveNewStreak() {
        val state = _uiState.value
        val name = state.newStreakName.trim()
        val score = state.newStreakScore.toIntOrNull() ?: 3
        if (name.isNotEmpty() && !state.isPastDate) {
            viewModelScope.launch {
                prodRepo.addStreak(name, score)
                closeAddStreakDialog()
                refreshProductivityAndStreaks()
                notifyDataChanged()
            }
        }
    }

    fun deleteStreak(streakId: Long) {
        if (_uiState.value.isPastDate) return
        viewModelScope.launch {
            prodRepo.deleteStreak(streakId)
            refreshProductivityAndStreaks()
            notifyDataChanged()
        }
    }

    private fun notifyDataChanged() {
        try {
            app.autoBackupManager.triggerAutoBackup()
            app.wifiSyncManager.onLocalDataChanged()
        } catch (_: Throwable) {}
    }
}
