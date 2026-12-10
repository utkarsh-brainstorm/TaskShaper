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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.domain.calculations.ProductivityCalculator
import com.utkarsh.taskshaper.domain.models.DayProductivity
import com.utkarsh.taskshaper.ui.theme.SquircleCard
import com.utkarsh.taskshaper.ui.theme.SquircleSmall
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun SevenDayStrip(
    productivityDays: List<DayProductivity>,
    selectedDateKey: String,
    onDaySelected: (String) -> Unit,
    onTodayHabitClicked: (() -> Unit)? = null,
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onTodayHabitClicked?.invoke() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "7-Day Productivity",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "⭐",
                    fontSize = 14.sp
                )
            }
            Text(
                text = "Tap for Habits ›",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Display 7 boxes in reverse chronological order (from 6 days ago -> today)
        val orderedDays = productivityDays.reversed()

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
                val dayOfWeekLabel = if (isToday) "Today" else date.dayOfWeek.name.take(2)
                val dayNumber = date.dayOfMonth.toString()

                val boxColor = ProductivityCalculator.metricToSoftColor(day.metric)

                val animScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.08f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "stripDayScale"
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            onDaySelected(day.dateKey)
                            if (isToday) {
                                onTodayHabitClicked?.invoke()
                            }
                        }
                        .padding(horizontal = 2.dp)
                ) {
                    Text(
                        text = dayOfWeekLabel,
                        fontSize = 10.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                        color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .graphicsLayer {
                                scaleX = animScale
                                scaleY = animScale
                            }
                            .clip(SquircleSmall)
                            .background(boxColor)
                            .border(
                                width = if (isSelected) 2.5.dp else if (isToday) 1.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else if (isToday) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f) else Color.Transparent,
                                shape = SquircleSmall
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = dayNumber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF18181B)
                        )
                    }
                }
            }
        }
    }
}
