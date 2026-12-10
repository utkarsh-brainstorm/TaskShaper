package com.utkarsh.taskshaper.ui.screens.insights

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.domain.models.DayProductivity
import com.utkarsh.taskshaper.domain.models.StreakInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class InsightsUiState(
    val average7DayScore: Float = 0f,
    val average30DayScore: Float = 0f,
    val totalTasksLogged: Int = 0,
    val completedTasksCount: Int = 0,
    val pendingTasksCount: Int = 0,
    val goodSanityCount: Int = 0,
    val badSanityCount: Int = 0,
    val neutralSanityCount: Int = 0,
    val streaks: List<StreakInfo> = emptyList(),
    val recentDaysProductivity: List<DayProductivity> = emptyList()
)

class InsightsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TaskShaperApp
    private val taskRepo = app.taskManRepository
    private val prodRepo = app.productivityRepository
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private val _uiState = MutableStateFlow(InsightsUiState())
    val uiState: StateFlow<InsightsUiState> = _uiState.asStateFlow()

    init {
        loadInsights()
    }

    fun loadInsights() {
        viewModelScope.launch {
            val allTasks = taskRepo.getAllTasksFlow()
            val allEntries = prodRepo.getAllEntriesFlow()

            val today = LocalDate.now()
            val todayStr = today.format(dateFormatter)

            val recent30 = mutableListOf<DayProductivity>()
            for (i in 0 until 30) {
                val d = today.minusDays(i.toLong()).format(dateFormatter)
                recent30.add(prodRepo.getDayProductivity(d))
            }

            val recent7 = recent30.take(7)
            val avg7 = if (recent7.isNotEmpty()) recent7.map { it.metric }.average().toFloat() else 0f
            val avg30 = if (recent30.isNotEmpty()) recent30.map { it.metric }.average().toFloat() else 0f

            val entries = prodRepo.getEntriesForDate(todayStr)
            val allProdEntries = app.database.productivityEntryDao().getAllEntries()
            val good = allProdEntries.count { it.sanity == 1 }
            val bad = allProdEntries.count { it.sanity == 2 }
            val neutral = allProdEntries.count { it.sanity == 3 }

            val tasks = app.database.taskDao().getAllTasks()
            val done = tasks.count { it.isDone }
            val pending = tasks.count { !it.isDone }

            val streaks = prodRepo.getStreaksInfoForDate(todayStr)

            _uiState.update {
                it.copy(
                    average7DayScore = avg7,
                    average30DayScore = avg30,
                    totalTasksLogged = tasks.size,
                    completedTasksCount = done,
                    pendingTasksCount = pending,
                    goodSanityCount = good,
                    badSanityCount = bad,
                    neutralSanityCount = neutral,
                    streaks = streaks,
                    recentDaysProductivity = recent7
                )
            }
        }
    }
}
