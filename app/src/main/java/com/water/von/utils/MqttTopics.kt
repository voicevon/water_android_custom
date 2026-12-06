package com.water.von.utils

import com.water.von.data.AppStateRepository

/**
 * MQTT 主题集中管理 (Thermal Pulse v2)
 * PREFIX 动态读取 AppStateRepository.stationEnglishName，支持多站点切换
 */
object MqttTopics {
    /** 动态前缀：water/{stationName}，默认 water/home */
    val PREFIX: String
        get() = "water/${AppStateRepository.stationEnglishName.value}"

    // Subscribed Topics（动态，随站点名变化）
    val SYSTEM_STATUS: String get() = "$PREFIX/system/status"

    // Subscribed Topics（全局固定，不随站点变化）
    const val PHOTO_WILDCARD = "water/photo/status/+"

    // 继电器采样参数配置主题（channel = 1..3）
    fun getDurationConfigTopic(channel: Int): String = "$PREFIX/config/duration/$channel"
    fun getPumpTimeConfigTopic(channel: Int): String = "$PREFIX/config/pump_time/$channel"

    // Published Topics（全局固定）
    const val CONTROL_TAKE_PHOTO = "water/photo/take"
}
