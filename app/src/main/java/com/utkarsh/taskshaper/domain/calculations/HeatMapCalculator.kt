package com.utkarsh.taskshaper.domain.calculations

import com.utkarsh.taskshaper.domain.models.HeatMapColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object HeatMapCalculator {

    /**
     * HSL to RGB conversion preserving exact math from TaskMan extension.js:
     * h in [0..360], s in [0..100], l in [0..100]
     */
    fun hslToRgbValues(h: Float, sInput: Float, lInput: Float): Triple<Int, Int, Int> {
        val s = sInput / 100f
        val l = lInput / 100f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = l - c / 2f

        val (rPrime, gPrime, bPrime) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }

        val r = ((rPrime + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gPrime + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bPrime + m) * 255f).roundToInt().coerceIn(0, 255)
        return Triple(r, g, b)
    }

    /**
     * Perceived luminance formula from TaskMan:
     * (0.299 * r + 0.587 * g + 0.114 * b) / 255
     */
    fun perceivedLuminance(r: Int, g: Int, b: Int): Float {
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    }

    private fun rgbToLong(r: Int, g: Int, b: Int): Long {
        return (0xFFL shl 24) or ((r.toLong() and 0xFF) shl 16) or ((g.toLong() and 0xFF) shl 8) or (b.toLong() and 0xFF)
    }

    /**
     * Computes heat map visual parameters for a day based on total tasks and completed tasks.
     * Saturation is scaled by task volume: min(total / 10.0, 1.0) * 100
     * Green HSL: (142, sat, 45)
     * Red HSL: (0, sat, 55)
     */
    fun calculateDayHeatMap(total: Int, done: Int): HeatMapColor {
        if (total == 0) {
            return HeatMapColor(
                total = 0,
                done = 0,
                greenRgb = 0x00000000L,
                redRgb = 0x00000000L,
                greenRatio = 0f,
                textColor = 0xFFFFFFFFL
            )
        }

        val clampedDone = min(max(done, 0), total)
        val sat = min(total / 10f, 1f) * 100f

        val (gr, gg, gb) = hslToRgbValues(142f, sat, 45f)
        val (rr, rg, rb) = hslToRgbValues(0f, sat, 55f)

        val greenRgb = rgbToLong(gr, gg, gb)
        val redRgb = rgbToLong(rr, rg, rb)

        val greenRatio = clampedDone.toFloat() / total.toFloat()
        val redRatio = 1f - greenRatio

        val avgLum = (redRatio * perceivedLuminance(rr, rg, rb)) + (greenRatio * perceivedLuminance(gr, gg, gb))
        val textColor = if (avgLum > 0.5f) 0xFF000000L else 0xFFFFFFFFL

        return HeatMapColor(
            total = total,
            done = clampedDone,
            greenRgb = greenRgb,
            redRgb = redRgb,
            greenRatio = greenRatio,
            textColor = textColor
        )
    }
}
