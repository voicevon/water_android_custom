package com.water.von.ui.viewmodel

import com.water.von.data.RelayChannelSnapshot

data class CountdownSpec(
    val pumpMax: Int = 0,
    val pumpRemaining: Int = 0,
    val restMax: Int = 0,
    val restRemaining: Int = 0,
    val allowNegativeRest: Boolean = false,
    val totalMax: Int = 0,
    val totalRemaining: Int = 0
)

/**
 * 11 步采样流程三级倒计时纯计算器（与 water_station / water_relay SamplingController 算法对齐）
 */
object SamplingCountdownCalculator {

    fun calculate(
        stage: Int,
        durationMinutes: Float,
        pumpTimeSec: Int,
        elapsedSec: Int,
        restTimeSecOverride: Int? = null,
        primeTimeSec: Int = 30
    ): CountdownSpec {
        val safeElapsed = elapsedSec.coerceAtLeast(0)
        val safePump = pumpTimeSec.coerceAtLeast(0)
        val safePrime = primeTimeSec.coerceAtLeast(0)

        var pumpMax = 0
        var pumpRemaining = 0
        when (stage) {
            3, 10 -> {
                pumpMax = safePrime
                pumpRemaining = (safePrime - safeElapsed).coerceAtLeast(0)
            }
            4, 6, 8 -> {
                pumpMax = safePump
                pumpRemaining = (safePump - safeElapsed).coerceAtLeast(0)
            }
        }

        val midRestSec = restTimeSecOverride?.coerceAtLeast(0)
            ?: (((durationMinutes * 60f * 0.75f - 180f - safePrime.toFloat()) - safePump * 3f) / 2f)
                .toInt()
                .coerceAtLeast(0)

        var restMax = 0
        var restRemaining = 0
        var allowNegativeRest = false
        if (stage == 2 || stage == 5 || stage == 7 || stage == 9 || stage == 11) {
            restMax = when (stage) {
                2 -> 180
                9 -> 180
                11 -> 600
                else -> midRestSec
            }
            allowNegativeRest = (stage == 9 || stage == 11)
            val rawRestRemaining = restMax - safeElapsed
            restRemaining = if (allowNegativeRest) rawRestRemaining else rawRestRemaining.coerceAtLeast(0)
        }

        var totalMax = 0
        var totalRemaining = 0
        if (stage in 2..10) {
            totalMax = 180 + safePrime * 2 + safePump * 3 + midRestSec * 2 + 180
            totalRemaining = when (stage) {
                2 -> (180 - safeElapsed) + safePrime * 2 + safePump * 3 + midRestSec * 2 + 180
                3 -> (safePrime - safeElapsed) + safePump * 3 + midRestSec * 2 + 180 + safePrime
                4 -> (safePump - safeElapsed) + safePump * 2 + midRestSec * 2 + 180 + safePrime
                5 -> (midRestSec - safeElapsed) + safePump * 2 + midRestSec + 180 + safePrime
                6 -> (safePump - safeElapsed) + safePump + midRestSec + 180 + safePrime
                7 -> (midRestSec - safeElapsed) + safePump + 180 + safePrime
                8 -> (safePump - safeElapsed) + 180 + safePrime
                9 -> (180 - safeElapsed) + safePrime
                10 -> (safePrime - safeElapsed)
                else -> 0
            }.coerceAtLeast(0)
        }

        return CountdownSpec(
            pumpMax = pumpMax,
            pumpRemaining = pumpRemaining,
            restMax = restMax,
            restRemaining = restRemaining,
            allowNegativeRest = allowNegativeRest,
            totalMax = totalMax,
            totalRemaining = totalRemaining
        )
    }

    /**
     * 基于 Relay 上报的相对时间戳（uptimeSeconds / stageStartSec / dryElapsedSec）
     * 与手机本地经过的单调时间差（localDeltaSec）实时重算指定通道的进度。
     */
    fun calculateFromChannel(
        channel: RelayChannelSnapshot,
        uptimeSeconds: Long,
        localDeltaSec: Int
    ): CountdownSpec {
        val safeDelta = localDeltaSec.coerceAtLeast(0)
        val stageElapsed = if (channel.stage == 9) {
            if (channel.detected) 0 else channel.dryElapsedSec + safeDelta
        } else {
            val baseElapsed = (uptimeSeconds - channel.stageStartSec).coerceAtLeast(0L).toInt()
            baseElapsed + safeDelta
        }

        val restOverride = if (channel.restTimeSec > 0 || channel.expectedDurSec == 0) {
            channel.restTimeSec
        } else {
            null
        }

        return calculate(
            stage = channel.stage,
            durationMinutes = channel.expectedDurSec / 60f,
            pumpTimeSec = channel.pumpWorkSec,
            elapsedSec = stageElapsed,
            restTimeSecOverride = restOverride,
            primeTimeSec = channel.primeWorkSec
        )
    }

    /**
     * 统一倒计时分钟取整：
     * - 非负秒数：向上取整 (sec + 59) / 60，保证“剩余分钟 <= 总计分钟”
     * - 负秒数（允许超时的 Stage 9/11）：向下取整，-1..-60s 显示 -1分，不以 0分 掩盖超时
     */
    fun formatMinutes(seconds: Int): Int {
        return if (seconds >= 0) {
            (seconds + 59) / 60
        } else {
            Math.floorDiv(seconds, 60)
        }
    }
}

/**
 * 样品瓶“软状态”纯计算与格式化工具（无 Android 依赖，便于单元测试）。
 * - 优先使用设备 NTP 真实时间戳与手机当前时间作差；
 * - 无有效 epoch 时降级使用固件上报的相对秒数 + 手机本地单调递增秒数；
 * - 满 12 小时 (43200s) 判定为“超时未取”。
 */
object BottleStatusFormatter {
    const val VALID_EPOCH_THRESHOLD_SEC = 1_700_000_000L
    const val OVERDUE_THRESHOLD_SEC = 12L * 3600L

    fun computeSampleAgeSec(
        hasSample: Boolean,
        lastSampleEpoch: Long,
        lastSampleAgeSec: Long,
        localDeltaSec: Int,
        nowEpochSec: Long
    ): Long? {
        if (!hasSample) return null
        val safeDelta = localDeltaSec.coerceAtLeast(0).toLong()
        if (lastSampleEpoch >= VALID_EPOCH_THRESHOLD_SEC && nowEpochSec >= VALID_EPOCH_THRESHOLD_SEC) {
            return (nowEpochSec - lastSampleEpoch).coerceAtLeast(0L)
        }
        if (lastSampleAgeSec >= 0L) {
            return (lastSampleAgeSec + safeDelta).coerceAtLeast(0L)
        }
        return null
    }

    fun isOverdue(ageSec: Long?): Boolean {
        return ageSec != null && ageSec >= OVERDUE_THRESHOLD_SEC
    }

    fun formatAgeShort(ageSec: Long?): String {
        if (ageSec == null || ageSec < 0L) return ""
        return when {
            ageSec < 60L -> "刚刚"
            ageSec < 3600L -> "${ageSec / 60L}分前"
            ageSec < 86400L -> {
                val tenths = (ageSec * 10L) / 3600L
                val whole = tenths / 10L
                val frac = tenths % 10L
                if (frac == 0L) "${whole}时前" else "${whole}.${frac}时前"
            }
            else -> "${ageSec / 86400L}天前"
        }
    }
}
