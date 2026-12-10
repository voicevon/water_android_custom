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
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.water.von.MainActivity
import com.water.von.data.AppPreferences
import com.water.von.data.AppStateRepository
import com.water.von.data.LogManager
import com.water.von.receiver.MqttHeartbeatReceiver
import com.water.von.utils.MqttClientIdGenerator
import com.water.von.utils.MqttTopics
import com.water.von.utils.PhotoDedupDecision
import com.water.von.utils.PhotoDeduplicator
import com.water.von.utils.PhotoWatermark
import com.water.von.utils.RelayStatusParser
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
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val mqttConnectMutex = Mutex()

    private lateinit var prefs: AppPreferences
    private lateinit var logManager: LogManager
    private lateinit var alarmController: AlarmController

    @Volatile
    private var mqttClient: MqttClient? = null
    @Volatile
    private var isServiceRunning = false

    @Volatile
    private var shouldReconnect = true
    @Volatile
    private var isConnecting = false
    private var lastPhotoRefreshMs = 0L
    private var reconnectDelay = 2000L
    private var reconnectJob: Job? = null
    private val photoMutex = Mutex()
    private val lastChannelStages = ConcurrentHashMap<Int, Int>()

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
                        lastChannelStages.clear()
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
        if (!isServiceRunning || intent?.action == ACTION_HEARTBEAT_CHECK) {
            try {
                startForegroundNotification()
            } catch (e: Exception) {
                Log.e(TAG, "启动前台通知失败: ${e.message}")
            }
        }
        if (!isServiceRunning) {
            isServiceRunning = true
            shouldReconnect = true
            connectMqtt()
        }

        if (intent?.action == ACTION_HEARTBEAT_CHECK) {
            serviceScope.launch {
                withShortWakeLock("von_custom:MqttHeartbeatWakeLock") {
                    if (mqttClient?.isConnected == true) {
                        Log.i(TAG, "[Doze心跳] MQTT 连接正常，继续保持")
                    } else {
                        Log.i(TAG, "[Doze心跳] MQTT 已断开，触发重连")
                        if (shouldReconnect) connectMqtt()
                    }
                }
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
                "后台运行服务通知",
                NotificationManager.IMPORTANCE_LOW
            )
            val alarmChannel = NotificationChannel(
                AlarmController.ALARM_CHANNEL_ID,
                "来药液报警通知",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "检测到现场来药液开始卸药时发送系统通知与声音提醒"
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
        serviceScope.launch {
            mqttConnectMutex.withLock {
                if (!shouldReconnect) return@withLock
                withShortWakeLock("von_custom:MqttConnectWakeLock") {
                    val cfg = prefs.getMqttBrokerConfig()
                    val brokerUrl = "tcp://${cfg.brokerIp}:${cfg.brokerPort}"
                    val clientId = MqttClientIdGenerator.generate("wst_cus", cfg.clientId)

                    Log.i(TAG, "尝试连接至 MQTT Broker: $brokerUrl (clientId=$clientId)...")
                    isConnecting = true
                    try {
                        try {
                            if (mqttClient?.isConnected == true) mqttClient?.disconnectForcibly(500, 500)
                            mqttClient?.close()
                        } catch (_: Exception) {}
                        mqttClient = null

                        val newClient = MqttClient(brokerUrl, clientId, MemoryPersistence())
                        val options = MqttConnectOptions().apply {
                            userName = cfg.username
                            password = cfg.password.toCharArray()
                            isCleanSession = true
                            connectionTimeout = 10
                            keepAliveInterval = 20
                        }

                        newClient.setCallback(object : MqttCallbackExtended {
                            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                                if (!shouldReconnect) return
                                AppStateRepository.setConnected(true)
                                reconnectDelay = 2000L
                                lastPhotoRefreshMs = System.currentTimeMillis()
                                Log.i(TAG, "MQTT 连接成功: $serverURI")
                                serviceScope.launch(Dispatchers.IO) {
                                    subscribeToTopics()
                                }
                                scheduleNextHeartbeat()
                            }

                            override fun connectionLost(cause: Throwable?) {
                                lastChannelStages.clear()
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

                        mqttClient = newClient
                        newClient.connect(options)
                    } catch (e: Exception) {
                        Log.e(TAG, "MQTT 连接失败异常: ${e.message}")
                        AppStateRepository.setConnected(false)
                        if (shouldReconnect) triggerReconnection()
                    } finally {
                        isConnecting = false
                    }
                }
            }
        }
    }

    private fun subscribeToTopics() {
        val client = mqttClient ?: return
        try {
            client.subscribe(MqttTopics.SYSTEM_STATUS, 1)
            client.subscribe(MqttTopics.PHOTO_TOPIC, 1)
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
            topic == MqttTopics.SYSTEM_STATUS -> handleSystemStatusMessage(payloadBytes)
            topic == MqttTopics.PHOTO_TOPIC -> handlePhotoMessage(payloadBytes)
        }
    }

    private fun handleForegroundRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastPhotoRefreshMs < PHOTO_REFRESH_DEBOUNCE_MS) return
        lastPhotoRefreshMs = now

        if (isConnecting) {
            Log.i(TAG, "[前台刷新] MQTT 正在连接中，等待连接完成后自动拉取 Retained 状态与照片")
            return
        }

        val client = mqttClient
        if (client?.isConnected == true) {
            try {
                client.subscribe(MqttTopics.SYSTEM_STATUS, 1)
                client.subscribe(MqttTopics.PHOTO_TOPIC, 1)
                Log.i(TAG, "[前台刷新] 已重新订阅系统状态与照片主题，等待 Broker 下发最新 Retained 快照")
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

    private fun handlePhotoMessage(payloadBytes: ByteArray) {
        val stationName = AppStateRepository.stationEnglishName.value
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
                        AppStateRepository.emitPhotoArrived(decision.relativePath)
                        Log.i(TAG, "收到重复 Retained 照片，复用本地文件: ${decision.relativePath}")
                    }
                    is PhotoDedupDecision.SaveNew -> {
                        val capturedAt = Date()
                        val watermarkLines = PhotoWatermark.buildWatermarkLines(
                            stationName = AppStateRepository.stationChineseName.value,
                            timestampMs = capturedAt.time
                        )
                        val watermarkedBytes = PhotoWatermark.applyWatermark(payloadBytes, watermarkLines)
                        val relativePath = logManager.savePhoto(watermarkedBytes, capturedAt)
                        if (relativePath.isNotEmpty()) {
                            prefs.saveLastPhotoMeta(
                                SavedPhotoMeta(
                                    station = stationName,
                                    sha256 = decision.sha256,
                                    relativePath = relativePath
                                )
                            )
                            AppStateRepository.emitPhotoArrived(relativePath)
                        }
                    }
                }
            }
        }
    }

    private fun handleSystemStatusMessage(payloadBytes: ByteArray) {
        val raw = String(payloadBytes, Charsets.UTF_8)
        val snapshot = RelayStatusParser.parse(raw, SystemClock.elapsedRealtime())
        if (snapshot == null) {
            Log.e(TAG, "解析 SYSTEM_STATUS JSON 失败")
            return
        }
        AppStateRepository.setRelaySnapshot(snapshot)

        val triggeredChannels = mutableListOf<Pair<Int, String>>()
        for (channelId in 1..3) {
            val ch = snapshot.channels[channelId] ?: continue
            val prevStage = lastChannelStages[channelId]
            if (AlarmController.shouldTriggerChemicalArrival(prevStage, ch.stage)) {
                triggeredChannels.add(channelId to ch.remark)
            }
            if (prevStage != ch.stage) {
                lastChannelStages[channelId] = ch.stage
                val waterStateText = if (ch.detected) "有水" else "无水"
                val msgText = "通道${ch.id}（${waterStateText}）状态跳转：${ch.remark}"
                logManager.writeLog(channel = ch.id, level = "INFO", message = msgText)
            }
        }

        if (triggeredChannels.isNotEmpty()) {
            val stationName = AppStateRepository.stationChineseName.value
            for ((chId, remark) in triggeredChannels) {
                val chName = AlarmController.channelName(chId)
                alarmController.showAlarmNotification(
                    title = "来药液提醒 · $stationName",
                    text = "检测到${chName}来药（$remark）"
                )
            }
            val speech = AlarmController.formatArrivalSpeech(triggeredChannels.map { it.first })
            if (speech.isNotEmpty()) {
                alarmController.speakAlert(speech)
            }
        }
    }

    private inline fun <T> withShortWakeLock(tag: String, timeoutMs: Long = 15_000L, block: () -> T): T {
        val wakeLock = try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                acquire(timeoutMs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取短时 WakeLock 失败: ${e.message}")
            null
        }
        return try {
            block()
        } finally {
            try {
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Exception) {}
        }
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
        alarmController.shutdown()
        shouldReconnect = false
        isServiceRunning = false
        reconnectJob?.cancel()
        val clientToClose = mqttClient
        mqttClient = null
        serviceJob.cancel()
        Thread {
            try {
                if (clientToClose?.isConnected == true) {
                    clientToClose.disconnectForcibly(500, 500)
                }
                clientToClose?.close()
            } catch (_: Exception) {}
        }.apply {
            isDaemon = true
            start()
        }
        AppStateRepository.setConnected(false)
        super.onDestroy()
    }
}
