package com.utkarsh.taskshaper

import com.utkarsh.taskshaper.domain.calculations.ProductivityCalculator
import com.utkarsh.taskshaper.domain.calculations.StreakScoreInput
import com.utkarsh.taskshaper.domain.calculations.TaskScoreInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductivityCalculatorTest {

    private val today = "2026-11-17"

    @Test
    fun testEmptyDayReturnsZero() {
        val metric = ProductivityCalculator.calculateMetric(
            tasks = emptyList(),
            streaks = emptyList(),
            dateString = today,
            todayString = today
        )
        assertEquals(0f, metric, 0.001f)
    }

    @Test
    fun testGoodSanityScore() {
        val tasks = listOf(
            TaskScoreInput(sanity = 1, score = 5),
            TaskScoreInput(sanity = 1, score = 3)
        )
        val metric = ProductivityCalculator.calculateMetric(
            tasks = tasks,
            streaks = emptyList(),
            dateString = today,
            todayString = today
        )
        // Average of 5 and 3 is 4.0
        assertEquals(4.0f, metric, 0.001f)
    }

    @Test
    fun testBadSanityScore() {
        val tasks = listOf(
            TaskScoreInput(sanity = 2, score = 4),
            TaskScoreInput(sanity = 2, score = 2)
        )
        val metric = ProductivityCalculator.calculateMetric(
            tasks = tasks,
            streaks = emptyList(),
            dateString = today,
            todayString = today
        )
        // Average of -4 and -2 is -3.0
        assertEquals(-3.0f, metric, 0.001f)
    }

    @Test
    fun testNeutralSanityDoesNotAffectCalculation() {
        val tasks = listOf(
            TaskScoreInput(sanity = 1, score = 4),
            TaskScoreInput(sanity = 3, score = 5) // Neutral should not affect sum or validCount
        )
        val metric = ProductivityCalculator.calculateMetric(
            tasks = tasks,
            streaks = emptyList(),
            dateString = today,
            todayString = today
        )
        assertEquals(4.0f, metric, 0.001f)
    }

    @Test
    fun testOnlyNeutralReturnsZero() {
        val tasks = listOf(
            TaskScoreInput(sanity = 3, score = 5)
        )
        val metric = ProductivityCalculator.calculateMetric(
            tasks = tasks,
            streaks = emptyList(),
            dateString = today,
            todayString = today
        )
        assertEquals(0.0f, metric, 0.001f)
    }

    @Test
    fun testMixedDailyRecords() {
        val tasks = listOf(
            TaskScoreInput(sanity = 1, score = 5), // +5
            TaskScoreInput(sanity = 2, score = 3), // -3
            TaskScoreInput(sanity = 3, score = 4)  // neutral (ignored)
        )
        // sum = +2, validCount = 2, avg = 1.0
        val metric = ProductivityCalculator.calculateMetric(
            tasks = tasks,
            streaks = emptyList(),
            dateString = today,
            todayString = today
        )
        assertEquals(1.0f, metric, 0.001f)
    }

    @Test
    fun testClampingLimits() {
        val maxTasks = listOf(TaskScoreInput(sanity = 1, score = 5))
        val maxMetric = ProductivityCalculator.calculateMetric(maxTasks, emptyList(), today, today)
        assertEquals(5.0f, maxMetric, 0.001f)

        val minTasks = listOf(TaskScoreInput(sanity = 2, score = 5))
        val minMetric = ProductivityCalculator.calculateMetric(minTasks, emptyList(), today, today)
        assertEquals(-5.0f, minMetric, 0.001f)
    }

    @Test
    fun testPastMissedStreakPenalized() {
        val pastDate = "2026-11-10"
        val streaks = listOf(
            StreakScoreInput(
                id = 100L,
                score = 3,
                createdDateString = "2026-11-01",
                isCheckedOnDate = false // Missed past day!
            )
        )
        val metric = ProductivityCalculator.calculateMetric(
            tasks = emptyList(),
            streaks = streaks,
            dateString = pastDate,
            todayString = today
        )
        // Should penalize -3
        assertEquals(-3.0f, metric, 0.001f)
    }

    @Test
    fun testTodayUncheckedStreakNotPenalizedYet() {
        val streaks = listOf(
            StreakScoreInput(
                id = 100L,
                score = 3,
                createdDateString = "2026-11-01",
                isCheckedOnDate = false // Not checked today yet
            )
        )
        val metric = ProductivityCalculator.calculateMetric(
            tasks = emptyList(),
            streaks = streaks,
            dateString = today,
            todayString = today
        )
        // sum = 0, validCount = 1 -> avg = 0.0
        assertEquals(0.0f, metric, 0.001f)
    }

    @Test
    fun testMetricToColorMapping() {
        // -5 should be pure Red (255, 0, 0)
        val (rNeg, gNeg, bNeg) = ProductivityCalculator.metricToRgb(-5f)
        assertEquals(255, rNeg)
        assertEquals(0, gNeg)
        assertEquals(0, bNeg)

        // 0 should be Yellow (128, 128, 0)
        val (rZero, gZero, bZero) = ProductivityCalculator.metricToRgb(0f)
        assertEquals(128, rZero)
        assertEquals(128, gZero)
        assertEquals(0, bZero)

        // +5 should be pure Green (0, 255, 0)
        val (rPos, gPos, bPos) = ProductivityCalculator.metricToRgb(5f)
        assertEquals(0, rPos)
        assertEquals(255, gPos)
        assertEquals(0, bPos)
    }

    @Test
    fun testStreakCountSkipRecovery() {
        // Day 0: Checked
        // Day 1: Checked
        // Day 2: Missed (1 skip)
        // Day 3: Checked (consecutive = 1)
        // Day 4: Checked (consecutive = 2 >= 1 * 2 -> Recovered!)
        // Day 5: Checked
        val history = mapOf(
            "2026-11-17" to true,
            "2026-11-16" to true,
            "2026-11-15" to false,
            "2026-11-14" to true,
            "2026-11-13" to true,
            "2026-11-12" to true
        )

        val count = ProductivityCalculator.calculateStreakCount("2026-11-17") { dateStr ->
            history[dateStr] ?: false
        }
        // Recovered skip means all 6 days count!
        assertEquals(6, count)
    }

    @Test
    fun testStreakCountSyncedOldDataWithGapDoesNotInflateToday() {
        // Historical 15-day streak followed by 5 unticked days, then ticked once today -> must be 1, not +15 (22).
        val targetDate = java.time.LocalDate.of(2026, 12, 10)
        val history = mutableMapOf<String, Boolean>()
        for (d in 6..20) {
            history[targetDate.minusDays(d.toLong()).toString()] = true
        }
        history[targetDate.toString()] = true

        val count = ProductivityCalculator.calculateStreakCount(targetDate.toString()) { dateStr ->
            history[dateStr] ?: false
        }
        assertEquals(1, count)
        assertEquals("🔥", ProductivityCalculator.formatFireEmojis(count))

        // If today is NOT ticked at all despite old data + gap -> must be 0
        history[targetDate.toString()] = false
        val uncheckedCount = ProductivityCalculator.calculateStreakCount(targetDate.toString()) { dateStr ->
            history[dateStr] ?: false
        }
        assertEquals(0, uncheckedCount)
    }

    @Test
    fun testFireEmojiFormatting() {
        assertEquals("🔥", ProductivityCalculator.formatFireEmojis(1))
        assertEquals("🔥🔥🔥", ProductivityCalculator.formatFireEmojis(3))
        assertEquals("🔥🔥🔥🔥🔥🔥🔥", ProductivityCalculator.formatFireEmojis(7))
        assertEquals("🔥🔥🔥🔥🔥🔥🔥 +3", ProductivityCalculator.formatFireEmojis(10))
    }
}
