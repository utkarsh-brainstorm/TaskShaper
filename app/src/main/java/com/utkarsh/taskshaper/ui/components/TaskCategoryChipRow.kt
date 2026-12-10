package com.utkarsh.taskshaper.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.domain.models.TaskCategory
import com.utkarsh.taskshaper.ui.theme.SquircleBadge

@Composable
fun TaskCategoryChipRow(
    selectedCategory: TaskCategory,
    onCategorySelected: (TaskCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TaskCategory.entries.forEach { category ->
            val isSelected = category == selectedCategory
            val catColor = Color(category.colorHex)

            val animatedBg by animateColorAsState(
                targetValue = if (isSelected) catColor.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surface,
                animationSpec = tween(durationMillis = 180),
                label = "catChipBg"
            )
            val animatedBorder by animateColorAsState(
                targetValue = if (isSelected) catColor else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                animationSpec = tween(durationMillis = 180),
                label = "catChipBorder"
            )
            val animatedTextColor by animateColorAsState(
                targetValue = if (isSelected) catColor else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = tween(durationMillis = 180),
                label = "catChipText"
            )

            Box(
                modifier = Modifier
                    .clip(SquircleBadge)
                    .background(animatedBg)
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = animatedBorder,
                        shape = SquircleBadge
                    )
                    .clickable { onCategorySelected(category) }
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(text = category.icon, fontSize = 12.sp)
                    Text(
                        text = category.displayName,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = animatedTextColor
                    )
                }
            }
        }
    }
}
