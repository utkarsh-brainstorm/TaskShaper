package com.utkarsh.taskshaper.ui.theme

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Continuous curvature squircle shape based on Apple's superellipse equation:
 * |x/a|^n + |y/b|^n = 1 (with n = 4, providing continuous G2 curvature).
 *
 * This provides the authentic smooth continuous curves used across iOS / macOS
 * interfaces, avoiding the abrupt tangent discontinuity of standard circular arcs.
 */
class AppleCornerShape(
    val cornerRadius: Dp
) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) {
            return Outline.Rectangle(Rect(0f, 0f, 0f, 0f))
        }

        val maxRadius = min(w, h) / 2f
        val rPx = with(density) { cornerRadius.toPx() }.coerceIn(0f, maxRadius)

        if (rPx <= 0f) {
            return Outline.Rectangle(Rect(0f, 0f, w, h))
        }

        val path = Path().apply {
            val steps = 16

            // Start at top-left edge
            moveTo(rPx, 0f)

            // Top straight edge
            lineTo(w - rPx, 0f)

            // Top-right corner: from (w - r, 0) to (w, r)
            for (i in 1..steps) {
                val t = (PI / 2.0) * (i.toDouble() / steps)
                val sinT = sqrt(sin(t)).toFloat()
                val cosT = sqrt(cos(t)).toFloat()
                val x = w - rPx + rPx * sinT
                val y = rPx - rPx * cosT
                lineTo(x, y)
            }

            // Right straight edge
            lineTo(w, h - rPx)

            // Bottom-right corner: from (w, h - r) to (w - r, h)
            for (i in 1..steps) {
                val t = (PI / 2.0) * (i.toDouble() / steps)
                val sinT = sqrt(sin(t)).toFloat()
                val cosT = sqrt(cos(t)).toFloat()
                val x = w - rPx + rPx * cosT
                val y = h - rPx + rPx * sinT
                lineTo(x, y)
            }

            // Bottom straight edge
            lineTo(rPx, h)

            // Bottom-left corner: from (r, h) to (0, h - r)
            for (i in 1..steps) {
                val t = (PI / 2.0) * (i.toDouble() / steps)
                val sinT = sqrt(sin(t)).toFloat()
                val cosT = sqrt(cos(t)).toFloat()
                val x = rPx - rPx * sinT
                val y = h - rPx + rPx * cosT
                lineTo(x, y)
            }

            // Left straight edge
            lineTo(0f, rPx)

            // Top-left corner: from (0, r) to (r, 0)
            for (i in 1..steps) {
                val t = (PI / 2.0) * (i.toDouble() / steps)
                val sinT = sqrt(sin(t)).toFloat()
                val cosT = sqrt(cos(t)).toFloat()
                val x = rPx - rPx * cosT
                val y = rPx - rPx * sinT
                lineTo(x, y)
            }

            close()
        }

        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AppleCornerShape) return false
        return cornerRadius == other.cornerRadius
    }

    override fun hashCode(): Int = cornerRadius.hashCode()

    override fun toString(): String = "AppleCornerShape(cornerRadius=$cornerRadius)"
}

// Global predefined Apple squircle shapes for the whole app with generous, non-boxy roundness
val SquircleSmall = AppleCornerShape(12.dp)
val SquircleBadge = AppleCornerShape(14.dp)
val SquircleMedium = AppleCornerShape(20.dp)
val SquircleCard = AppleCornerShape(26.dp)
val SquircleLarge = AppleCornerShape(32.dp)
val SquircleExtraLarge = AppleCornerShape(38.dp)
val SquircleFloatingBar = AppleCornerShape(36.dp)
val SquirclePill = AppleCornerShape(100.dp)
