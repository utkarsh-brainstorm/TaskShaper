package com.utkarsh.taskshaper.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.domain.calculations.HeatMapCalculator
import com.utkarsh.taskshaper.domain.models.DayTaskStatus
import com.utkarsh.taskshaper.ui.theme.SquircleCard
import com.utkarsh.taskshaper.ui.theme.SquircleSmall
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun SevenDayTaskStrip(
    taskDays: List<DayTaskStatus>,
    selectedDateKey: String,
    onDayClicked: (String) -> Unit,
    onRowClicked: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val today = LocalDate.now()
    val todayKey = today.format(dateFormatter)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
            .padding(14.dp)
    ) {
        // Header (simple, no popup cues)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onRowClicked() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "7-Day Tasks",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "📋",
                    fontSize = 14.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Display 7 boxes in reverse chronological order (6 days ago -> today)
        // Day names and task count texts removed for minimal, clean visual feedback
        val orderedDays = taskDays.reversed()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            orderedDays.forEach { day ->
                val date = try {
                    LocalDate.parse(day.dateKey, dateFormatter)
                } catch (_: Exception) {
                    today
                }

                val isToday = day.dateKey == todayKey
                val isSelected = day.dateKey == selectedDateKey
                val dayNumber = date.dayOfMonth.toString()

                val heatMap = remember(day.totalTasks, day.doneTasks) {
                    HeatMapCalculator.calculateDayHeatMap(day.totalTasks, day.doneTasks)
                }

                val rawGreen = Color(heatMap.greenRgb)
                val rawRed = Color(heatMap.redRgb)
                val isMixed = day.totalTasks > 0 && day.doneTasks > 0 && day.doneTasks < day.totalTasks
                val targetBgColor = when {
                    day.totalTasks == 0 -> MaterialTheme.colorScheme.surface
                    day.doneTasks == day.totalTasks -> rawGreen
                    day.doneTasks == 0 -> rawRed
                    else -> MaterialTheme.colorScheme.surface
                }
                val dynamicTextColor = if (day.totalTasks > 0) Color(heatMap.textColor) else MaterialTheme.colorScheme.onSurface

                val animScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.08f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "taskStripDayScale"
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onDayClicked(day.dateKey) }
                        .padding(horizontal = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .graphicsLayer {
                                scaleX = animScale
                                scaleY = animScale
                            }
                            .clip(SquircleSmall)
                            .background(targetBgColor)
                            .border(
                                width = if (isSelected) 2.5.dp else if (isToday) 1.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                else if (isToday) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                else if (day.totalTasks == 0) MaterialTheme.colorScheme.outline
                                else Color.Transparent,
                                shape = SquircleSmall
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        // Proportional split background for mixed completion
                        if (isMixed) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                val redWeight = (1f - heatMap.greenRatio).coerceAtLeast(0.01f)
                                val greenWeight = heatMap.greenRatio.coerceAtLeast(0.01f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(redWeight)
                                        .background(rawRed)
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(greenWeight)
                                        .background(rawGreen)
                                )
                            }
                        }

                        Text(
                            text = dayNumber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = dynamicTextColor
                        )
                    }
                }
            }
        }
    }
}
