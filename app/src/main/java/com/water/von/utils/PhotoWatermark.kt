package com.water.von.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.min

/**
 * 监控快照左下角水印生成工具：
 * 收到照片后将站点名称与拍摄时间戳以无底框白字黑边形式烧录到 JPEG 中。
 */
object PhotoWatermark {

    fun formatTimestamp(
        timestampMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            this.timeZone = timeZone
        }
        return formatter.format(Date(timestampMs))
    }

    fun buildWatermarkLines(
        stationName: String,
        timestampMs: Long,
        extraLines: List<String> = emptyList(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<String> {
        val lines = mutableListOf<String>()
        val trimmedStation = stationName.trim()
        if (trimmedStation.isNotEmpty()) {
            lines.add(trimmedStation)
        }
        lines.add(formatTimestamp(timestampMs, timeZone))
        extraLines.forEach { extra ->
            val t = extra.trim()
            if (t.isNotEmpty()) lines.add(t)
        }
        return lines
    }

    fun applyWatermark(
        jpegBytes: ByteArray,
        lines: List<String>,
        jpegQuality: Int = 92
    ): ByteArray {
        if (jpegBytes.isEmpty() || lines.isEmpty()) return jpegBytes

        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return jpegBytes
        val mutable = if (decoded.isMutable && decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            copy ?: return jpegBytes
        }

        return try {
            val canvas = Canvas(mutable)
            val width = mutable.width.toFloat()
            val height = mutable.height.toFloat()
            val textSizePx = (min(width, height) * 0.036f).coerceIn(14f, 52f)
            val strokeWidthPx = (textSizePx * 0.16f).coerceIn(2f, 8f)

            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = textSizePx
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                style = Paint.Style.STROKE
                strokeWidth = strokeWidthPx
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = textSizePx
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                style = Paint.Style.FILL
                setShadowLayer(strokeWidthPx * 0.8f, 1.5f, 1.5f, Color.argb(180, 0, 0, 0))
            }

            val fm = fillPaint.fontMetrics
            val lineHeight = (fm.descent - fm.ascent) * 1.18f
            val marginX = (width * 0.03f).coerceAtLeast(12f)
            val marginBottom = (height * 0.035f).coerceAtLeast(14f)

            val lastBaseline = height - marginBottom - fm.descent
            val firstBaseline = lastBaseline - (lines.size - 1) * lineHeight

            lines.forEachIndexed { index, text ->
                val y = firstBaseline + index * lineHeight
                canvas.drawText(text, marginX, y, strokePaint)
                canvas.drawText(text, marginX, y, fillPaint)
            }

            val out = ByteArrayOutputStream()
            if (mutable.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 100), out)) {
                out.toByteArray()
            } else {
                jpegBytes
            }
        } catch (_: Exception) {
            jpegBytes
        } finally {
            if (!mutable.isRecycled) {
                mutable.recycle()
            }
        }
    }
}
