package com.utkarsh.taskshaper.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.data.local.ProductivityEntryEntity
import com.utkarsh.taskshaper.data.local.ReminderEntity
import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.domain.models.SanityLevel
import com.utkarsh.taskshaper.domain.models.StreakInfo
import com.utkarsh.taskshaper.ui.theme.*

@Composable
fun TaskItemRow(
    task: TaskEntity,
    isPastDate: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Smooth subtle spring animations for task completion states
    val checkmarkScale by animateFloatAsState(
        targetValue = if (task.isDone) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "taskCheckScale"
    )
    val burstScale by animateFloatAsState(
        targetValue = if (task.isDone) 1.55f else 0.8f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "taskBurstScale"
    )
    val burstAlpha by animateFloatAsState(
        targetValue = if (task.isDone) 0f else 0.5f,
        animationSpec = tween(durationMillis = 350),
        label = "taskBurstAlpha"
    )
    val checkboxBg by animateColorAsState(
        targetValue = if (task.isDone) GoodGreen.copy(alpha = 0.22f) else Color.Transparent,
        animationSpec = tween(durationMillis = 200),
        label = "taskCheckboxBg"
    )
    val checkboxBorder by animateColorAsState(
        targetValue = if (task.isDone) GoodGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
        animationSpec = tween(durationMillis = 200),
        label = "taskCheckboxBorder"
    )
    val rowBg by animateColorAsState(
        targetValue = if (task.isDone) GoodGreen.copy(alpha = 0.07f) else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(durationMillis = 250),
        label = "taskRowBg"
    )
    val rowBorder by animateColorAsState(
        targetValue = if (task.isDone) GoodGreen.copy(alpha = 0.3f) else MaterialTheme.colorScheme.outline,
        animationSpec = tween(durationMillis = 250),
        label = "taskRowBorder"
    )
    val textColor by animateColorAsState(
        targetValue = when {
            task.isDone -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            isPastDate -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
            else -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 200),
        label = "taskTextColor"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(rowBg)
            .border(1.dp, rowBorder, SquircleCard)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Custom Checkbox with Squircle & celebration ripple pop
        Box(
            modifier = Modifier.size(26.dp),
            contentAlignment = Alignment.Center
        ) {
            if (task.isDone && burstAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .graphicsLayer {
                            scaleX = burstScale
                            scaleY = burstScale
                            alpha = burstAlpha
                        }
                        .clip(SquircleSmall)
                        .background(GoodGreen)
                )
            }
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(SquircleSmall)
                    .background(checkboxBg)
                    .border(width = 1.5.dp, color = checkboxBorder, shape = SquircleSmall)
                    .clickable(enabled = !isPastDate) { onToggle() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Completed",
                    tint = GoodGreen,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer {
                            scaleX = checkmarkScale
                            scaleY = checkmarkScale
                            alpha = checkmarkScale
                        }
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        val category = remember(task.category) {
            com.utkarsh.taskshaper.domain.models.TaskCategory.fromString(task.category)
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = task.text,
                style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (task.isDone) TextDecoration.LineThrough else TextDecoration.None,
                color = textColor,
                fontStyle = if (isPastDate && !task.isDone) FontStyle.Italic else FontStyle.Normal
            )
            if (category != com.utkarsh.taskshaper.domain.models.TaskCategory.GENERAL) {
                Spacer(modifier = Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(SquircleBadge)
                            .background(Color(category.colorHex).copy(alpha = 0.14f))
                            .border(0.8.dp, Color(category.colorHex).copy(alpha = 0.35f), SquircleBadge)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "${category.icon} ${category.displayName}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(category.colorHex)
                        )
                    }
                }
            }
        }

        if (!isPastDate) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Delete task",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun ProductivityItemRow(
    entry: ProductivityEntryEntity,
    onDelete: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val sanity = SanityLevel.fromValue(entry.sanity)
    val sanityColor = when (sanity) {
        SanityLevel.GOOD -> GoodGreen
        SanityLevel.BAD -> BadRed
        SanityLevel.NEUTRAL -> NeutralOrange
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )

        // Sanity Badge with Squircle
        Box(
            modifier = Modifier
                .clip(SquircleBadge)
                .background(sanityColor.copy(alpha = 0.15f))
                .border(1.dp, sanityColor.copy(alpha = 0.35f), SquircleBadge)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = "${sanity.emoji} ${sanity.label}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = sanityColor
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // Rating Badge with Squircle
        Box(
            modifier = Modifier
                .clip(SquircleBadge)
                .background(NeutralOrange.copy(alpha = 0.14f))
                .border(1.dp, NeutralOrange.copy(alpha = 0.3f), SquircleBadge)
                .padding(horizontal = 7.dp, vertical = 4.dp)
        ) {
            Text(
                text = "★${entry.score}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = NeutralOrange
            )
        }

        // Protected delete: Only rendered if onDelete is explicitly passed (e.g. in Settings)
        if (onDelete != null) {
            Spacer(modifier = Modifier.width(4.dp))
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Delete entry",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun StreakItemRow(
    streak: StreakInfo,
    isToday: Boolean,
    onToggle: () -> Unit,
    onDelete: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // Subtle animations for streak keeping
    val checkmarkScale by animateFloatAsState(
        targetValue = if (streak.isCheckedOnDate) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "streakCheckScale"
    )
    val checkboxBg by animateColorAsState(
        targetValue = if (streak.isCheckedOnDate) GoodGreen.copy(alpha = 0.22f) else Color.Transparent,
        animationSpec = tween(durationMillis = 200),
        label = "streakCheckboxBg"
    )
    val checkboxBorder by animateColorAsState(
        targetValue = if (streak.isCheckedOnDate) GoodGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
        animationSpec = tween(durationMillis = 200),
        label = "streakCheckboxBorder"
    )
    val flameScale by animateFloatAsState(
        targetValue = if (streak.isCheckedOnDate) 1.28f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioHighBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "flameScale"
    )
    val flameRotation by animateFloatAsState(
        targetValue = if (streak.isCheckedOnDate) 10f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioHighBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "flameRotation"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, SquircleCard)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Checkbox for today with Squircle & bounce animation
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(SquircleSmall)
                .background(checkboxBg)
                .border(width = 1.5.dp, color = checkboxBorder, shape = SquircleSmall)
                .clickable(enabled = isToday) { onToggle() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Streak kept",
                tint = GoodGreen,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer {
                        scaleX = checkmarkScale
                        scaleY = checkmarkScale
                        alpha = checkmarkScale
                    }
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Text(
            text = "${streak.name} (${streak.score})",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )

        if (streak.fireDisplay.isNotEmpty()) {
            Text(
                text = streak.fireDisplay,
                fontSize = 15.sp,
                modifier = Modifier.graphicsLayer {
                    scaleX = flameScale
                    scaleY = flameScale
                    rotationZ = flameRotation
                }
            )
            Spacer(modifier = Modifier.width(6.dp))
        }

        // Protected delete: Only rendered if onDelete is explicitly passed (e.g. in Settings)
        if (onDelete != null) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Delete streak",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun ReminderItemRow(
    reminder: ReminderEntity,
    isPastDate: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SquircleCard)
            .background(NeutralOrange.copy(alpha = 0.08f))
            .border(1.dp, NeutralOrange.copy(alpha = 0.25f), SquircleCard)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = "⏰", fontSize = 16.sp)

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = reminder.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            reminder.snoozedUntil?.let {
                Text(
                    text = "Snoozed",
                    fontSize = 11.sp,
                    color = NeutralOrange,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Strictly squared squircle container for reminder time
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(SquircleSmall)
                .background(NeutralOrange.copy(alpha = 0.18f))
                .border(1.dp, NeutralOrange.copy(alpha = 0.35f), SquircleSmall),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = reminder.time,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = NeutralOrange,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }

        if (!isPastDate) {
            Spacer(modifier = Modifier.width(6.dp))
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss reminder",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
