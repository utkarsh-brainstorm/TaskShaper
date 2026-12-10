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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.ui.theme.NeutralOrange
import com.utkarsh.taskshaper.ui.theme.SquircleMedium

@Composable
fun StarRatingBar(
    selectedRating: Int,
    onRatingSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (i in 1..5) {
            val isSelected = selectedRating == i
            val isFilled = i <= selectedRating

            val animBg by animateColorAsState(
                targetValue = if (isSelected) NeutralOrange.copy(alpha = 0.22f)
                else if (isFilled) NeutralOrange.copy(alpha = 0.1f)
                else MaterialTheme.colorScheme.surfaceVariant,
                animationSpec = tween(200),
                label = "starBg"
            )
            val animBorder by animateColorAsState(
                targetValue = if (isSelected) NeutralOrange else MaterialTheme.colorScheme.outline,
                animationSpec = tween(200),
                label = "starBorder"
            )
            val animScale by animateFloatAsState(
                targetValue = if (isSelected) 1.08f else 1f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                label = "starScale"
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        scaleX = animScale
                        scaleY = animScale
                    }
                    .clip(SquircleMedium)
                    .background(animBg)
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = animBorder,
                        shape = SquircleMedium
                    )
                    .clickable { onRatingSelected(i) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = if (isFilled) "★" else "☆",
                        fontSize = 16.sp,
                        color = if (isFilled) NeutralOrange else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "$i",
                        fontSize = 14.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isFilled) NeutralOrange else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
