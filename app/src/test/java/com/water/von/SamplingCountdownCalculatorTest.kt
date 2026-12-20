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
    fun stage3_primeStageUsesPrimeTimeAndComputesTotalRemaining() {
        // duration=90min, pump=10, prime=30
        // midRest = ((5400*0.75 - 180 - 30) - 30) / 2 = (4050 - 240) / 2 = 1905
        // totalMax = 180 + 60 + 30 + 3810 + 180 = 4260
        // stage 3 elapsed=10 -> pumpRem=20, totalRem = 20 + 30 + 3810 + 180 + 30 = 4070
        val spec = SamplingCountdownCalculator.calculate(
            stage = 3,
            durationMinutes = 90f,
            pumpTimeSec = 10,
            elapsedSec = 10,
            primeTimeSec = 30
        )
        assertEquals(30, spec.pumpMax)
        assertEquals(20, spec.pumpRemaining)
        assertEquals(0, spec.restMax)
        assertEquals(4260, spec.totalMax)
        assertEquals(4070, spec.totalRemaining)
    }

    @Test
    fun stage4_headSampleUsesPumpTimeAndComputesTotalRemaining() {
        // midRest = 1905, totalMax = 4260
        // stage 4 elapsed=4 -> pumpRem=6, totalRem = 6 + 20 + 3810 + 180 + 30 = 4046
        val spec = SamplingCountdownCalculator.calculate(
            stage = 4,
            durationMinutes = 90f,
            pumpTimeSec = 10,
            elapsedSec = 4,
            primeTimeSec = 30
        )
        assertEquals(10, spec.pumpMax)
        assertEquals(6, spec.pumpRemaining)
        assertEquals(0, spec.restMax)
        assertEquals(4260, spec.totalMax)
        assertEquals(4046, spec.totalRemaining)
    }

    @Test
    fun stage9_andStage11_allowNegativeRestCountdown() {
        val s9 = SamplingCountdownCalculator.calculate(stage = 9, durationMinutes = 60f, pumpTimeSec = 10, elapsedSec = 200)
        assertEquals(180, s9.restMax)
        assertEquals(-20, s9.restRemaining)
        assertTrue(s9.allowNegativeRest)

        val s11 = SamplingCountdownCalculator.calculate(stage = 11, durationMinutes = 60f, pumpTimeSec = 10, elapsedSec = 650)
        assertEquals(600, s11.restMax)
        assertEquals(-50, s11.restRemaining)
        assertTrue(s11.allowNegativeRest)
        assertEquals(0, s11.totalMax)
    }

    @Test
    fun stage10_drainUsesPrimeTimeAndClampsNegativeElapsed() {
        val spec = SamplingCountdownCalculator.calculate(
            stage = 10,
            durationMinutes = 60f,
            pumpTimeSec = 15,
            elapsedSec = -10,
            primeTimeSec = 45
        )
        assertEquals(45, spec.pumpMax)
        assertEquals(45, spec.pumpRemaining)
        assertEquals(45, spec.totalRemaining)
    }

    @Test
    fun nonNegativeStages_clampRestRemainingToZero() {
        val s2 = SamplingCountdownCalculator.calculate(stage = 2, durationMinutes = 90f, pumpTimeSec = 10, elapsedSec = 250)
        assertFalse(s2.allowNegativeRest)
        assertEquals(0, s2.restRemaining)

        val s5 = SamplingCountdownCalculator.calculate(stage = 5, durationMinutes = 90f, pumpTimeSec = 10, elapsedSec = 5000)
        assertFalse(s5.allowNegativeRest)
        assertEquals(0, s5.restRemaining)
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
