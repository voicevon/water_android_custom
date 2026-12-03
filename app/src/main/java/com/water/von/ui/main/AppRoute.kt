package com.water.von.ui.main

/**
 * 用户端应用路由定义：主监控页 + 两个二级配置页
 */
enum class AppRoute(val isPrimary: Boolean, val title: String? = null) {
    MONITOR(isPrimary = true),
    RELAY_SETTINGS(isPrimary = false, title = "继电器采样参数"),
    STATION_SETTINGS(isPrimary = false, title = "站点本地配置")
}
