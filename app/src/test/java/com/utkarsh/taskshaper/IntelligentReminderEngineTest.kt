package com.utkarsh.taskshaper

import com.utkarsh.taskshaper.data.local.TaskEntity
import com.utkarsh.taskshaper.domain.models.TaskCategory
import com.utkarsh.taskshaper.reminder.IntelligentReminderEngine
import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

class IntelligentReminderEngineTest {

    @Test
    fun testWorkCategoryTiming() {
        // Wednesday at 10:00 AM -> Should be optimal for WORK
        val wednesday10am = LocalDateTime.of(2026, 11, 25, 10, 0)
        assertEquals(DayOfWeek.WEDNESDAY, wednesday10am.dayOfWeek)
        assertTrue("Work should be active at 10 AM on weekdays", TaskCategory.WORK.isOptimalNotificationTime(wednesday10am))

        // Wednesday at 5:30 PM (17:30) -> Should NOT be optimal (strictly 9-5)
        val wednesday530pm = LocalDateTime.of(2026, 11, 25, 17, 30)
        assertFalse("Work should NOT be active after 5 PM", TaskCategory.WORK.isOptimalNotificationTime(wednesday530pm))

        // Wednesday at 8:00 PM (20:00) -> Should NOT be optimal
        val wednesday8pm = LocalDateTime.of(2026, 11, 25, 20, 0)
        assertFalse("Work should NOT be active at night", TaskCategory.WORK.isOptimalNotificationTime(wednesday8pm))

        // Sunday at 11:00 AM -> Should NOT be optimal (no work on Sundays)
        val sunday11am = LocalDateTime.of(2026, 11, 29, 11, 0)
        assertEquals(DayOfWeek.SUNDAY, sunday11am.dayOfWeek)
        assertFalse("Work should NOT be active on Sundays", TaskCategory.WORK.isOptimalNotificationTime(sunday11am))
    }

    @Test
    fun testStudyCategoryTiming() {
        // Wednesday at 11:00 AM -> Should NOT be optimal (normal work/school hours)
        val wednesday11am = LocalDateTime.of(2026, 11, 25, 11, 0)
        assertFalse("Study should NOT be active during midday weekdays", TaskCategory.STUDY.isOptimalNotificationTime(wednesday11am))

        // Wednesday at 7:30 PM (19:30) -> Should be optimal for evening study
        val wednesday730pm = LocalDateTime.of(2026, 11, 25, 19, 30)
        assertTrue("Study should be active in evenings", TaskCategory.STUDY.isOptimalNotificationTime(wednesday730pm))

        // Sunday at 2:00 PM (14:00) -> Should be optimal on Sundays
        val sunday2pm = LocalDateTime.of(2026, 11, 29, 14, 0)
        assertEquals(DayOfWeek.SUNDAY, sunday2pm.dayOfWeek)
        assertTrue("Study should be active on Sundays", TaskCategory.STUDY.isOptimalNotificationTime(sunday2pm))
    }

    @Test
    fun testCategoryParsing() {
        assertEquals(TaskCategory.WORK, TaskCategory.fromString("Work"))
        assertEquals(TaskCategory.WORK, TaskCategory.fromString("work"))
        assertEquals(TaskCategory.STUDY, TaskCategory.fromString("Study"))
        assertEquals(TaskCategory.STUDY, TaskCategory.fromString("study"))
        assertEquals(TaskCategory.PERSONAL, TaskCategory.fromString("Personal"))
        assertEquals(TaskCategory.HEALTH, TaskCategory.fromString("Health"))
        assertEquals(TaskCategory.GENERAL, TaskCategory.fromString("General"))
        assertEquals(TaskCategory.GENERAL, TaskCategory.fromString(null))
        assertEquals(TaskCategory.GENERAL, TaskCategory.fromString("unknown_category"))
    }

    @Test
    fun testSelectBestTaskForContext() {
        val workTask = TaskEntity(
            id = 1,
            dateKey = "2026-11-25",
            text = "Complete client report",
            category = "Work"
        )
        val studyTask = TaskEntity(
            id = 2,
            dateKey = "2026-11-25",
            text = "Study Chapter 4 Physics",
            category = "Study"
        )
        val generalTask = TaskEntity(
            id = 3,
            dateKey = "2026-11-25",
            text = "Buy groceries",
            category = "General"
        )

        val taskList = listOf(workTask, studyTask, generalTask)

        // Midday Wednesday (11:00 AM) -> Work task should be selected
        val wednesday11am = LocalDateTime.of(2026, 11, 25, 11, 0)
        val middaySelection = IntelligentReminderEngine.selectBestTask(taskList, wednesday11am, -1L)
        assertNotNull(middaySelection)
        assertEquals("Work task must be selected during 9-5 work hours", 1L, middaySelection?.id)

        // Evening Wednesday (7:30 PM) -> Study task should be selected, Work task must be ignored!
        val wednesday730pm = LocalDateTime.of(2026, 11, 25, 19, 30)
        val eveningSelection = IntelligentReminderEngine.selectBestTask(taskList, wednesday730pm, -1L)
        assertNotNull(eveningSelection)
        assertEquals("Study task must be selected in the evening", 2L, eveningSelection?.id)

        // Sunday 2:00 PM -> Study task should be selected, Work task ignored
        val sunday2pm = LocalDateTime.of(2026, 11, 29, 14, 0)
        val sundaySelection = IntelligentReminderEngine.selectBestTask(taskList, sunday2pm, -1L)
        assertNotNull(sundaySelection)
        assertEquals("Study task must be prioritized on Sunday", 2L, sundaySelection?.id)
    }

    @Test
    fun testSleepProtection() {
        val midnight = LocalDateTime.of(2026, 11, 25, 23, 30)
        assertFalse("Work must be inactive at midnight", TaskCategory.WORK.isOptimalNotificationTime(midnight))
        assertFalse("Study must be inactive at midnight", TaskCategory.STUDY.isOptimalNotificationTime(midnight))
        assertFalse("General must be inactive at midnight", TaskCategory.GENERAL.isOptimalNotificationTime(midnight))

        val early3am = LocalDateTime.of(2026, 11, 25, 3, 0)
        assertFalse("All categories must be quiet at 3 AM", TaskCategory.GENERAL.isOptimalNotificationTime(early3am))
    }

    @Test
    fun testPastTasksAreNeverSelected() {
        val today = LocalDate.of(2026, 11, 28)
        val todayKey = "2026-11-28"
        val pastDateKey = "2026-11-25"

        val pastTask = TaskEntity(
            id = 10,
            dateKey = pastDateKey,
            text = "Old past work task",
            category = "Work"
        )
        val todayTask = TaskEntity(
            id = 11,
            dateKey = todayKey,
            text = "Today's work task",
            category = "Work"
        )

        val wednesday10am = LocalDateTime.of(today, LocalTime.of(10, 0))

        // If only past task exists, selection must be null when todayKey is enforced
        val selectionWithPastOnly = IntelligentReminderEngine.selectBestTask(
            tasks = listOf(pastTask),
            nowLdt = wednesday10am,
            lastNotifiedId = -1L,
            todayKey = todayKey
        )
        assertNull("Past tasks must never be selected for notifications", selectionWithPastOnly)

        // If both exist, only today task can be selected
        val selectionWithBoth = IntelligentReminderEngine.selectBestTask(
            tasks = listOf(pastTask, todayTask),
            nowLdt = wednesday10am,
            lastNotifiedId = -1L,
            todayKey = todayKey
        )
        assertNotNull(selectionWithBoth)
        assertEquals(todayTask.id, selectionWithBoth?.id)
    }
}
