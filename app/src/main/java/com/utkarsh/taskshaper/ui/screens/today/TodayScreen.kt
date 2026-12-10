package com.utkarsh.taskshaper.ui.screens.today

import android.app.TimePickerDialog
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.domain.calculations.HeatMapCalculator
import com.utkarsh.taskshaper.domain.calculations.ProductivityCalculator
import com.utkarsh.taskshaper.domain.models.SanityLevel
import com.utkarsh.taskshaper.ui.components.*
import com.utkarsh.taskshaper.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TodayScreen(
    viewModel: TodayViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var taskPendingDeletion by remember { mutableStateOf<TaskEntity?>(null) }

    val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val selectedLocalDate = try {
        LocalDate.parse(state.selectedDateKey, dateFormatter)
    } catch (_: Exception) {
        LocalDate.now()
    }

    val displayDateHeader = if (state.isToday) {
        "Today, ${selectedLocalDate.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${selectedLocalDate.dayOfMonth}"
    } else {
        "${selectedLocalDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())}, ${selectedLocalDate.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${selectedLocalDate.dayOfMonth}"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "TaskShaper",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = displayDateHeader,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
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
            // ── Seven-Day Productivity Strip ──
            item {
                SevenDayStrip(
                    productivityDays = state.sevenDayProductivity,
                    selectedDateKey = state.selectedDateKey,
                    onDaySelected = { viewModel.selectDate(it) },
                    onTodayHabitClicked = { viewModel.setActiveSection(1) }
                )
            }

            // ── Seven-Day Task Status Strip ──
            item {
                SevenDayTaskStrip(
                    taskDays = state.sevenDayTaskStatus,
                    selectedDateKey = state.selectedDateKey,
                    onDayClicked = { dateKey ->
                        viewModel.selectDate(dateKey)
                    },
                    onRowClicked = {
                        viewModel.selectDate(state.todayKey)
                    }
                )
            }

            // ── Read-only past day banner ──
            if (state.isPastDate) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SquircleCard)
                            .background(BadRed.copy(alpha = 0.12f))
                            .border(1.dp, BadRed.copy(alpha = 0.35f), SquircleCard)
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "🔒 Past day — read only",
                            color = BadRed,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // ── Section Selector (Tabs: TaskMan Tasks vs HabitShaper Productivity) ──
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SquircleMedium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outline, SquircleMedium)
                        .padding(4.dp)
                ) {
                    TabButton(
                        title = "📋 Tasks & Reminders",
                        count = state.tasks.size + state.reminders.size,
                        isSelected = state.activeSectionIndex == 0,
                        onClick = { viewModel.setActiveSection(0) },
                        modifier = Modifier.weight(1f)
                    )
                    TabButton(
                        title = "⭐ Productivity",
                        count = state.productivityEntries.size,
                        isSelected = state.activeSectionIndex == 1,
                        onClick = { viewModel.setActiveSection(1) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // ── TAB 0: TaskMan Tasks & Reminders ──
            if (state.activeSectionIndex == 0) {
                // Input Bar (Hidden on past dates)
                if (!state.isPastDate) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            elevation = CardDefaults.cardElevation(2.dp),
                            shape = SquircleCard
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Day and its tasks representation of the day in Today tab at left side of input bar in task mode
                                    if (state.entryMode == EntryMode.TASK) {
                                        val totalTasks = state.tasks.size
                                        val doneTasks = state.tasks.count { it.isDone }
                                        val dayOfMonth = selectedLocalDate.dayOfMonth.toString()
                                        val dayOfWeek = selectedLocalDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase()

                                        DayTaskRepresentationBadge(
                                            dayOfMonth = dayOfMonth,
                                            dayOfWeek = dayOfWeek,
                                            doneCount = doneTasks,
                                            totalCount = totalTasks,
                                            onClick = { viewModel.openFutureTaskCalendar() },
                                            modifier = Modifier.padding(end = 8.dp)
                                        )
                                    }

                                    OutlinedTextField(
                                        value = state.taskInputText,
                                        onValueChange = { viewModel.setTaskInputText(it) },
                                        placeholder = {
                                            Text(
                                                text = if (state.entryMode == EntryMode.TASK) "New task…" else "Reminder note…",
                                                fontSize = 13.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(54.dp),
                                        singleLine = true,
                                        shape = SquircleMedium,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                                            unfocusedContainerColor = MaterialTheme.colorScheme.surface
                                        ),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = {
                                            if (state.entryMode == EntryMode.TASK) {
                                                viewModel.addTask()
                                            }
                                        })
                                    )

                                    Spacer(modifier = Modifier.width(8.dp))

                                    // Mode toggle buttons (📝 / ⏰) with matching height
                                    Box(
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(SquircleMedium)
                                            .background(
                                                if (state.entryMode == EntryMode.TASK) MaterialTheme.colorScheme.surface
                                                else Color.Transparent
                                            )
                                            .border(
                                                1.dp,
                                                if (state.entryMode == EntryMode.TASK) MaterialTheme.colorScheme.outline else Color.Transparent,
                                                SquircleMedium
                                            )
                                            .clickable { viewModel.setEntryMode(EntryMode.TASK) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(text = "📝", fontSize = 18.sp)
                                    }

                                    Spacer(modifier = Modifier.width(4.dp))

                                    Box(
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(SquircleMedium)
                                            .background(
                                                if (state.entryMode == EntryMode.REMINDER) NeutralOrange.copy(alpha = 0.2f)
                                                else Color.Transparent
                                            )
                                            .border(
                                                1.dp,
                                                if (state.entryMode == EntryMode.REMINDER) NeutralOrange else Color.Transparent,
                                                SquircleMedium
                                            )
                                            .clickable { viewModel.setEntryMode(EntryMode.REMINDER) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(text = "⏰", fontSize = 18.sp)
                                    }
                                }

                                // Category Selection Chips for Task Mode
                                if (state.entryMode == EntryMode.TASK) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    com.utkarsh.taskshaper.ui.components.TaskCategoryChipRow(
                                        selectedCategory = state.selectedTaskCategory,
                                        onCategorySelected = { viewModel.setSelectedTaskCategory(it) }
                                    )
                                }

                                // Reminder Controls
                                if (state.entryMode == EntryMode.REMINDER) {
                                    Spacer(modifier = Modifier.height(10.dp))

                                    // Quick Presets: +15m, +30m, +1h, +2h
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        PresetButton("+15m", onClick = { viewModel.addReminderRelative(15) }, modifier = Modifier.weight(1f))
                                        PresetButton("+30m", onClick = { viewModel.addReminderRelative(30) }, modifier = Modifier.weight(1f))
                                        PresetButton("+1h", onClick = { viewModel.addReminderRelative(60) }, modifier = Modifier.weight(1f))
                                        PresetButton("+2h", onClick = { viewModel.addReminderRelative(120) }, modifier = Modifier.weight(1f))
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    // Custom Exact Time Row (HH:MM or native picker)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Custom time:",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        OutlinedTextField(
                                            value = state.customTimeText,
                                            onValueChange = { viewModel.setCustomTimeText(it) },
                                            placeholder = { Text("HH:MM", fontSize = 12.sp) },
                                            modifier = Modifier.width(100.dp),
                                            singleLine = true,
                                            shape = SquircleSmall,
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                                unfocusedContainerColor = MaterialTheme.colorScheme.surface
                                            ),
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                                            keyboardActions = KeyboardActions(onDone = {
                                                viewModel.addReminderExact(state.customTimeText)
                                            })
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        IconButton(
                                            onClick = {
                                                val c = Calendar.getInstance()
                                                TimePickerDialog(
                                                    context,
                                                    { _, hourOfDay, minute ->
                                                        val timeStr = String.format(Locale.US, "%02d:%02d", hourOfDay, minute)
                                                        viewModel.setCustomTimeText(timeStr)
                                                        viewModel.addReminderExact(timeStr)
                                                    },
                                                    c.get(Calendar.HOUR_OF_DAY),
                                                    c.get(Calendar.MINUTE),
                                                    true
                                                ).show()
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Schedule,
                                                contentDescription = "Pick time",
                                                tint = NeutralOrange
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Button(
                                            onClick = { viewModel.addReminderExact(state.customTimeText) },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = GoodGreen,
                                                contentColor = Color(0xFF18181B)
                                            ),
                                            shape = SquircleSmall,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text("✓", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Tasks List
                if (state.tasks.isEmpty() && state.reminders.isEmpty()) {
                    item {
                        EmptyStateCard(
                            message = if (state.isPastDate) "No tasks recorded for this day." else "No tasks yet. Add one above!"
                        )
                    }
                } else {
                    items(state.tasks, key = { "task_${it.id}" }) { task ->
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

                    // Reminders Section Header
                    if (state.reminders.isNotEmpty()) {
                        item {
                            Text(
                                text = "── Reminders ──",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                        items(state.reminders, key = { "rem_${it.id}" }) { reminder ->
                            ReminderItemRow(
                                reminder = reminder,
                                isPastDate = state.isPastDate,
                                onDismiss = { viewModel.dismissReminder(reminder) },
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
            }

            // ── TAB 1: HabitShaper Productivity & Habits ──
            if (state.activeSectionIndex == 1) {
                // Metric Summary Card
                item {
                    val prod = state.dayProductivity
                    val metric = prod?.metric ?: 0f
                    val metricSoftColor = ProductivityCalculator.metricToSoftColor(metric)

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        elevation = CardDefaults.cardElevation(2.dp),
                        shape = SquircleCard
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = if (state.isToday) "Today's Productivity" else "Day's Productivity",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${state.productivityEntries.size} tasks, ${state.streaks.size} streaks",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .clip(SquircleMedium)
                                    .background(metricSoftColor.copy(alpha = 0.2f))
                                    .border(1.5.dp, metricSoftColor, SquircleMedium)
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%+.2f", metric),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = metricSoftColor
                                )
                            }
                        }
                    }
                }

                // 3-Step Productivity Entry (Only for Today)
                if (state.isToday) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            elevation = CardDefaults.cardElevation(2.dp),
                            shape = SquircleCard
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                AnimatedContent(
                                    targetState = state.prodStep,
                                    transitionSpec = {
                                        fadeIn(tween(220)) + slideInHorizontally { it / 4 } togetherWith
                                            fadeOut(tween(180)) + slideOutHorizontally { -it / 4 }
                                    },
                                    label = "prodStepAnim"
                                ) { step ->
                                    when (step) {
                                        ProductivityInputStep.STEP_TITLE -> {
                                            Column {
                                                Text(
                                                    text = "Step 1: Enter task title",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    OutlinedTextField(
                                                        value = state.prodTitle,
                                                        onValueChange = { viewModel.setProdTitle(it) },
                                                        placeholder = { Text("Task title…", fontSize = 13.sp) },
                                                        modifier = Modifier.weight(1f),
                                                        singleLine = true,
                                                        shape = SquircleMedium,
                                                        colors = OutlinedTextFieldDefaults.colors(
                                                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                                                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                                                            unfocusedContainerColor = MaterialTheme.colorScheme.surface
                                                        ),
                                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                                        keyboardActions = KeyboardActions(onNext = {
                                                            viewModel.proceedToSanityStep()
                                                        })
                                                    )
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Button(
                                                        onClick = { viewModel.proceedToSanityStep() },
                                                        enabled = state.prodTitle.trim().isNotEmpty(),
                                                        shape = SquircleMedium,
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = MaterialTheme.colorScheme.primary,
                                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                                        )
                                                    ) {
                                                        Text("Next")
                                                    }
                                                }
                                            }
                                        }

                                        ProductivityInputStep.STEP_SANITY -> {
                                            Column {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "Step 2: Choose sanity level for \"${state.prodTitle}\"",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    TextButton(onClick = { viewModel.cancelProductivityInput() }) {
                                                        Text("Cancel", fontSize = 12.sp)
                                                    }
                                                }
                                                Spacer(modifier = Modifier.height(8.dp))
                                                SanitySelector(
                                                    selectedSanity = state.prodSanity,
                                                    onSanitySelected = { viewModel.selectSanityAndProceed(it) }
                                                )
                                            }
                                        }

                                        ProductivityInputStep.STEP_SCORE -> {
                                            Column {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "Step 3: Select score (1-5)",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    TextButton(onClick = { viewModel.cancelProductivityInput() }) {
                                                        Text("Cancel", fontSize = 12.sp)
                                                    }
                                                }
                                                Spacer(modifier = Modifier.height(8.dp))
                                                StarRatingBar(
                                                    selectedRating = state.prodScore,
                                                    onRatingSelected = { viewModel.selectScoreAndFinish(it) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Streaks Section Header
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Streaks",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (state.isToday) {
                            TextButton(onClick = { viewModel.openAddStreakDialog() }) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Streak", fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (state.streaks.isEmpty()) {
                    item {
                        EmptyStateCard(message = "No streaks yet. Tap 'Add Streak' to build daily habits!")
                    }
                } else {
                    items(state.streaks, key = { "streak_${it.id}" }) { streak ->
                        StreakItemRow(
                            streak = streak,
                            isToday = state.isToday,
                            onToggle = { viewModel.toggleStreak(streak) },
                            modifier = Modifier.animateItemPlacement(
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )
                        )
                    }
                }

                // Logged Tasks Header
                item {
                    Text(
                        text = if (state.isToday) "Today's Logged Habits" else "Logged Habits",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                if (state.productivityEntries.isEmpty()) {
                    item {
                        EmptyStateCard(
                            message = if (state.isToday) "No habits logged yet today. Use the 3-step logger above!" else "No habits logged for this date."
                        )
                    }
                } else {
                    items(state.productivityEntries, key = { "prod_${it.id}" }) { entry ->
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

    // Add Streak Dialog with Squircle
    if (state.isAddStreakDialogOpen) {
        AlertDialog(
            onDismissRequest = { viewModel.closeAddStreakDialog() },
            shape = SquircleLarge,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("New Habit Streak") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = state.newStreakName,
                        onValueChange = { viewModel.setNewStreakName(it) },
                        label = { Text("Streak Name") },
                        placeholder = { Text("e.g. Exercise, Reading") },
                        singleLine = true,
                        shape = SquircleMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.newStreakScore,
                        onValueChange = { viewModel.setNewStreakScore(it) },
                        label = { Text("Impact Score (can be > 5)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = SquircleMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.saveNewStreak() },
                    enabled = state.newStreakName.trim().isNotEmpty(),
                    shape = SquircleMedium
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeAddStreakDialog() }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Future Task Assignment Calendar Dialog (Opened from Main Landing Day Badge)
    if (state.isFutureTaskCalendarOpen) {
        FutureTaskCalendarDialog(
            viewModel = viewModel,
            state = state,
            onDismiss = { viewModel.closeFutureTaskCalendar() }
        )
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

/**
 * Compact day and its tasks representation badge placed at the left of the input bar.
 * Uses the EXACT calendar day heat map color logic, changing its background dynamically,
 * and matches the height of the task input field.
 * Touchable to open the future task assignment calendar.
 */
@Composable
private fun DayTaskRepresentationBadge(
    dayOfMonth: String,
    dayOfWeek: String,
    doneCount: Int,
    totalCount: Int,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val heatMap = remember(totalCount, doneCount) {
        HeatMapCalculator.calculateDayHeatMap(totalCount, doneCount)
    }

    val rawGreen = Color(heatMap.greenRgb)
    val rawRed = Color(heatMap.redRgb)
    val dynamicTextColor = if (totalCount > 0) Color(heatMap.textColor) else MaterialTheme.colorScheme.onSurface
    val dynamicSecondaryTextColor = if (totalCount > 0) dynamicTextColor.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant

    val targetBgColor = when {
        totalCount == 0 -> MaterialTheme.colorScheme.surface
        doneCount == totalCount -> rawGreen
        doneCount == 0 -> rawRed
        else -> MaterialTheme.colorScheme.surface // Proportional split column drawn inside
    }

    val animatedBgColor by animateColorAsState(
        targetValue = targetBgColor,
        animationSpec = tween(durationMillis = 280),
        label = "dayBadgeBg"
    )

    Box(
        modifier = modifier
            .size(54.dp)
            .clip(SquircleMedium)
            .background(animatedBgColor)
            .border(
                1.dp,
                if (totalCount > 0 && (doneCount == totalCount || doneCount == 0)) Color.Transparent
                else MaterialTheme.colorScheme.outline,
                SquircleMedium
            )
            .clickable(enabled = onClick != null) { onClick?.invoke() },
        contentAlignment = Alignment.Center
    ) {
        // If mixed tasks completion, reproduce exact calendar proportional split: top red, bottom green
        if (totalCount > 0 && doneCount > 0 && doneCount < totalCount) {
            Column(modifier = Modifier.fillMaxSize()) {
                val redWeight = 1f - heatMap.greenRatio
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(redWeight.coerceAtLeast(0.01f))
                        .background(rawRed)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(heatMap.greenRatio.coerceAtLeast(0.01f))
                        .background(rawGreen)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = dayOfWeek,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = dynamicSecondaryTextColor,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = dayOfMonth,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = dynamicTextColor,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = if (totalCount == 0) "—" else "$doneCount/$totalCount",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = dynamicTextColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TabButton(
    title: String,
    count: Int,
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = textCol
            )
            if (count > 0) {
                Spacer(modifier = Modifier.width(6.dp))
                // Strictly squared count indicator for tasks & habits
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(SquircleSmall)
                        .background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$count",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = NeutralOrange.copy(alpha = 0.16f),
            contentColor = NeutralOrange
        ),
        shape = SquircleSmall,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
        modifier = modifier
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun EmptyStateCard(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
