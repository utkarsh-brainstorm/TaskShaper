package com.utkarsh.taskshaper.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.data.preferences.CalendarDisplayMode
import com.utkarsh.taskshaper.domain.calculations.ProductivityCalculator
import com.utkarsh.taskshaper.domain.models.DayProductivity
import com.utkarsh.taskshaper.domain.models.HeatMapColor
import com.utkarsh.taskshaper.ui.theme.SquircleCard
import com.utkarsh.taskshaper.ui.theme.SquircleSmall
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Composable
fun UnifiedCalendarView(
    yearMonth: YearMonth,
    selectedDateKey: String,
    mode: CalendarDisplayMode,
    heatMapData: Map<String, HeatMapColor>,
    productivityData: Map<String, DayProductivity>,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onDateSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val today = LocalDate.now()
    val todayKey = today.format(dateFormatter)

    val firstDayOfMonth = yearMonth.atDay(1)
    val daysInMonth = yearMonth.lengthOfMonth()
    // Day of week index: 0 = Mon, ..., 6 = Sun
    val firstDayOfWeek = (firstDayOfMonth.dayOfWeek.value - 1) % 7

    val title = "${yearMonth.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${yearMonth.year}"
    val daysOfWeek = listOf("M", "T", "W", "T", "F", "S", "S")

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
            .padding(14.dp)
    ) {
        // Month Navigation Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onPreviousMonth) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "Previous Month",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            IconButton(onClick = onNextMonth) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Next Month",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Days of week header
        Row(modifier = Modifier.fillMaxWidth()) {
            for (d in daysOfWeek) {
                Text(
                    text = d,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Calendar Grid
        val totalCells = ((firstDayOfWeek + daysInMonth + 6) / 7) * 7
        val prevMonth = yearMonth.minusMonths(1)
        val daysInPrevMonth = prevMonth.lengthOfMonth()

        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in 0 until (totalCells / 7)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (col in 0 until 7) {
                        val index = row * 7 + col
                        if (index < firstDayOfWeek) {
                            // Leading days from previous month
                            val prevDay = daysInPrevMonth - firstDayOfWeek + index + 1
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "$prevDay",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                                )
                            }
                        } else if (index >= firstDayOfWeek + daysInMonth) {
                            // Trailing days of next month
                            val nextDay = index - (firstDayOfWeek + daysInMonth) + 1
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "$nextDay",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                                )
                            }
                        } else {
                            val dayNum = index - firstDayOfWeek + 1
                            val date = yearMonth.atDay(dayNum)
                            val key = date.format(dateFormatter)
                            val isToday = key == todayKey
                            val isSelected = key == selectedDateKey

                            val heat = heatMapData[key]
                            val prod = productivityData[key]

                            DayCell(
                                dayNumber = dayNum,
                                dateKey = key,
                                isToday = isToday,
                                isSelected = isSelected,
                                mode = mode,
                                heatMap = heat,
                                productivity = prod,
                                onClick = { onDateSelected(key) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(
    dayNumber: Int,
    dateKey: String,
    isToday: Boolean,
    isSelected: Boolean,
    mode: CalendarDisplayMode,
    heatMap: HeatMapColor?,
    productivity: DayProductivity?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = SquircleSmall

    val borderColor = when {
        isSelected -> MaterialTheme.colorScheme.primary
        isToday -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
        else -> MaterialTheme.colorScheme.outline
    }
    val borderWidth = if (isSelected) 2.dp else if (isToday) 1.5.dp else 1.dp

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .border(borderWidth, borderColor, shape)
            .clickable { onClick() }
    ) {
        when (mode) {
            CalendarDisplayMode.HEATMAP -> {
                if (heatMap != null && heatMap.total > 0) {
                    val rawGreen = Color(heatMap.greenRgb)
                    val rawRed = Color(heatMap.redRgb)

                    if (heatMap.done == heatMap.total) {
                        // Solid Green
                        Box(modifier = Modifier.fillMaxSize().background(rawGreen))
                    } else if (heatMap.done == 0) {
                        // Solid Red
                        Box(modifier = Modifier.fillMaxSize().background(rawRed))
                    } else {
                        // Proportional Split: Top Red, Bottom Green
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

                    // Contrast text
                    val textColor = Color(heatMap.textColor)
                    Text(
                        text = "$dayNumber",
                        fontSize = 12.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                        color = textColor,
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    // Empty day
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$dayNumber",
                            fontSize = 12.sp,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                            color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            CalendarDisplayMode.PRODUCTIVITY -> {
                if (productivity != null && productivity.metric != 0f) {
                    val softColor = ProductivityCalculator.metricToSoftColor(productivity.metric)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(softColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$dayNumber",
                            fontSize = 12.sp,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                            color = Color(0xFF18181B)
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$dayNumber",
                            fontSize = 12.sp,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                            color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}
