package com.water.von.ui.viewmodel

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.water.von.data.AppPreferences
import com.water.von.data.AppStateRepository
import com.water.von.data.RelaySamplingParams
import com.water.von.data.RelaySystemSnapshot
import com.water.von.service.MqttService
import com.water.von.utils.MqttTopics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

data class ChannelMonitorUiState(
    val id: Int,
    val name: String,
    val active: Boolean = false,
    val detected: Boolean = false,
    val pumpOn: Boolean = false,
    val stage: Int = 1,
    val stageIndex: Int = 0,
    val remark: String = "空闲等待",
    val countdown: CountdownSpec = CountdownSpec(),
    val hasSample: Boolean = false,
    val sampleAgeSec: Long? = null,
    val isSampleOverdue: Boolean = false,
    val sampleAgeText: String = ""
)

data class FocusDecision(
    val focusedChannelId: Int,
    val isAutoRotating: Boolean,
    val pinRemainingSec: Int
)

/**
 * 纯逻辑多通道焦点轮播控制器：
 * - 单路活跃：常显该通道
 * - 多路活跃：每 3 秒自动切换至下一活跃通道
 * - 手动点击卡片：临时插队锁定 10 秒，超时后自动恢复 3 秒轮播
 */
class ActiveChannelFocusController(
    private val rotateIntervalMs: Long = 3_000L,
    private val manualPinDurationMs: Long = 10_000L
) {
    private var pinnedChannelId: Int? = null
    private var pinUntilElapsedMs: Long = 0L
    private var rotateCursor: Int = 0
    private var lastRotateElapsedMs: Long = 0L
    private var lastActiveList: List<Int> = emptyList()

    fun pinChannel(channelId: Int, nowElapsedMs: Long) {
        pinnedChannelId = channelId
        pinUntilElapsedMs = nowElapsedMs + manualPinDurationMs
    }

    fun evaluate(activeChannelIds: List<Int>, nowElapsedMs: Long): FocusDecision {
        val pinned = pinnedChannelId
        if (pinned != null) {
            val remainingMs = pinUntilElapsedMs - nowElapsedMs
            if (remainingMs > 0L) {
                val remSec = ((remainingMs + 999L) / 1000L).toInt()
                return FocusDecision(
                    focusedChannelId = pinned,
                    isAutoRotating = false,
                    pinRemainingSec = remSec
                )
            } else {
                pinnedChannelId = null
                pinUntilElapsedMs = 0L
                lastRotateElapsedMs = nowElapsedMs
            }
        }

        if (activeChannelIds.isEmpty()) {
            rotateCursor = 0
            lastRotateElapsedMs = nowElapsedMs
            lastActiveList = emptyList()
            return FocusDecision(focusedChannelId = 1, isAutoRotating = false, pinRemainingSec = 0)
        }

        if (activeChannelIds.size == 1) {
            rotateCursor = 0
            lastRotateElapsedMs = nowElapsedMs
            lastActiveList = activeChannelIds
            return FocusDecision(
                focusedChannelId = activeChannelIds[0],
                isAutoRotating = false,
                pinRemainingSec = 0
            )
        }

        if (activeChannelIds != lastActiveList) {
            val prevFocused = lastActiveList.getOrNull(rotateCursor)
            val newIdx = if (prevFocused != null) activeChannelIds.indexOf(prevFocused) else -1
            rotateCursor = if (newIdx >= 0) newIdx else 0
            lastRotateElapsedMs = nowElapsedMs
            lastActiveList = activeChannelIds
        } else if (nowElapsedMs - lastRotateElapsedMs >= rotateIntervalMs) {
            val steps = ((nowElapsedMs - lastRotateElapsedMs) / rotateIntervalMs).toInt().coerceAtLeast(1)
            rotateCursor = (rotateCursor + steps) % activeChannelIds.size
            lastRotateElapsedMs = nowElapsedMs
        }

        return FocusDecision(
            focusedChannelId = activeChannelIds[rotateCursor],
            isAutoRotating = true,
            pinRemainingSec = 0
        )
    }
}

/**
 * 主监控页面 ViewModel
 * 维护 3 路独立采样状态机副本，基于相对时间戳 + 单调时钟实时重算进度条，并驱动多路 3 秒轮播。
 */
class MonitorViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        val CHANNEL_NAMES: Map<Int, String> = mapOf(
            1 to "次氯酸钠",
            2 to "碳源",
            3 to "铁盐"
        )
    }

    private val prefs = AppPreferences.getInstance(application)
    private val focusController = ActiveChannelFocusController()

    val isConnected: StateFlow<Boolean> = AppStateRepository.isConnected
    val stationEnglishName: StateFlow<String> = AppStateRepository.stationEnglishName
    val latestPhotoPath = AppStateRepository.latestPhotoPath

    private val _isTakingPhoto = MutableStateFlow(false)
    val isTakingPhoto: StateFlow<Boolean> = _isTakingPhoto.asStateFlow()

    private val _photoReloadVersion = MutableStateFlow(0L)
    val photoReloadVersion: StateFlow<Long> = _photoReloadVersion.asStateFlow()

    private var timeoutJob: Job? = null

    private val _channelsUiState = MutableStateFlow(defaultUiChannels())
    val channelsUiState: StateFlow<Map<Int, ChannelMonitorUiState>> = _channelsUiState.asStateFlow()

    private val _focusDecision = MutableStateFlow(FocusDecision(1, false, 0))
    val focusDecision: StateFlow<FocusDecision> = _focusDecision.asStateFlow()

    private val _hasReceivedData = MutableStateFlow(false)
    val hasReceivedData: StateFlow<Boolean> = _hasReceivedData.asStateFlow()

    init {
        viewModelScope.launch {
            AppStateRepository.photoArrivedEvent.collect {
                _isTakingPhoto.value = false
                timeoutJob?.cancel()
                _photoReloadVersion.value += 1L
            }
        }

        viewModelScope.launch {
            AppStateRepository.relaySnapshot.collect { snapshot ->
                recomputeNow(snapshot, SystemClock.elapsedRealtime())
            }
        }
    }

    /**
     * 手机休眠唤醒或切回前台时立即调用，按单调时钟差重算所有通道进度条并刷新界面
     */
    fun onResumeRefresh() {
        recomputeNow(AppStateRepository.relaySnapshot.value, SystemClock.elapsedRealtime())
    }

    /**
     * 用户点击顶部某张药液卡片：临时插队查看该通道 10 秒，超时后自动恢复 3 秒轮播
     */
    fun onCardClicked(channelId: Int) {
        if (channelId !in 1..3) return
        val now = SystemClock.elapsedRealtime()
        focusController.pinChannel(channelId, now)
        recomputeNow(AppStateRepository.relaySnapshot.value, now)
    }

    private fun recomputeNow(snapshot: RelaySystemSnapshot, nowElapsedMs: Long) {
        _hasReceivedData.value = snapshot.hasReceivedData
        val localDeltaSec = if (snapshot.hasReceivedData && snapshot.receivedAtElapsedMs > 0L) {
            ((nowElapsedMs - snapshot.receivedAtElapsedMs) / 1000L).toInt().coerceAtLeast(0)
        } else {
            0
        }

        val updated = LinkedHashMap<Int, ChannelMonitorUiState>(3)
        val activeIds = ArrayList<Int>(3)
        val nowEpochSec = System.currentTimeMillis() / 1000L
        for (id in 1..3) {
            val ch = snapshot.channels[id]
            if (ch == null || !snapshot.hasReceivedData) {
                updated[id] = ChannelMonitorUiState(id = id, name = CHANNEL_NAMES[id] ?: "通道$id")
            } else {
                val spec = SamplingCountdownCalculator.calculateFromChannel(
                    channel = ch,
                    uptimeSeconds = snapshot.uptimeSeconds,
                    localDeltaSec = localDeltaSec
                )
                val sampleAge = BottleStatusFormatter.computeSampleAgeSec(
                    hasSample = ch.hasSample,
                    lastSampleEpoch = ch.lastSampleEpoch,
                    lastSampleAgeSec = ch.lastSampleAgeSec,
                    localDeltaSec = localDeltaSec,
                    nowEpochSec = nowEpochSec
                )
                val overdue = BottleStatusFormatter.isOverdue(sampleAge)
                val ageText = BottleStatusFormatter.formatAgeShort(sampleAge)
                if (ch.active) activeIds.add(id)
                updated[id] = ChannelMonitorUiState(
                    id = id,
                    name = CHANNEL_NAMES[id] ?: "通道$id",
                    active = ch.active,
                    detected = ch.detected,
                    pumpOn = ch.pumpOn,
                    stage = ch.stage,
                    stageIndex = (ch.stage - 1).coerceIn(0, 10),
                    remark = ch.remark,
                    countdown = spec,
                    hasSample = ch.hasSample,
                    sampleAgeSec = sampleAge,
                    isSampleOverdue = overdue,
                    sampleAgeText = ageText
                )
            }
        }

        _channelsUiState.value = updated
        _focusDecision.value = focusController.evaluate(activeIds, nowElapsedMs)
    }

    fun getLocalSamplingParams(): RelaySamplingParams = prefs.getRelaySamplingParams()

    /**
     * 更新单路药液的卸载时长与水泵时长并保存至本地，
     * 随后通过单条 JSON MQTT 消息 (water/{station}/config/params) 下发全部 6 个参数。
     * @return 是否已连接并成功加入发送队列
     */
    fun saveAndPublishChannelParams(channelId: Int, durationMin: Int, pumpSec: Int): Boolean {
        val idx = channelId - 1
        if (idx !in 0..2) return false
        val current = prefs.getRelaySamplingParams()
        val durations = current.durationMinutes.toMutableList()
        val pumps = current.pumpTimeSeconds.toMutableList()
        durations[idx] = RelaySamplingParams.clampDuration(idx, durationMin)
        pumps[idx] = pumpSec.coerceIn(RelaySamplingParams.MIN_PUMP_SEC, RelaySamplingParams.MAX_PUMP_SEC)
        val updated = current.copy(durationMinutes = durations, pumpTimeSeconds = pumps)
        prefs.saveRelaySamplingParams(updated)
        if (!isConnected.value) return false

        MqttService.publish(
            topic = MqttTopics.CONFIG_PARAMS_TOPIC,
            payload = updated.toConfigParamsJson(),
            qos = 1,
            retained = false
        )
        return true
    }

    /**
     * 下发“标记已取瓶”指令，清空现场设备对应通道的样品瓶有样状态
     * @return 是否已连接并成功加入发送队列
     */
    fun clearBottleSample(channelId: Int): Boolean {
        if (channelId !in 1..3 || !isConnected.value) return false
        val payload = JSONObject().apply {
            put("target", "relay")
            put("action", "clear_bottle")
            put("ch", channelId)
        }.toString()
        MqttService.publish(
            topic = MqttTopics.CMD_TOPIC,
            payload = payload,
            qos = 1,
            retained = false
        )
        return true
    }

    fun takePhoto(): Boolean {
        if (!isConnected.value || _isTakingPhoto.value) return false
        _isTakingPhoto.value = true

        val jsonPayload = JSONObject().apply {
            put("target", "camera")
            put("action", "capture")
        }.toString()
        MqttService.publish(MqttTopics.CMD_TOPIC, jsonPayload)

        timeoutJob?.cancel()
        timeoutJob = viewModelScope.launch {
            delay(15_000L)
            if (_isTakingPhoto.value) _isTakingPhoto.value = false
        }
        return true
    }

    private fun defaultUiChannels(): Map<Int, ChannelMonitorUiState> = mapOf(
        1 to ChannelMonitorUiState(id = 1, name = CHANNEL_NAMES[1]!!),
        2 to ChannelMonitorUiState(id = 2, name = CHANNEL_NAMES[2]!!),
        3 to ChannelMonitorUiState(id = 3, name = CHANNEL_NAMES[3]!!)
    )
}
