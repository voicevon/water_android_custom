package com.water.von.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.water.von.MainActivity
import com.water.von.data.AppPreferences
import com.water.von.data.AppStateRepository
import com.water.von.data.LogManager
import com.water.von.data.StateUpdateEvent
import com.water.von.receiver.MqttHeartbeatReceiver
import com.water.von.utils.MqttTopics
import com.water.von.utils.PhotoDedupDecision
import com.water.von.utils.PhotoDeduplicator
import com.water.von.utils.SavedPhotoMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID

/**
 * 污水采样监控前台常驻网络连接服务（用户端精简版）
 * 仅负责前台服务生命周期、MQTT 链路维护、Doze 心跳调度、监控状态/照片接收与告警提示。
 */
class MqttService : Service() {

    companion object {
        private const val TAG = "MqttService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "MqttServiceChannel"
        private const val HEARTBEAT_INTERVAL_MS = 8 * 60 * 1000L
        private const val MAX_PHOTO_BYTES = 5 * 1024 * 1024
        private const val PHOTO_REFRESH_DEBOUNCE_MS = 3_000L

        const val ACTION_HEARTBEAT_CHECK = "com.water.von.custom.ACTION_HEARTBEAT_CHECK"

        fun startService(context: Context) {
            val intent = Intent(context, MqttService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun publish(topic: String, payload: String, qos: Int = 1, retained: Boolean = false) {
            MqttBus.sendCommand(MqttCommand.Publish(topic, payload, qos, retained))
        }
    }

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private lateinit var prefs: AppPreferences
    private lateinit var logManager: LogManager
    private lateinit var alarmController: AlarmController

    private var mqttClient: MqttClient? = null
    private var isServiceRunning = false
    private var mqttWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var shouldReconnect = true
    @Volatile
    private var isConnecting = false
    private var lastPhotoRefreshMs = 0L
    private var reconnectDelay = 2000L
    private var reconnectJob: Job? = null
    private val photoMutex = Mutex()

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences.getInstance(applicationContext)
        logManager = LogManager.getInstance(applicationContext)

        val station = prefs.getStationConfig()
        AppStateRepository.setStationNames(station.englishName, station.chineseName)

        alarmController = AlarmController(applicationContext, prefs)

        createNotificationChannels()
        alarmController.initTts()
        serviceScope.launch { logManager.cleanOldLogs(30) }
        observeBusCommands()

        Log.i(TAG, "MqttService (Custom) 已创建")
    }

    private fun observeBusCommands() {
        serviceScope.launch {
            MqttBus.commands.collect { cmd ->
                when (cmd) {
                    is MqttCommand.Publish -> publishInternal(cmd.topic, cmd.payload, cmd.qos, cmd.retained)
                    is MqttCommand.Reconnect -> {
                        shouldReconnect = true
                        reconnectDelay = 2000L
                        connectMqtt()
                    }
                    is MqttCommand.RefreshPhotoOnForeground -> handleForegroundRefresh()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isServiceRunning) {
            isServiceRunning = true
            startForegroundNotification()
            acquireMqttLocks()
            shouldReconnect = true
            connectMqtt()
        }

        if (intent?.action == ACTION_HEARTBEAT_CHECK) {
            if (mqttClient?.isConnected == true) {
                Log.i(TAG, "[Doze心跳] MQTT 连接正常，继续保持")
            } else {
                Log.i(TAG, "[Doze心跳] MQTT 已断开，触发重连")
                if (shouldReconnect) connectMqtt()
            }
            scheduleNextHeartbeat()
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, pendingFlags)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("污水采样监控中")
            .setContentText("已启用后台长连接服务")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "MQTT后台服务通知",
                NotificationManager.IMPORTANCE_LOW
            )
            val alarmChannel = NotificationChannel(
                AlarmController.ALARM_CHANNEL_ID,
                "污水采集警告警报",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "接收来自现场污水采样机的警报和关键动作事件通知"
                enableLights(true)
                enableVibration(true)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
            manager?.createNotificationChannel(alarmChannel)
        }
    }

    private fun connectMqtt() {
        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            val cfg = prefs.getMqttBrokerConfig()
            val brokerUrl = "tcp://${cfg.brokerIp}:${cfg.brokerPort}"
            val clientId = cfg.clientId.ifEmpty { "WaterCustom_${UUID.randomUUID().toString().take(8)}" }

            Log.i(TAG, "尝试连接至 MQTT Broker: $brokerUrl...")
            isConnecting = true
            try {
                try {
                    if (mqttClient?.isConnected == true) mqttClient?.disconnect()
                    mqttClient?.close()
                } catch (_: Exception) {}
                mqttClient = null

                mqttClient = MqttClient(brokerUrl, clientId, MemoryPersistence())
                val options = MqttConnectOptions().apply {
                    userName = cfg.username
                    password = cfg.password.toCharArray()
                    isCleanSession = true
                    connectionTimeout = 10
                    keepAliveInterval = 20
                }

                mqttClient?.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        AppStateRepository.setConnected(true)
                        reconnectDelay = 2000L
                        lastPhotoRefreshMs = System.currentTimeMillis()
                        Log.i(TAG, "MQTT 连接成功: $serverURI")
                        subscribeToTopics()
                        scheduleNextHeartbeat()
                    }

                    override fun connectionLost(cause: Throwable?) {
                        AppStateRepository.setConnected(false)
                        Log.w(TAG, "MQTT 连接丢失: ${cause?.message}")
                        if (shouldReconnect) triggerReconnection()
                    }

                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        if (topic != null && message != null) {
                            handleIncomingMessage(topic, message)
                        }
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
                })

                mqttClient?.connect(options)
            } catch (e: Exception) {
                Log.e(TAG, "MQTT 连接失败异常: ${e.message}")
                AppStateRepository.setConnected(false)
                if (shouldReconnect) triggerReconnection()
            } finally {
                isConnecting = false
            }
        }
    }

    private fun subscribeToTopics() {
        try {
            mqttClient?.subscribe(MqttTopics.SYSTEM_STATUS, 1)
            mqttClient?.subscribe(MqttTopics.SYSTEM_INFO, 1)
            mqttClient?.subscribe(MqttTopics.PHOTO_WILDCARD, 1)
            mqttClient?.subscribe(MqttTopics.SYSTEM_STATE, 1)
            mqttClient?.subscribe(MqttTopics.ALARM_TOPIC, 1)
            Log.i(TAG, "已成功订阅监控主题队列")
        } catch (e: Exception) {
            Log.e(TAG, "订阅主题失败: ${e.message}")
        }
    }

    private fun triggerReconnection() {
        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            delay(reconnectDelay)
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(60_000L)
            if (shouldReconnect) connectMqtt()
        }
    }

    private fun publishInternal(topic: String, payload: String, qos: Int = 1, retained: Boolean = false) {
        if (mqttClient?.isConnected != true) {
            Log.w(TAG, "发布消息失败: MQTT 未连接 ($topic)")
            return
        }
        try {
            val message = MqttMessage(payload.toByteArray(Charsets.UTF_8)).apply {
                this.qos = qos
                isRetained = retained
            }
            mqttClient?.publish(topic, message)
        } catch (e: MqttException) {
            Log.e(TAG, "发布消息失败 [MqttException rc=${e.reasonCode}]: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "发布消息失败: ${e.message}")
        }
    }

    private fun handleIncomingMessage(topic: String, message: MqttMessage) {
        val payloadBytes = message.payload
        when {
            topic == MqttTopics.SYSTEM_STATUS -> AppStateRepository.setSystemStatus(String(payloadBytes, Charsets.UTF_8))
            topic == MqttTopics.SYSTEM_INFO -> AppStateRepository.setSystemInfo(String(payloadBytes, Charsets.UTF_8))
            topic.startsWith("water/photo/status/") -> handlePhotoMessage(topic, payloadBytes)
            topic == MqttTopics.SYSTEM_STATE -> handleSystemStateMessage(payloadBytes)
            topic == MqttTopics.ALARM_TOPIC -> handleRetainedAlarmMessage(payloadBytes)
        }
    }

    private fun handleForegroundRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastPhotoRefreshMs < PHOTO_REFRESH_DEBOUNCE_MS) return
        lastPhotoRefreshMs = now

        if (isConnecting) {
            Log.i(TAG, "[前台刷新] MQTT 正在连接中，等待连接完成后自动拉取 Retained 照片")
            return
        }

        val client = mqttClient
        if (client?.isConnected == true) {
            try {
                client.subscribe(MqttTopics.PHOTO_WILDCARD, 1)
                Log.i(TAG, "[前台刷新] 已重新订阅照片主题，等待 Broker 下发最新 Retained 照片")
            } catch (e: Exception) {
                Log.w(TAG, "[前台刷新] 重新订阅失败（可能半开假在线），立即触发重连: ${e.message}")
                shouldReconnect = true
                reconnectDelay = 2000L
                connectMqtt()
            }
        } else {
            Log.i(TAG, "[前台刷新] MQTT 未连接，立即取消退避并重连")
            shouldReconnect = true
            reconnectDelay = 2000L
            connectMqtt()
        }
    }

    private fun handlePhotoMessage(topic: String, payloadBytes: ByteArray) {
        val stationName = topic.substringAfter("water/photo/status/")
        if (stationName != AppStateRepository.stationEnglishName.value) return
        if (payloadBytes.isEmpty() || payloadBytes.size > MAX_PHOTO_BYTES) return
        serviceScope.launch {
            photoMutex.withLock {
                when (val decision = PhotoDeduplicator.evaluate(
                    station = stationName,
                    payloadBytes = payloadBytes,
                    lastMeta = prefs.getLastPhotoMeta(),
                    fileExists = { path -> logManager.getPhotoFile(path) != null }
                )) {
                    is PhotoDedupDecision.ReuseExisting -> {
                        AppStateRepository.setLatestPhotoPath(decision.relativePath)
                        Log.i(TAG, "收到重复 Retained 照片，复用本地文件: ${decision.relativePath}")
                    }
                    is PhotoDedupDecision.SaveNew -> {
                        val relativePath = logManager.savePhoto(payloadBytes)
                        if (relativePath.isNotEmpty()) {
                            prefs.saveLastPhotoMeta(
                                SavedPhotoMeta(
                                    station = stationName,
                                    sha256 = decision.sha256,
                                    relativePath = relativePath
                                )
                            )
                            AppStateRepository.setLatestPhotoPath(relativePath)
                        }
                    }
                }
            }
        }
    }

    private fun handleSystemStateMessage(payloadBytes: ByteArray) {
        try {
            val json = JSONObject(String(payloadBytes, Charsets.UTF_8))
            val sensorId = json.optInt("sensorId", 1)
            val stage = json.optInt("stage", -1)
            val remark = json.optString("remark", "")
            val duration = json.optDouble("duration", 0.0).toFloat()
            val pumpTime = json.optInt("pumpTime", 0)
            val uptime = json.optLong("uptime", 0L)
            val stageStartSec = json.optLong("stageStartSec", 0L)

            if (stage != -1) {
                val elapsed = (uptime - stageStartSec).toInt().coerceAtLeast(0)
                val waterStateText = if (stage in 2..9) "有水" else "无水"
                val msgText = "通道${sensorId}检测到${waterStateText}，状态跳转：${remark}"
                val logEntry = logManager.writeLog(channel = sensorId, level = "INFO", message = msgText)
                AppStateRepository.updateChannelLog(sensorId, logEntry)
                AppStateRepository.setStateUpdate(StateUpdateEvent(sensorId, stage, duration, pumpTime, elapsed))
                AppStateRepository.setSystemStatus(stage.toString())
            }
        } catch (e: Exception) {
            Log.e(TAG, "解析 SYSTEM_STATE JSON 失败: ${e.message}")
        }
    }

    private fun handleRetainedAlarmMessage(payloadBytes: ByteArray) {
        val payload = String(payloadBytes, Charsets.UTF_8).trim()
        if (payload.isNotEmpty()) {
            alarmController.showAlarmNotification("📡 站点异常告警", payload)
            alarmController.speakAlert("收到站点异常告警")
        }
    }

    private fun disconnectMqtt() {
        try {
            if (mqttClient?.isConnected == true) mqttClient?.disconnect()
            mqttClient?.close()
            mqttClient = null
            AppStateRepository.setConnected(false)
        } catch (e: Exception) {
            Log.e(TAG, "断开连接失败: ${e.message}")
        }
    }

    private fun acquireMqttLocks() {
        try {
            if (mqttWakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                mqttWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "von_custom:MqttWakeLock")
                mqttWakeLock?.acquire()
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取 WakeLock 失败: ${e.message}")
        }
        try {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(lockMode, "von_custom:MqttWifiLock")
                wifiLock?.acquire()
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取 WifiLock 失败: ${e.message}")
        }
    }

    private fun releaseMqttLocks() {
        try { if (mqttWakeLock?.isHeld == true) mqttWakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
        mqttWakeLock = null
        wifiLock = null
    }

    private fun scheduleNextHeartbeat() {
        try {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                this,
                1001,
                Intent(this, MqttHeartbeatReceiver::class.java).apply {
                    action = MqttHeartbeatReceiver.ACTION_MQTT_HEARTBEAT
                },
                flags
            )
            val triggerAt = System.currentTimeMillis() + HEARTBEAT_INTERVAL_MS
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: Exception) {
            Log.e(TAG, "调度 AlarmManager 心跳失败: ${e.message}")
        }
    }

    private fun cancelHeartbeat() {
        try {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val flags = PendingIntent.FLAG_NO_CREATE or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                this,
                1001,
                Intent(this, MqttHeartbeatReceiver::class.java).apply {
                    action = MqttHeartbeatReceiver.ACTION_MQTT_HEARTBEAT
                },
                flags
            )
            pi?.let { am.cancel(it) }
        } catch (e: Exception) {
            Log.e(TAG, "取消 AlarmManager 心跳失败: ${e.message}")
        }
    }

    override fun onDestroy() {
        cancelHeartbeat()
        releaseMqttLocks()
        alarmController.shutdown()
        shouldReconnect = false
        reconnectJob?.cancel()
        disconnectMqtt()
        serviceJob.cancel()
        isServiceRunning = false
        super.onDestroy()
    }
}
