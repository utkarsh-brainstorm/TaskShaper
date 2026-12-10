package com.utkarsh.taskshaper.domain.models

import java.time.DayOfWeek
import java.time.LocalDateTime

enum class TaskCategory(
    val id: String,
    val displayName: String,
    val icon: String,
    val colorHex: Long,
    val description: String
) {
    WORK(
        id = "Work",
        displayName = "Work",
        icon = "💼",
        colorHex = 0xFF3B82F6, // Vibrant Blue
        description = "Office & professional tasks (9 AM - 5 PM on weekdays, never after 5 PM)"
    ),
    STUDY(
        id = "Study",
        displayName = "Study",
        icon = "📚",
        colorHex = 0xFF8B5CF6, // Deep Purple
        description = "Learning & reading (Evenings 5 PM - 11 PM and Sundays)"
    ),
    PERSONAL(
        id = "Personal",
        displayName = "Personal",
        icon = "👤",
        colorHex = 0xFF10B981, // Emerald Green
        description = "Errands, family & life tasks"
    ),
    HEALTH(
        id = "Health",
        displayName = "Health",
        icon = "🏃",
        colorHex = 0xFFF59E0B, // Amber Orange
        description = "Fitness, habits & wellbeing"
    ),
    GENERAL(
        id = "General",
        displayName = "General",
        icon = "📝",
        colorHex = 0xFF6B7280, // Balanced Slate Gray
        description = "Everyday general tasks"
    );

    /**
     * Determines whether this category is in its optimal notification window right now.
     *
     * - WORK: Only 9:00 AM to 5:00 PM (09:00-16:59), Monday-Friday/Saturday (NOT after 5 PM!).
     * - STUDY: Evenings / nights (17:00 to 23:00) on weekdays, or ALL DAY on Sundays (09:00-23:00).
     * - PERSONAL / HEALTH / GENERAL: Active during daytime waking hours (08:00 to 21:00).
     */
    fun isOptimalNotificationTime(dateTime: LocalDateTime): Boolean {
        val hour = dateTime.hour
        val dayOfWeek = dateTime.dayOfWeek

        // Universal sleep protection: no intelligent notifications between 11 PM and 7 AM
        if (hour >= 23 || hour < 7) {
            return false
        }

        return when (this) {
            WORK -> {
                // Strictly 9 AM to 5 PM, weekdays and Saturday, never on Sunday, never after 5 PM!
                dayOfWeek != DayOfWeek.SUNDAY && (hour in 9..16)
            }
            STUDY -> {
                // On Sundays: active all day from 9 AM to 11 PM.
                // On other days: active primarily in the evening/night (5 PM to 11 PM), or early morning (6-8 AM).
                if (dayOfWeek == DayOfWeek.SUNDAY) {
                    hour in 9..22
                } else {
                    (hour in 17..22) || (hour in 6..8)
                }
            }
            HEALTH -> {
                // Morning (6 AM - 9 AM) and evening (5 PM - 8 PM)
                (hour in 6..9) || (hour in 17..20)
            }
            PERSONAL -> {
                // Balanced daytime hours
                hour in 8..21
            }
            GENERAL -> {
                // Standard daytime waking hours
                hour in 8..21
            }
        }
    }

    companion object {
        fun fromString(value: String?): TaskCategory {
            if (value.isNullOrBlank()) return GENERAL
            return entries.find {
                it.id.equals(value, ignoreCase = true) ||
                it.displayName.equals(value, ignoreCase = true) ||
                it.name.equals(value, ignoreCase = true)
            } ?: GENERAL
        }
    }
}
