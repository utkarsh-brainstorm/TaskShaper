package com.utkarsh.taskshaper

import com.utkarsh.taskshaper.domain.models.DayTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class DayTaskStatusTest {

    @Test
    fun testDayTaskStatusProperties() {
        val today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val status = DayTaskStatus(dateKey = today, totalTasks = 5, doneTasks = 3)

        assertEquals(today, status.dateKey)
        assertEquals(5, status.totalTasks)
        assertEquals(3, status.doneTasks)
    }

    @Test
    fun testDayTaskStatusZeroTasks() {
        val status = DayTaskStatus(dateKey = "2026-11-22", totalTasks = 0, doneTasks = 0)
        assertEquals(0, status.totalTasks)
        assertEquals(0, status.doneTasks)
    }

    @Test
    fun testDayTaskStatusAllDone() {
        val status = DayTaskStatus(dateKey = "2026-11-22", totalTasks = 4, doneTasks = 4)
        assertEquals(status.totalTasks, status.doneTasks)
    }
}
