package com.water.von

import com.water.von.service.AlarmController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChemicalArrivalAlarmTest {

    @Test
    fun shouldTriggerChemicalArrival_handlesInitialAndReconnectBaseline() {
        assertFalse(AlarmController.shouldTriggerChemicalArrival(null, 1))
        for (stage in 2..10) {
            assertTrue(
                "Expected initial/reconnect stage $stage to trigger",
                AlarmController.shouldTriggerChemicalArrival(null, stage)
            )
        }
        assertFalse(AlarmController.shouldTriggerChemicalArrival(null, 11))
    }

    @Test
    fun shouldTriggerChemicalArrival_triggersOnceWhenEnteringActiveFromIdleOrFinished() {
        assertTrue(AlarmController.shouldTriggerChemicalArrival(1, 2))
        assertTrue(AlarmController.shouldTriggerChemicalArrival(1, 3))
        assertTrue(AlarmController.shouldTriggerChemicalArrival(11, 2))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(1, 11))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(11, 1))
    }

    @Test
    fun shouldTriggerChemicalArrival_doesNotRetriggerMidCycleOrOnCompletion() {
        assertFalse(AlarmController.shouldTriggerChemicalArrival(2, 2))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(2, 3))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(3, 4))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(9, 10))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(10, 11))
        assertFalse(AlarmController.shouldTriggerChemicalArrival(11, 11))
    }

    @Test
    fun formatArrivalSpeech_formatsEmptySingleAndMultipleChannels() {
        assertEquals("", AlarmController.formatArrivalSpeech(emptyList()))
        assertEquals("次氯酸钠来药了", AlarmController.formatArrivalSpeech(listOf(1)))
        assertEquals("次氯酸钠、铁盐来药了", AlarmController.formatArrivalSpeech(listOf(3, 1, 3)))
        assertEquals("次氯酸钠、碳源、铁盐来药了", AlarmController.formatArrivalSpeech(listOf(2, 3, 1)))
    }
}
