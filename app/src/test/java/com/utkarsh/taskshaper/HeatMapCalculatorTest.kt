package com.utkarsh.taskshaper

import com.utkarsh.taskshaper.domain.calculations.HeatMapCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatMapCalculatorTest {

    @Test
    fun testEmptyDayHasZeroTotal() {
        val heatMap = HeatMapCalculator.calculateDayHeatMap(total = 0, done = 0)
        assertEquals(0, heatMap.total)
        assertEquals(0, heatMap.done)
        assertEquals(0f, heatMap.greenRatio, 0.001f)
    }

    @Test
    fun testAllDoneHasFullGreenRatio() {
        val heatMap = HeatMapCalculator.calculateDayHeatMap(total = 5, done = 5)
        assertEquals(5, heatMap.total)
        assertEquals(5, heatMap.done)
        assertEquals(1.0f, heatMap.greenRatio, 0.001f)
    }

    @Test
    fun testAllIncompleteHasZeroGreenRatio() {
        val heatMap = HeatMapCalculator.calculateDayHeatMap(total = 4, done = 0)
        assertEquals(4, heatMap.total)
        assertEquals(0, heatMap.done)
        assertEquals(0.0f, heatMap.greenRatio, 0.001f)
    }

    @Test
    fun testPartialDoneRatio() {
        val heatMap = HeatMapCalculator.calculateDayHeatMap(total = 10, done = 4)
        assertEquals(10, heatMap.total)
        assertEquals(4, heatMap.done)
        assertEquals(0.4f, heatMap.greenRatio, 0.001f)
    }

    @Test
    fun testHslToRgbValuesPureGreenAndRed() {
        // Red: H = 0, S = 100, L = 50 -> (255, 0, 0)
        val (r, g, b) = HeatMapCalculator.hslToRgbValues(0f, 100f, 50f)
        assertEquals(255, r)
        assertEquals(0, g)
        assertEquals(0, b)
    }

    @Test
    fun testPerceivedLuminance() {
        // Black has 0 luminance
        assertEquals(0f, HeatMapCalculator.perceivedLuminance(0, 0, 0), 0.001f)
        // White has 1.0 luminance
        assertEquals(1f, HeatMapCalculator.perceivedLuminance(255, 255, 255), 0.01f)
    }

    @Test
    fun testContrastTextColor() {
        // High saturation green/red text contrast calculation
        val heatMap = HeatMapCalculator.calculateDayHeatMap(total = 8, done = 8)
        // Contrast text must be black or white
        assertTrue(heatMap.textColor == 0xFF000000L || heatMap.textColor == 0xFFFFFFFFL)
    }
}
