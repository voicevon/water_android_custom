package com.water.von.utils

import com.water.von.data.AppStateRepository

/**
 * MQTT 主题集中管理（统一 6 主题四段式：w/{station}/up|down/{noun}）
 * PREFIX 动态读取 AppStateRepository.stationEnglishName，支持多站点切换
 */
object MqttTopics {
    /** 动态前缀：w/{stationName}，默认 w/home */
    val PREFIX: String
        get() = "w/${AppStateRepository.stationEnglishName.value}"

    // 上行主题（Uplink）
    val SYSTEM_STATUS: String get() = "$PREFIX/up/status"
    val PHOTO_TOPIC: String get() = "$PREFIX/up/photo"

    // 下行主题（Downlink）
    val CONFIG_PARAMS_TOPIC: String get() = "$PREFIX/down/config"
    val CMD_TOPIC: String get() = "$PREFIX/down/cmd"
}
