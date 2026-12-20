package com.water.von.utils

import com.water.von.data.RelayChannelSnapshot
import com.water.von.data.RelaySystemSnapshot
import org.json.JSONObject

/**
 * 解析 water_relay 发布的 water/{station}/system/status 全量 JSON 快照。
 * 保持纯逻辑无 Android 依赖，便于单元测试直接验证跨端协议一致性。
 */
object RelayStatusParser {

    fun parse(jsonText: String, receivedAtElapsedMs: Long): RelaySystemSnapshot? {
        return try {
            val root = JSONObject(jsonText)
            val uptimeSeconds = root.optLong("uptime_seconds", 0L).coerceAtLeast(0L)
            val bleConnected = root.optBoolean("ble_connected", false)
            val sensorsArr = root.optJSONArray("sensors") ?: return null

            val map = RelaySystemSnapshot.defaultChannels().toMutableMap()
            for (i in 0 until sensorsArr.length()) {
                val obj = sensorsArr.optJSONObject(i) ?: continue
                val id = obj.optInt("id", i + 1)
                if (id !in 1..3) continue
                val stage = obj.optInt("stage", 1).coerceIn(1, 11)
                val active = obj.optBoolean("active", stage in 2..10)
                map[id] = RelayChannelSnapshot(
                    id = id,
                    active = active,
                    stage = stage,
                    remark = obj.optString("remark", defaultRemark(stage)),
                    pumpOn = obj.optBoolean("pump_on", false),
                    onCount = obj.optInt("on_count", 0),
                    detected = obj.optBoolean("detected", false),
                    expectedDurSec = obj.optInt("expected_dur_sec", 0).coerceAtLeast(0),
                    pumpWorkSec = obj.optInt("pump_work_sec", 10).coerceAtLeast(0),
                    primeWorkSec = obj.optInt("prime_work_sec", 30).coerceAtLeast(0),
                    restTimeSec = obj.optInt("rest_time_sec", 0).coerceAtLeast(0),
                    stageStartSec = obj.optLong("stage_start_sec", 0L).coerceAtLeast(0L),
                    dryElapsedSec = obj.optInt("dry_elapsed_sec", 0).coerceAtLeast(0),
                    hasSample = obj.optBoolean("has_sample", false),
                    lastSampleEpoch = obj.optLong("last_sample_epoch", 0L).coerceAtLeast(0L),
                    lastSampleAgeSec = obj.optLong("last_sample_age_sec", -1L)
                )
            }

            RelaySystemSnapshot(
                uptimeSeconds = uptimeSeconds,
                bleConnected = bleConnected,
                receivedAtElapsedMs = receivedAtElapsedMs,
                hasReceivedData = true,
                channels = map
            )
        } catch (_: Exception) {
            null
        }
    }

    fun defaultRemark(stage: Int): String = when (stage) {
        1 -> "空闲等待"
        2 -> "待稳准备"
        3 -> "正在润管预抽"
        4 -> "正在取头样"
        5 -> "第1次延时待命"
        6 -> "正在取中样"
        7 -> "第2次延时待命"
        8 -> "正在取尾样"
        9 -> "采样完成等待排空"
        10 -> "正在进行管道排空"
        11 -> "采样流程结束"
        else -> "未知状态"
    }
}
