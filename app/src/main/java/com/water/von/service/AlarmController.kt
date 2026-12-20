package com.water.von.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.core.app.NotificationCompat
import com.water.von.MainActivity
import com.water.von.data.AppPreferences
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 告警与 TTS 语音控制器（用户端精简版）
 */
class AlarmController(
    private val appContext: Context,
    private val prefs: AppPreferences
) {
    companion object {
        private const val TAG = "AlarmController"
        const val ALARM_CHANNEL_ID = "SewageAlarmChannel"

        val CHANNEL_NAMES: Map<Int, String> = mapOf(
            1 to "次氯酸钠",
            2 to "碳源",
            3 to "铁盐"
        )

        fun channelName(channelId: Int): String = CHANNEL_NAMES[channelId] ?: "通道$channelId"

        /**
         * 判断通道是否需要触发一次“来药液报警”：
         * - 首次连接/重连基线为空 (prevStage == null) 且当前处于卸药期 (Stage 2..10)
         * - 从空闲 (Stage 1) 或流程结束 (Stage 11) 进入卸药期 (Stage 2..10)
         * 同一次卸药周期内 (Stage 2..10 之间流转) 不重复触发。
         */
        fun shouldTriggerChemicalArrival(prevStage: Int?, currentStage: Int): Boolean =
            (prevStage == null || prevStage == 1 || prevStage == 11) && currentStage in 2..10

        fun formatArrivalSpeech(channelIds: List<Int>): String {
            val names = channelIds.distinct().sorted().map { channelName(it) }
            if (names.isEmpty()) return ""
            return "${names.joinToString("、")}来药了"
        }
    }

    private val notificationCounter = AtomicInteger(2000)

    private val ttsLock = Any()
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isTtsReady = false
    private var pendingSpeech: String? = null

    fun initTts() {
        synchronized(ttsLock) {
            if (tts != null) return
            isTtsReady = false
            tts = TextToSpeech(appContext) { status ->
                val speechToPlay = synchronized(ttsLock) {
                    if (status == TextToSpeech.SUCCESS) {
                        tts?.language = Locale.CHINESE
                        isTtsReady = true
                        val pending = pendingSpeech
                        pendingSpeech = null
                        pending
                    } else {
                        isTtsReady = false
                        null
                    }
                }
                if (speechToPlay != null && prefs.isNotificationSoundEnabled()) {
                    try {
                        tts?.speak(speechToPlay, TextToSpeech.QUEUE_FLUSH, null, "water_custom_alarm_tts")
                    } catch (e: Exception) {
                        Log.e(TAG, "TTS 补播失败: ${e.message}")
                    }
                }
            }
        }
    }

    fun speakAlert(text: String) {
        if (!prefs.isNotificationSoundEnabled()) return
        try {
            val readyNow = synchronized(ttsLock) {
                if (isTtsReady && tts != null) {
                    true
                } else {
                    pendingSpeech = text
                    false
                }
            }
            if (readyNow) {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "water_custom_alarm_tts")
            } else {
                initTts()
            }
        } catch (e: Exception) {
            Log.e(TAG, "TTS 播报失败: ${e.message}")
        }
    }

    fun showAlarmNotification(title: String, text: String) {
        if (!prefs.isNotificationPopupEnabled()) return
        val useSound = prefs.isNotificationSoundEnabled()

        val notificationIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(appContext, 0, notificationIntent, flags)

        val builder = NotificationCompat.Builder(appContext, ALARM_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setSilent(!useSound)

        if (useSound) {
            builder.setDefaults(NotificationCompat.DEFAULT_ALL)
        } else {
            builder.setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)
        }

        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(notificationCounter.getAndIncrement(), builder.build())
    }

    fun shutdown() {
        synchronized(ttsLock) {
            isTtsReady = false
            pendingSpeech = null
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Exception) {}
            tts = null
        }
    }
}
