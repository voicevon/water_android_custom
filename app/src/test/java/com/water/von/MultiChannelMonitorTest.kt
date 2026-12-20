package com.water.von

import com.water.von.data.RelayChannelSnapshot
import com.water.von.ui.viewmodel.ActiveChannelFocusController
import com.water.von.ui.viewmodel.BottleStatusFormatter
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
                  "id": 1, "active": true, "stage": 4, "remark": "正在取头样",
                  "pump_on": true, "on_count": 1, "detected": true,
                  "expected_dur_sec": 5400, "pump_work_sec": 10, "prime_work_sec": 45, "rest_time_sec": 1905,
                  "stage_start_sec": 1196, "dry_elapsed_sec": 0
                },
                {
                  "id": 2, "active": true, "stage": 5, "remark": "第1次延时待命 (waiting_2)",
                  "pump_on": false, "on_count": 1, "detected": true,
                  "expected_dur_sec": 7200, "pump_work_sec": 10, "prime_work_sec": 30, "rest_time_sec": 2580,
                  "stage_start_sec": 1100, "dry_elapsed_sec": 0
                },
                {
                  "id": 3, "active": false, "stage": 1, "remark": "空闲等待",
                  "pump_on": false, "on_count": 0, "detected": false,
                  "expected_dur_sec": 2400, "pump_work_sec": 10, "rest_time_sec": 780,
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
        assertEquals(4, ch1.stage)
        assertTrue(ch1.pumpOn)
        assertEquals(45, ch1.primeWorkSec)
        assertEquals(1905, ch1.restTimeSec)

        assertTrue(ch2.active)
        assertEquals(5, ch2.stage)
        assertFalse(ch2.pumpOn)
        assertEquals(30, ch2.primeWorkSec)
        assertEquals(2580, ch2.restTimeSec)

        assertFalse(ch3.active)
        assertEquals(1, ch3.stage)
        assertEquals(30, ch3.primeWorkSec)
    }

    @Test
    fun calculateFromChannel_recalculatesAccuratelyAfterPhoneWakeup() {
        val ch2 = RelayChannelSnapshot(
            id = 2, active = true, stage = 5, detected = true,
            expectedDurSec = 5400, pumpWorkSec = 10, primeWorkSec = 40, restTimeSec = 1900,
            stageStartSec = 1000L, dryElapsedSec = 0
        )

        // Received at uptime=1100 (100s into Stage 5). Phone sleeps 300s and wakes up -> localDeltaSec=300
        val spec = SamplingCountdownCalculator.calculateFromChannel(
            channel = ch2,
            uptimeSeconds = 1100L,
            localDeltaSec = 300
        )
        // Total elapsed in stage 5 = 100 + 300 = 400s -> restRemaining = 1900 - 400 = 1500s
        assertEquals(1900, spec.restMax)
        assertEquals(1500, spec.restRemaining)
        // totalRemaining = 1500 + 20 + 1900 + 180 + 40 = 3640
        assertEquals(3640, spec.totalRemaining)
    }

    @Test
    fun calculateFromChannel_stage9CountsDownOnlyWhenDry() {
        val wetStage9 = RelayChannelSnapshot(
            id = 1, active = true, stage = 9, detected = true,
            expectedDurSec = 5400, pumpWorkSec = 10, primeWorkSec = 30, restTimeSec = 1905,
            stageStartSec = 500L, dryElapsedSec = 0
        )
        val wetSpec = SamplingCountdownCalculator.calculateFromChannel(wetStage9, uptimeSeconds = 900L, localDeltaSec = 20)
        assertEquals(180, wetSpec.restRemaining)

        val dryStage9 = wetStage9.copy(detected = false, dryElapsedSec = 40)
        val drySpec = SamplingCountdownCalculator.calculateFromChannel(dryStage9, uptimeSeconds = 900L, localDeltaSec = 20)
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

    @Test
    fun parseBottleSampleFields_andFormatAgeAndOverdueBoundary() {
        val json = """
            {
              "uptime_seconds": 500,
              "ble_connected": true,
              "sensors": [
                {
                  "id": 1, "active": false, "stage": 1, "remark": "空闲等待",
                  "has_sample": true, "last_sample_epoch": 1797600000, "last_sample_age_sec": 7200
                },
                {
                  "id": 2, "active": false, "stage": 1, "remark": "空闲等待"
                },
                {
                  "id": 3, "active": false, "stage": 1, "remark": "空闲等待",
                  "has_sample": true, "last_sample_epoch": 0, "last_sample_age_sec": 600
                }
              ]
            }
        """.trimIndent()
        val snap = RelayStatusParser.parse(json, receivedAtElapsedMs = 1_000L)!!
        assertTrue(snap.channels[1]!!.hasSample)
        assertEquals(1797600000L, snap.channels[1]!!.lastSampleEpoch)
        assertEquals(7200L, snap.channels[1]!!.lastSampleAgeSec)
        assertFalse(snap.channels[2]!!.hasSample)
        assertEquals(0L, snap.channels[2]!!.lastSampleEpoch)
        assertEquals(-1L, snap.channels[2]!!.lastSampleAgeSec)

        // NTP epoch preferred
        val ageFromEpoch = BottleStatusFormatter.computeSampleAgeSec(
            hasSample = true,
            lastSampleEpoch = 1797600000L,
            lastSampleAgeSec = 100L,
            localDeltaSec = 50,
            nowEpochSec = 1797603600L
        )
        assertEquals(3600L, ageFromEpoch)

        // Fallback to relative age + local delta when epoch missing
        val ageFromFallback = BottleStatusFormatter.computeSampleAgeSec(
            hasSample = true,
            lastSampleEpoch = 0L,
            lastSampleAgeSec = 600L,
            localDeltaSec = 120,
            nowEpochSec = 1797603600L
        )
        assertEquals(720L, ageFromFallback)

        // Empty bottle -> null
        assertNull(BottleStatusFormatter.computeSampleAgeSec(false, 1797600000L, 100L, 0, 1797603600L))

        // 12h overdue boundary (43199s vs 43200s)
        assertFalse(BottleStatusFormatter.isOverdue(43199L))
        assertTrue(BottleStatusFormatter.isOverdue(43200L))
        assertFalse(BottleStatusFormatter.isOverdue(null))

        // Formatting buckets
        assertEquals("刚刚", BottleStatusFormatter.formatAgeShort(15L))
        assertEquals("12分前", BottleStatusFormatter.formatAgeShort(720L))
        assertEquals("3时前", BottleStatusFormatter.formatAgeShort(10800L))
        assertEquals("3.5时前", BottleStatusFormatter.formatAgeShort(12600L))
        assertEquals("2天前", BottleStatusFormatter.formatAgeShort(172800L))
        assertEquals("", BottleStatusFormatter.formatAgeShort(null))
    }
}
