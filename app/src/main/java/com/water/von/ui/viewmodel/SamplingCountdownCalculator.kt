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
 * 10 步采样流程三级倒计时纯计算器（与 water_relay SamplingController 算法对齐）
 */
object SamplingCountdownCalculator {

    fun calculate(
        stage: Int,
        durationMinutes: Float,
        pumpTimeSec: Int,
        elapsedSec: Int,
        restTimeSecOverride: Int? = null
    ): CountdownSpec {
        val safeElapsed = elapsedSec.coerceAtLeast(0)
        val safePump = pumpTimeSec.coerceAtLeast(0)

        var pumpMax = 0
        var pumpRemaining = 0
        if (stage == 3 || stage == 5 || stage == 7 || stage == 9) {
            pumpMax = safePump
            pumpRemaining = (safePump - safeElapsed).coerceAtLeast(0)
        }

        val midRestSec = restTimeSecOverride?.coerceAtLeast(0)
            ?: (((durationMinutes * 60f * 0.75f - 180f) - safePump * 3f) / 2f)
                .toInt()
                .coerceAtLeast(0)

        var restMax = 0
        var restRemaining = 0
        var allowNegativeRest = false
        if (stage == 2 || stage == 4 || stage == 6 || stage == 8 || stage == 10) {
            restMax = when (stage) {
                2 -> 180
                8 -> 180
                10 -> 600
                else -> midRestSec
            }
            allowNegativeRest = (stage == 8 || stage == 10)
            val rawRestRemaining = restMax - safeElapsed
            restRemaining = if (allowNegativeRest) rawRestRemaining else rawRestRemaining.coerceAtLeast(0)
        }

        var totalMax = 0
        var totalRemaining = 0
        if (stage in 2..9) {
            totalMax = 180 + safePump * 4 + midRestSec * 2 + 180
            totalRemaining = when (stage) {
                2 -> (180 - safeElapsed) + safePump * 4 + midRestSec * 2 + 180
                3 -> (safePump - safeElapsed) + safePump * 3 + midRestSec * 2 + 180
                4 -> (midRestSec - safeElapsed) + safePump * 3 + midRestSec + 180
                5 -> (safePump - safeElapsed) + safePump * 2 + midRestSec + 180
                6 -> (midRestSec - safeElapsed) + safePump * 2 + 180
                7 -> (safePump - safeElapsed) + safePump + 180
                8 -> (180 - safeElapsed) + safePump
                9 -> (safePump - safeElapsed)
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
        val stageElapsed = if (channel.stage == 8) {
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
            restTimeSecOverride = restOverride
        )
    }

    /**
     * 统一倒计时分钟取整：
     * - 非负秒数：向上取整 (sec + 59) / 60，保证“剩余分钟 <= 总计分钟”
     * - 负秒数（允许超时的 Stage 8/10）：向下取整，-1..-60s 显示 -1分，不以 0分 掩盖超时
     */
    fun formatMinutes(seconds: Int): Int {
        return if (seconds >= 0) {
            (seconds + 59) / 60
        } else {
            Math.floorDiv(seconds, 60)
        }
    }
}
