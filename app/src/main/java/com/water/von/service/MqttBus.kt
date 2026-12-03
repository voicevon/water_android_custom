package com.water.von.service

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * MQTT 与后台服务内存单例指令总线（用户端）
 */
sealed class MqttCommand {
    data class Publish(val topic: String, val payload: String, val qos: Int = 1, val retained: Boolean = false) : MqttCommand()
    data object Reconnect : MqttCommand()
    data object RefreshPhotoOnForeground : MqttCommand()
}

object MqttBus {
    private val _commands = MutableSharedFlow<MqttCommand>(extraBufferCapacity = 64)
    val commands: SharedFlow<MqttCommand> = _commands.asSharedFlow()

    fun sendCommand(command: MqttCommand) {
        _commands.tryEmit(command)
    }
}
