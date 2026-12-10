package com.water.von

import com.water.von.utils.PhotoWatermark
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class PhotoWatermarkTest {

    @Test
    fun formatTimestamp_formatsExpectedDateTimeInTargetTimezone() {
        // 2026-12-08 01:30:45 UTC == 2026-12-08 09:30:45 GMT+8
        val epochMs = 1796693445000L
        val formatted = PhotoWatermark.formatTimestamp(epochMs, TimeZone.getTimeZone("GMT+8"))
        assertEquals("2026-12-08 09:30:45", formatted)
    }

    @Test
    fun buildWatermarkLines_handlesStationNameBlankAndExtraLines() {
        val epochMs = 1796693445000L
        val tz = TimeZone.getTimeZone("GMT+8")

        assertEquals(
            listOf("工厂之家", "2026-12-08 09:30:45"),
            PhotoWatermark.buildWatermarkLines("  工厂之家  ", epochMs, timeZone = tz)
        )

        assertEquals(
            listOf("2026-12-08 09:30:45"),
            PhotoWatermark.buildWatermarkLines("   ", epochMs, timeZone = tz)
        )

        assertEquals(
            listOf("工厂之家", "2026-12-08 09:30:45", "CH1 次氯酸钠"),
            PhotoWatermark.buildWatermarkLines(
                stationName = "工厂之家",
                timestampMs = epochMs,
                extraLines = listOf("  CH1 次氯酸钠 ", " "),
                timeZone = tz
            )
        )
    }
}
