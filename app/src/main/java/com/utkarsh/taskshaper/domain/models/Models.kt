package com.utkarsh.taskshaper.domain.models

data class DayProductivity(
    val dateKey: String,
    val metric: Float,
    val r: Int,
    val g: Int,
    val b: Int,
    val tasksCount: Int,
    val streaksCount: Int
) {
    val rgbColor: Long
        get() = (0xFFL shl 24) or ((r.toLong() and 0xFF) shl 16) or ((g.toLong() and 0xFF) shl 8) or (b.toLong() and 0xFF)

    val formattedMetric: String
        get() = String.format(java.util.Locale.US, "%+.2f", metric)
}

data class HeatMapColor(
    val total: Int,
    val done: Int,
    val greenRgb: Long,
    val redRgb: Long,
    val greenRatio: Float,
    val textColor: Long
)

data class StreakInfo(
    val id: Long,
    val name: String,
    val score: Int,
    val createdAt: String,
    val isCheckedOnDate: Boolean,
    val currentStreakCount: Int,
    val fireDisplay: String
)

data class DayTaskStatus(
    val dateKey: String,
    val totalTasks: Int,
    val doneTasks: Int
)
