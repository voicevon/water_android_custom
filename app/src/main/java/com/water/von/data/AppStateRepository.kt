package com.water.von.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class StateUpdateEvent(
    val sensorId: Int,
    val stage: Int,
    val duration: Float,
    val pumpTime: Int,
    val elapsed: Int
)

/**
 * 全局实时状态仓库（用户端精简版），解耦 MqttService 与 UI / ViewModel 层。
 */
object AppStateRepository {

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _systemStatus = MutableStateFlow("offline")
    val systemStatus: StateFlow<String> = _systemStatus.asStateFlow()

    private val _stateUpdateFlow = MutableStateFlow<StateUpdateEvent?>(null)
    val stateUpdateFlow: StateFlow<StateUpdateEvent?> = _stateUpdateFlow.asStateFlow()

    private val _systemInfo = MutableStateFlow("未接收到数据\n---\n---")
    val systemInfo: StateFlow<String> = _systemInfo.asStateFlow()

    private val _latestLogChannel1 = MutableStateFlow<LogEntry?>(null)
    val latestLogChannel1: StateFlow<LogEntry?> = _latestLogChannel1.asStateFlow()

    private val _latestLogChannel2 = MutableStateFlow<LogEntry?>(null)
    val latestLogChannel2: StateFlow<LogEntry?> = _latestLogChannel2.asStateFlow()

    private val _latestLogChannel3 = MutableStateFlow<LogEntry?>(null)
    val latestLogChannel3: StateFlow<LogEntry?> = _latestLogChannel3.asStateFlow()

    private val _latestPhotoPath = MutableStateFlow<String?>(null)
    val latestPhotoPath: StateFlow<String?> = _latestPhotoPath.asStateFlow()

    private val _stationChineseName = MutableStateFlow("工厂之家")
    val stationChineseName: StateFlow<String> = _stationChineseName.asStateFlow()

    private val _stationEnglishName = MutableStateFlow("home")
    val stationEnglishName: StateFlow<String> = _stationEnglishName.asStateFlow()

    fun setConnected(connected: Boolean) {
        _isConnected.value = connected
    }

    fun setSystemStatus(status: String) {
        _systemStatus.value = status
    }

    fun setSystemInfo(info: String) {
        _systemInfo.value = info
    }

    fun setStateUpdate(event: StateUpdateEvent) {
        _stateUpdateFlow.value = event
    }

    fun updateChannelLog(channelId: Int, entry: LogEntry) {
        when (channelId) {
            1 -> _latestLogChannel1.value = entry
            2 -> _latestLogChannel2.value = entry
            3 -> _latestLogChannel3.value = entry
        }
    }

    fun setLatestPhotoPath(path: String?) {
        _latestPhotoPath.value = path
    }

    fun setStationNames(englishName: String, chineseName: String) {
        _stationEnglishName.value = englishName
        _stationChineseName.value = chineseName
    }
}
