package com.water.von

import com.water.von.ui.viewmodel.SamplingCountdownCalculator
import org.junit.Assert.*
import org.junit.Test

class SamplingCountdownCalculatorTest {

    @Test
    fun stage1_idleProducesAllZeroCountdowns() {
        val spec = SamplingCountdownCalculator.calculate(stage = 1, durationMinutes = 90f, pumpTimeSec = 10, elapsedSec = 5)
        assertEquals(0, spec.pumpMax)
        assertEquals(0, spec.restMax)
        assertEquals(0, spec.totalMax)
    }

    @Test
    fun stage3_pumpStageComputesPumpAndTotalRemaining() {
        // duration=90min -> midRest = ((5400*0.75 - 180) - 30) / 2 = (4050 - 210) / 2 = 1920
        // totalMax = 180 + 40 + 3840 + 180 = 4240
        // stage 3 elapsed=4 -> pumpRem=6, totalRem = 6 + 30 + 3840 + 180 = 4056
        val spec = SamplingCountdownCalculator.calculate(stage = 3, durationMinutes = 90f, pumpTimeSec = 10, elapsedSec = 4)
        assertEquals(10, spec.pumpMax)
        assertEquals(6, spec.pumpRemaining)
        assertEquals(0, spec.restMax)
        assertEquals(4240, spec.totalMax)
        assertEquals(4056, spec.totalRemaining)
    }

    @Test
    fun stage8_andStage10_allowNegativeRestCountdown() {
        val s8 = SamplingCountdownCalculator.calculate(stage = 8, durationMinutes = 60f, pumpTimeSec = 10, elapsedSec = 200)
        assertEquals(180, s8.restMax)
        assertEquals(-20, s8.restRemaining)
        assertTrue(s8.allowNegativeRest)

        val s10 = SamplingCountdownCalculator.calculate(stage = 10, durationMinutes = 60f, pumpTimeSec = 10, elapsedSec = 650)
        assertEquals(600, s10.restMax)
        assertEquals(-50, s10.restRemaining)
        assertTrue(s10.allowNegativeRest)
        assertEquals(0, s10.totalMax)
    }

    @Test
    fun negativeElapsed_isClampedToZero() {
        val spec = SamplingCountdownCalculator.calculate(stage = 9, durationMinutes = 60f, pumpTimeSec = 15, elapsedSec = -10)
        assertEquals(15, spec.pumpRemaining)
        assertEquals(15, spec.totalRemaining)
    }

    @Test
    fun nonNegativeStages_clampRestRemainingToZero() {
        val s2 = SamplingCountdownCalculator.calculate(stage = 2, durationMinutes = 90f, pumpTimeSec = 10, elapsedSec = 250)
        assertFalse(s2.allowNegativeRest)
        assertEquals(0, s2.restRemaining)

        val s4 = SamplingCountdownCalculator.calculate(stage = 4, durationMinutes = 90f, pumpTimeSec = 10, elapsedSec = 5000)
        assertFalse(s4.allowNegativeRest)
        assertEquals(0, s4.restRemaining)
    }

    @Test
    fun formatMinutes_preventsRemainingExceedingMaxAndFormatsOverdue() {
        assertEquals(71, SamplingCountdownCalculator.formatMinutes(4240))
        assertEquals(71, SamplingCountdownCalculator.formatMinutes(4201))
        assertEquals(44, SamplingCountdownCalculator.formatMinutes(2595))
        assertEquals(0, SamplingCountdownCalculator.formatMinutes(0))
        assertEquals(-1, SamplingCountdownCalculator.formatMinutes(-20))
        assertEquals(-1, SamplingCountdownCalculator.formatMinutes(-60))
        assertEquals(-2, SamplingCountdownCalculator.formatMinutes(-61))
    }
}
