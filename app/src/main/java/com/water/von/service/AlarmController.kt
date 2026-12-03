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
    }

    private val notificationCounter = AtomicInteger(2000)

    @Volatile
    private var tts: TextToSpeech? = null

    fun initTts() {
        if (tts == null) {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.CHINESE
                }
            }
        }
    }

    fun speakAlert(text: String) {
        if (!prefs.isNotificationSoundEnabled()) return
        try {
            initTts()
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "water_custom_alarm_tts")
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

        if (useSound) {
            builder.setDefaults(NotificationCompat.DEFAULT_ALL)
        } else {
            builder.setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)
            builder.setSound(null)
        }

        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(notificationCounter.getAndIncrement(), builder.build())
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
        tts = null
    }
}
