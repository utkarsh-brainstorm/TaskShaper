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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.utkarsh.taskshaper.domain.models.SanityLevel
import com.utkarsh.taskshaper.ui.theme.BadRed
import com.utkarsh.taskshaper.ui.theme.GoodGreen
import com.utkarsh.taskshaper.ui.theme.NeutralOrange
import com.utkarsh.taskshaper.ui.theme.SquircleMedium

@Composable
fun SanitySelector(
    selectedSanity: SanityLevel?,
    onSanitySelected: (SanityLevel) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SanityOptionButton(
            sanity = SanityLevel.BAD,
            isSelected = selectedSanity == SanityLevel.BAD,
            accentColor = BadRed,
            onClick = { onSanitySelected(SanityLevel.BAD) },
            modifier = Modifier.weight(1f)
        )
        SanityOptionButton(
            sanity = SanityLevel.NEUTRAL,
            isSelected = selectedSanity == SanityLevel.NEUTRAL,
            accentColor = NeutralOrange,
            onClick = { onSanitySelected(SanityLevel.NEUTRAL) },
            modifier = Modifier.weight(1f)
        )
        SanityOptionButton(
            sanity = SanityLevel.GOOD,
            isSelected = selectedSanity == SanityLevel.GOOD,
            accentColor = GoodGreen,
            onClick = { onSanitySelected(SanityLevel.GOOD) },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SanityOptionButton(
    sanity: SanityLevel,
    isSelected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animBg by animateColorAsState(
        targetValue = if (isSelected) accentColor.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(200),
        label = "sanityBg"
    )
    val animBorder by animateColorAsState(
        targetValue = if (isSelected) accentColor else MaterialTheme.colorScheme.outline,
        animationSpec = tween(200),
        label = "sanityBorder"
    )
    val animScale by animateFloatAsState(
        targetValue = if (isSelected) 1.03f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "sanityScale"
    )

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = animScale
                scaleY = animScale
            }
            .clip(SquircleMedium)
            .background(animBg)
            .border(width = if (isSelected) 1.5.dp else 1.dp, color = animBorder, shape = SquircleMedium)
            .clickable { onClick() }
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = sanity.emoji, fontSize = 16.sp)
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = sanity.label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) accentColor else MaterialTheme.colorScheme.onSurface
        )
    }
}
