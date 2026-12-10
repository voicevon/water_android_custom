package com.water.von.ui.main

/**
 * 用户端应用路由定义：主监控页 + 设置页
 */
enum class AppRoute(val isPrimary: Boolean, val title: String? = null) {
    MONITOR(isPrimary = true),
    STATION_SETTINGS(isPrimary = false, title = "设置")
}
