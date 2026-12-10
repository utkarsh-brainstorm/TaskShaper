package com.utkarsh.taskshaper.domain.calculations

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class TaskScoreInput(
    val sanity: Int,
    val score: Int
)

data class StreakScoreInput(
    val id: Long,
    val score: Int,
    val createdDateString: String,
    val isCheckedOnDate: Boolean
)

object ProductivityCalculator {

    private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /**
     * Preserves exact calculation from HabitShaper extension.js:
     * - Good (sanity 1): +score, validCount++
     * - Bad (sanity 2): -score, validCount++
     * - Neutral (sanity 3): doesn't affect sum, doesn't affect validCount
     * - Streaks:
     *   - If streakCreatedDate > dateString: skip
     *   - If checked: +score
     *   - If unchecked and dateString < todayString: -score (penalize past missed days)
     *   - validCount++ for each applicable streak
     * - Return clamped [-5.0, 5.0] of (sum / validCount), or 0.0 if validCount == 0.
     */
    fun calculateMetric(
        tasks: List<TaskScoreInput>,
        streaks: List<StreakScoreInput>,
        dateString: String,
        todayString: String
    ): Float {
        var sum = 0f
        var validCount = 0

        for (task in tasks) {
            when (task.sanity) {
                1 -> { // Good
                    sum += task.score
                    validCount++
                }
                2 -> { // Bad
                    sum -= task.score
                    validCount++
                }
                // 3 -> Neutral (no contribution)
            }
        }

        for (streak in streaks) {
            if (streak.createdDateString > dateString) continue

            if (streak.isCheckedOnDate) {
                sum += streak.score
            } else if (dateString < todayString) {
                sum -= streak.score
            }
            validCount++
        }

        if (validCount == 0) return 0f
        val avg = sum / validCount
        return max(-5f, min(5f, avg))
    }

    /**
     * Color mapping from HabitShaper extension.js:
     * - clamped = Math.max(-5, Math.min(5, metric));
     * - normalized = (clamped + 5) / 10;
     * - r = Math.round((1 - normalized) * 255);
     * - g = Math.round(normalized * 255);
     * - b = 0;
     */
    fun metricToRgb(metric: Float): Triple<Int, Int, Int> {
        val clamped = max(-5f, min(5f, metric))
        val normalized = (clamped + 5f) / 10f
        val r = ((1f - normalized) * 255f).roundToInt().coerceIn(0, 255)
        val g = (normalized * 255f).roundToInt().coerceIn(0, 255)
        val b = 0
        return Triple(r, g, b)
    }

    /**
     * Soft, modern color mapping for UI presentation:
     * Smoothly blends across soft BadRed, soft NeutralYellow, and soft GoodGreen.
     */
    fun metricToSoftColor(metric: Float): androidx.compose.ui.graphics.Color {
        val clamped = metric.coerceIn(-5f, 5f)
        val normalized = (clamped + 5f) / 10f
        val badRed = androidx.compose.ui.graphics.Color(0xFFF87171)
        val yellow = androidx.compose.ui.graphics.Color(0xFFFDE047)
        val goodGreen = androidx.compose.ui.graphics.Color(0xFF4ADE80)
        return when {
            normalized < 0.5f -> {
                val ratio = normalized / 0.5f
                androidx.compose.ui.graphics.lerp(badRed, yellow, ratio)
            }
            else -> {
                val ratio = (normalized - 0.5f) / 0.5f
                androidx.compose.ui.graphics.lerp(yellow, goodGreen, ratio)
            }
        }
    }

    /**
     * Calculates streak count preserving the skip-recovery algorithm:
     * - Checks up to 365 days backwards from targetDateString.
     * - Allows skip recovery when consecutiveAfterSkip >= skipped * 2.
     */
    fun calculateStreakCount(
        targetDateString: String,
        isStatusChecked: (dateStr: String) -> Boolean
    ): Int {
        val startDate = try {
            LocalDate.parse(targetDateString, DATE_FORMATTER)
        } catch (_: Exception) {
            LocalDate.now()
        }

        var count = 0
        var skipped = 0
        var consecutiveAfterSkip = 0
        var skipStarted = false

        for (i in 0 until 365) {
            val checkDate = startDate.minusDays(i.toLong())
            val checkDateStr = checkDate.format(DATE_FORMATTER)
            val status = isStatusChecked(checkDateStr)

            if (status) {
                if (skipStarted) {
                    consecutiveAfterSkip++
                    if (consecutiveAfterSkip >= skipped * 2) {
                        count += skipped
                        skipped = 0
                        skipStarted = false
                        consecutiveAfterSkip = 0
                    }
                }
                count++
            } else {
                if (count > 0 && !skipStarted) {
                    skipStarted = true
                    consecutiveAfterSkip = 0
                }
                if (skipStarted) {
                    skipped++
                    if (consecutiveAfterSkip < skipped * 2) {
                        continue
                    } else {
                        break
                    }
                } else {
                    break
                }
            }
        }
        return count
    }

    /**
     * Fire emojis representation:
     * Math.min(count, 7) fire emojis, +extraDays if count > 7.
     */
    fun formatFireEmojis(count: Int): String {
        if (count <= 0) return ""
        val fireCount = min(count, 7)
        val fires = "🔥".repeat(fireCount)
        val extra = if (count > 7) " +${count - 7}" else ""
        return fires + extra
    }
}
