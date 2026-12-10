package com.utkarsh.taskshaper.ui.screens.calendar

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.data.preferences.CalendarDisplayMode
import com.utkarsh.taskshaper.domain.calculations.ProductivityCalculator
import com.utkarsh.taskshaper.ui.components.*
import com.utkarsh.taskshaper.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    var taskPendingDeletion by remember { mutableStateOf<TaskEntity?>(null) }

    val selectedDate = try {
        LocalDate.parse(state.selectedDateKey, dateFormatter)
    } catch (_: Exception) {
        LocalDate.now()
    }
    val dateHeaderStr = "${selectedDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())}, ${selectedDate.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${selectedDate.dayOfMonth}, ${selectedDate.year}"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Calendar",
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Mode Selector
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SquircleMedium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                        .padding(4.dp)
                ) {
                    ModeButton(
                        title = "📊 Task Heat Map",
                        subtitle = "TaskMan",
                        isSelected = state.calendarMode == CalendarDisplayMode.HEATMAP,
                        onClick = { viewModel.setCalendarMode(CalendarDisplayMode.HEATMAP) },
                        modifier = Modifier.weight(1f)
                    )
                    ModeButton(
                        title = "⭐ Productivity",
                        subtitle = "HabitShaper",
                        isSelected = state.calendarMode == CalendarDisplayMode.PRODUCTIVITY,
                        onClick = { viewModel.setCalendarMode(CalendarDisplayMode.PRODUCTIVITY) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Legend Bar
            item {
                CalendarLegend(mode = state.calendarMode)
            }

            // Calendar View
            item {
                UnifiedCalendarView(
                    yearMonth = state.currentYearMonth,
                    selectedDateKey = state.selectedDateKey,
                    mode = state.calendarMode,
                    heatMapData = state.heatMapData,
                    productivityData = state.productivityData,
                    onDateSelected = { viewModel.selectDate(it) },
                    onPreviousMonth = { viewModel.previousMonth() },
                    onNextMonth = { viewModel.nextMonth() }
                )
            }

            // Selected Date Details Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = dateHeaderStr,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (state.isPastDate) {
                            Text(
                                text = "🔒 Past day — read only",
                                fontSize = 12.sp,
                                color = BadRed,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // Score / completion metric
                    val prod = state.dayProductivity
                    if (prod != null && (prod.tasksCount > 0 || prod.streaksCount > 0)) {
                        val col = ProductivityCalculator.metricToSoftColor(prod.metric)
                        Box(
                            modifier = Modifier
                                .clip(SquircleBadge)
                                .background(col.copy(alpha = 0.2f))
                                .border(1.dp, col, SquircleBadge)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Score: ${prod.formattedMetric}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = col
                            )
                        }
                    }
                }
            }

            // Task Input (only if current or future day)
            if (!state.isPastDate) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = state.newTaskText,
                            onValueChange = { viewModel.setNewTaskText(it) },
                            placeholder = {
                                Text(
                                    "Add task for selected date…",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = SquircleMedium,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { viewModel.addTask() })
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { viewModel.addTask() },
                            enabled = state.newTaskText.trim().isNotEmpty(),
                            shape = SquircleMedium,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text("Add")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    com.utkarsh.taskshaper.ui.components.TaskCategoryChipRow(
                        selectedCategory = state.selectedCategory,
                        onCategorySelected = { viewModel.setSelectedCategory(it) }
                    )
                }
            }

            // Tasks List for Date
            if (state.selectedTasks.isEmpty() && state.selectedReminders.isEmpty() && state.selectedEntries.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SquircleCard)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (state.isPastDate) "No tasks recorded for this day." else "No tasks scheduled for this day.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(state.selectedTasks, key = { "task_${it.id}" }) { task ->
                    TaskItemRow(
                        task = task,
                        isPastDate = state.isPastDate,
                        onToggle = { viewModel.toggleTask(task) },
                        onDelete = { taskPendingDeletion = task },
                        modifier = Modifier.animateItemPlacement(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                    )
                }

                if (state.selectedReminders.isNotEmpty()) {
                    item {
                        Text(
                            text = "── Reminders ──",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    items(state.selectedReminders, key = { "rem_${it.id}" }) { rem ->
                        ReminderItemRow(
                            reminder = rem,
                            isPastDate = state.isPastDate,
                            onDismiss = { viewModel.dismissReminder(rem) },
                            modifier = Modifier.animateItemPlacement(
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )
                        )
                    }
                }

                if (state.selectedEntries.isNotEmpty()) {
                    item {
                        Text(
                            text = "── Logged Habits ──",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    items(state.selectedEntries, key = { "entry_${it.id}" }) { entry ->
                        ProductivityItemRow(
                            entry = entry,
                            modifier = Modifier.animateItemPlacement(
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // Task Deletion Confirmation Dialog
    if (taskPendingDeletion != null) {
        val task = taskPendingDeletion!!
        AlertDialog(
            onDismissRequest = { taskPendingDeletion = null },
            title = {
                Text(
                    text = "Delete Task?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = "Are you sure you want to delete \"${task.text}\"?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteTask(task)
                        taskPendingDeletion = null
                    }
                ) {
                    Text(
                        text = "Delete",
                        fontWeight = FontWeight.Bold,
                        color = BadRed
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { taskPendingDeletion = null }
                ) {
                    Text(
                        text = "Cancel",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            shape = SquircleCard,
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

@Composable
private fun ModeButton(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (isSelected) MaterialTheme.colorScheme.surface else Color.Transparent
    val textCol = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier
            .clip(SquircleMedium)
            .background(bg)
            .then(
                if (isSelected) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                else Modifier
            )
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = textCol
        )
        Text(
            text = subtitle,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
    }
}

@Composable
private fun CalendarLegend(mode: CalendarDisplayMode) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (mode) {
            CalendarDisplayMode.HEATMAP -> {
                LegendItem(color = BadRed, label = "Incomplete")
                LegendItem(color = GoodGreen, label = "Completed")
                Text(
                    text = "• Saturation = Task Load",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            CalendarDisplayMode.PRODUCTIVITY -> {
                LegendItem(color = BadRed, label = "-5 Negative")
                LegendItem(color = NeutralYellow, label = "0 Neutral")
                LegendItem(color = GoodGreen, label = "+5 Positive")
            }
        }
    }
}

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(text = label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
