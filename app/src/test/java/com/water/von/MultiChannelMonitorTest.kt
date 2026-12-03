package com.water.von

import com.water.von.data.RelayChannelSnapshot
import com.water.von.ui.viewmodel.ActiveChannelFocusController
import com.water.von.ui.viewmodel.SamplingCountdownCalculator
import com.water.von.utils.RelayStatusParser
import org.junit.Assert.*
import org.junit.Test

class MultiChannelMonitorTest {

    @Test
    fun parseThreeChannelSnapshot_preservesConcurrentActiveStates() {
        val json = """
            {
              "uptime_seconds": 1200,
              "ble_connected": true,
              "bus_v5": 5.02,
              "bus_v5_ok": true,
              "sensors": [
                {
                  "id": 1, "active": true, "stage": 3, "remark": "正在取头样",
                  "pump_on": true, "on_count": 1, "detected": true,
                  "expected_dur_sec": 5400, "pump_work_sec": 10, "rest_time_sec": 1920,
                  "stage_start_sec": 1196, "dry_elapsed_sec": 0
                },
                {
                  "id": 2, "active": true, "stage": 4, "remark": "第1次延时待命 (waiting_2)",
                  "pump_on": false, "on_count": 1, "detected": true,
                  "expected_dur_sec": 7200, "pump_work_sec": 10, "rest_time_sec": 2595,
                  "stage_start_sec": 1100, "dry_elapsed_sec": 0
                },
                {
                  "id": 3, "active": false, "stage": 1, "remark": "空闲等待",
                  "pump_on": false, "on_count": 0, "detected": false,
                  "expected_dur_sec": 2400, "pump_work_sec": 10, "rest_time_sec": 795,
                  "stage_start_sec": 0, "dry_elapsed_sec": 0
                }
              ]
            }
        """.trimIndent()

        val snap = RelayStatusParser.parse(json, receivedAtElapsedMs = 50_000L)
        assertNotNull(snap)
        snap!!
        assertEquals(1200L, snap.uptimeSeconds)
        assertTrue(snap.bleConnected)
        assertEquals(50_000L, snap.receivedAtElapsedMs)

        val ch1 = snap.channels[1]!!
        val ch2 = snap.channels[2]!!
        val ch3 = snap.channels[3]!!

        assertTrue(ch1.active)
        assertEquals(3, ch1.stage)
        assertTrue(ch1.pumpOn)
        assertEquals(1920, ch1.restTimeSec)

        assertTrue(ch2.active)
        assertEquals(4, ch2.stage)
        assertFalse(ch2.pumpOn)
        assertEquals(2595, ch2.restTimeSec)

        assertFalse(ch3.active)
        assertEquals(1, ch3.stage)
    }

    @Test
    fun calculateFromChannel_recalculatesAccuratelyAfterPhoneWakeup() {
        val ch2 = RelayChannelSnapshot(
            id = 2, active = true, stage = 4, detected = true,
            expectedDurSec = 5400, pumpWorkSec = 10, restTimeSec = 1920,
            stageStartSec = 1000L, dryElapsedSec = 0
        )

        // Received at uptime=1100 (100s into Stage 4). Phone sleeps 300s and wakes up -> localDeltaSec=300
        val spec = SamplingCountdownCalculator.calculateFromChannel(
            channel = ch2,
            uptimeSeconds = 1100L,
            localDeltaSec = 300
        )
        // Total elapsed in stage 4 = 100 + 300 = 400s -> restRemaining = 1920 - 400 = 1520s
        assertEquals(1920, spec.restMax)
        assertEquals(1520, spec.restRemaining)
        // totalRemaining = 1520 + 30 + 1920 + 180 = 3650
        assertEquals(3650, spec.totalRemaining)
    }

    @Test
    fun calculateFromChannel_stage8CountsDownOnlyWhenDry() {
        val wetStage8 = RelayChannelSnapshot(
            id = 1, active = true, stage = 8, detected = true,
            expectedDurSec = 5400, pumpWorkSec = 10, restTimeSec = 1920,
            stageStartSec = 500L, dryElapsedSec = 0
        )
        val wetSpec = SamplingCountdownCalculator.calculateFromChannel(wetStage8, uptimeSeconds = 900L, localDeltaSec = 20)
        assertEquals(180, wetSpec.restRemaining)

        val dryStage8 = wetStage8.copy(detected = false, dryElapsedSec = 40)
        val drySpec = SamplingCountdownCalculator.calculateFromChannel(dryStage8, uptimeSeconds = 900L, localDeltaSec = 20)
        assertEquals(120, drySpec.restRemaining)
    }

    @Test
    fun focusController_rotatesEvery3SecondsAndSupports10SecondManualPin() {
        val ctrl = ActiveChannelFocusController(rotateIntervalMs = 3_000L, manualPinDurationMs = 10_000L)
        val active = listOf(1, 2)

        // t=0: starts at channel 1, auto-rotating
        val d0 = ctrl.evaluate(active, 0L)
        assertEquals(1, d0.focusedChannelId)
        assertTrue(d0.isAutoRotating)
        assertEquals(0, d0.pinRemainingSec)

        // t=2999: still channel 1
        assertEquals(1, ctrl.evaluate(active, 2_999L).focusedChannelId)

        // t=3000: rotates to channel 2
        assertEquals(2, ctrl.evaluate(active, 3_000L).focusedChannelId)

        // t=6000: rotates back to channel 1
        assertEquals(1, ctrl.evaluate(active, 6_000L).focusedChannelId)

        // User taps channel 3 at t=7000 -> pinned for 10s (until 17000)
        ctrl.pinChannel(3, 7_000L)
        val pinned = ctrl.evaluate(active, 7_500L)
        assertEquals(3, pinned.focusedChannelId)
        assertFalse(pinned.isAutoRotating)
        assertEquals(10, pinned.pinRemainingSec)

        // t=16900: still pinned on channel 3 (1s left)
        val pinnedLate = ctrl.evaluate(active, 16_900L)
        assertEquals(3, pinnedLate.focusedChannelId)
        assertEquals(1, pinnedLate.pinRemainingSec)

        // t=17000: pin expires -> resumes auto-rotation among active channels
        val resumed = ctrl.evaluate(active, 17_000L)
        assertTrue(resumed.focusedChannelId in active)
        assertTrue(resumed.isAutoRotating)
        assertEquals(0, resumed.pinRemainingSec)
    }
}
