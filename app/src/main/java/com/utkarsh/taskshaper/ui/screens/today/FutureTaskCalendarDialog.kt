package com.utkarsh.taskshaper.ui.screens.today

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.utkarsh.taskshaper.ui.components.TaskCategoryChipRow
import com.utkarsh.taskshaper.ui.theme.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.*

@Composable
fun FutureTaskCalendarDialog(
    viewModel: TodayViewModel,
    state: TodayUiState,
    onDismiss: () -> Unit
) {
    val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val today = LocalDate.now()
    val todayKey = today.format(dateFormatter)

    val currentSelectedDate = try {
        LocalDate.parse(state.futureTaskSelectedDateKey, dateFormatter)
    } catch (_: Exception) {
        today.plusDays(1)
    }

    var displayedYearMonth by remember {
        mutableStateOf(YearMonth.from(currentSelectedDate))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 20.dp),
            shape = SquircleLarge,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            elevation = CardDefaults.cardElevation(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header Title
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "📅 Assign Future Task",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Select any upcoming day without leaving Today tab",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Quick Shortcut Date Chips (Tomorrow, In 2 Days, This Sunday, Next Week)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val shortcuts = listOf(
                        "Tomorrow" to today.plusDays(1),
                        "+2 Days" to today.plusDays(2),
                        "Sunday" to today.with(java.time.temporal.TemporalAdjusters.next(DayOfWeek.SUNDAY)),
                        "Next Week" to today.plusWeeks(1)
                    )

                    shortcuts.forEach { (label, targetDate) ->
                        val targetKey = targetDate.format(dateFormatter)
                        val isSelected = targetKey == state.futureTaskSelectedDateKey

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(SquircleSmall)
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                    else MaterialTheme.colorScheme.surface
                                )
                                .border(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                    SquircleSmall
                                )
                                .clickable {
                                    viewModel.setFutureTaskSelectedDate(targetKey)
                                    displayedYearMonth = YearMonth.from(targetDate)
                                }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 10.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Month Navigator (< Month Year >)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { displayedYearMonth = displayedYearMonth.minusMonths(1) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ChevronLeft,
                            contentDescription = "Previous Month",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Text(
                        text = "${displayedYearMonth.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${displayedYearMonth.year}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    IconButton(
                        onClick = { displayedYearMonth = displayedYearMonth.plusMonths(1) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Next Month",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Day of Week Headers (M T W T F S S)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    listOf("M", "T", "W", "T", "F", "S", "S").forEach { dayLetter ->
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = dayLetter,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Month Days Grid
                val firstOfMonth = displayedYearMonth.atDay(1)
                val dayOfWeekOffset = (firstOfMonth.dayOfWeek.value - 1) // 0 for Monday
                val daysInMonth = displayedYearMonth.lengthOfMonth()
                val totalSlots = ((dayOfWeekOffset + daysInMonth + 6) / 7) * 7

                val calendarCells = (0 until totalSlots).map { index ->
                    val dayNumber = index - dayOfWeekOffset + 1
                    if (dayNumber in 1..daysInMonth) {
                        displayedYearMonth.atDay(dayNumber)
                    } else {
                        null
                    }
                }

                // Chunk calendar days into weeks
                calendarCells.chunked(7).forEach { week ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        week.forEach { date ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .padding(2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (date != null) {
                                    val dateKey = date.format(dateFormatter)
                                    val isSelected = dateKey == state.futureTaskSelectedDateKey
                                    val isDateToday = dateKey == todayKey
                                    val isPast = dateKey < todayKey

                                    val bg = when {
                                        isSelected -> MaterialTheme.colorScheme.primary
                                        isDateToday -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                        else -> Color.Transparent
                                    }

                                    val textColor = when {
                                        isSelected -> MaterialTheme.colorScheme.onPrimary
                                        isPast -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        isDateToday -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }

                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(SquircleSmall)
                                            .background(bg)
                                            .border(
                                                width = if (isDateToday && !isSelected) 1.dp else 0.dp,
                                                color = if (isDateToday && !isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                                shape = SquircleSmall
                                            )
                                            .clickable {
                                                viewModel.setFutureTaskSelectedDate(dateKey)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = date.dayOfMonth.toString(),
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected || isDateToday) FontWeight.Bold else FontWeight.Medium,
                                            color = textColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Selected Target Date Highlight Card
                val targetDisplay = try {
                    val parsed = LocalDate.parse(state.futureTaskSelectedDateKey, dateFormatter)
                    val dow = parsed.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                    val month = parsed.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                    "$dow, $month ${parsed.dayOfMonth}, ${parsed.year}"
                } catch (_: Exception) {
                    state.futureTaskSelectedDateKey
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SquircleSmall)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, SquircleSmall)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Target Date:",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = targetDisplay,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Category Selection Chips
                Text(
                    text = "Select Category:",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Start)
                )
                Spacer(modifier = Modifier.height(4.dp))
                TaskCategoryChipRow(
                    selectedCategory = state.futureTaskCategory,
                    onCategorySelected = { viewModel.setFutureTaskCategory(it) }
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Task Text Input
                OutlinedTextField(
                    value = state.futureTaskInputText,
                    onValueChange = { viewModel.setFutureTaskInputText(it) },
                    placeholder = { Text("What needs to be done?", fontSize = 13.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = SquircleMedium,
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        viewModel.addFutureTask()
                    })
                )

                // Success Message Banner if any
                if (state.futureTaskSuccessMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SquircleSmall)
                            .background(GoodGreen.copy(alpha = 0.16f))
                            .border(1.dp, GoodGreen.copy(alpha = 0.4f), SquircleSmall)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = state.futureTaskSuccessMessage,
                            color = GoodGreen,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Action Buttons (Assign Task & Close)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = SquircleMedium,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Close")
                    }

                    Button(
                        onClick = { viewModel.addFutureTask() },
                        enabled = state.futureTaskInputText.trim().isNotEmpty(),
                        shape = SquircleMedium,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Assign Task")
                    }
                }
            }
        }
    }
}
