package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ReadingStatsStoreTest {

    private fun calMs(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
        }.timeInMillis

    @Test
    fun serializeAndParseRoundTrip() {
        val raw = mapOf(
            "2026-12-20" to DailyReadingStat("2026-12-20", readingSeconds = 1800L, novelWords = 12400L, comicPages = 35L),
            "2026-12-21" to DailyReadingStat("2026-12-21", readingSeconds = 600L, novelWords = 0L, comicPages = 12L),
        )
        val json = ReadingStatsStore.serializeJson(raw)
        val parsed = ReadingStatsStore.parseJson(json)
        assertEquals(raw, parsed)
    }

    @Test
    fun monthSummaryAndStreakCalculation() {
        val nowMs = calMs(2026, 12, 21)
        val data = mapOf(
            "2026-12-19" to DailyReadingStat("2026-12-19", readingSeconds = 900L, novelWords = 3000L, comicPages = 10L),
            "2026-12-20" to DailyReadingStat("2026-12-20", readingSeconds = 2700L, novelWords = 10000L, comicPages = 20L),
            "2026-12-21" to DailyReadingStat("2026-12-21", readingSeconds = 1800L, novelWords = 5000L, comicPages = 15L),
            "2026-11-30" to DailyReadingStat("2026-11-30", readingSeconds = 3600L, novelWords = 8000L, comicPages = 50L),
        )

        val month = ReadingStatsStore.buildMonthSummary(data, nowMs)
        assertEquals(2026, month.year)
        assertEquals(12, month.month)
        assertEquals(31, month.daysInMonth)
        assertEquals(21, month.todayDayOfMonth)
        assertEquals(5400L, month.totalSeconds)
        assertEquals(18000L, month.totalNovelWords)
        assertEquals(45L, month.totalComicPages)
        assertEquals(setOf(19, 20, 21), month.activeDays)

        val heat = ReadingStatsStore.buildHeatmapSummary(data, weeks = 13, nowMs = nowMs)
        assertEquals(91, heat.cells.size)
        assertEquals(3, heat.streakDays)
        assertEquals(4, heat.activeDaysCount)
        assertTrue(heat.cells.any { it.dateKey == "2026-12-20" && it.level >= 2 })
        // 2026-12-21 is Monday; days after Monday in the same week should be future (-1)
        assertTrue(heat.cells.last().level == -1)
    }

    @Test
    fun formattingHelpersProduceCleanOutput() {
        assertEquals(FormattedDuration("0", "分钟"), ReadingStatsStore.formatDuration(0L))
        assertEquals(FormattedDuration("42", "分钟"), ReadingStatsStore.formatDuration(42 * 60L))
        assertEquals(FormattedDuration("1.5", "小时"), ReadingStatsStore.formatDuration(90 * 60L))
        assertEquals(FormattedDuration("16", "小时"), ReadingStatsStore.formatDuration(16 * 3600L))
        assertEquals("3420", ReadingStatsStore.formatCount(3420L))
        assertEquals("12.8万", ReadingStatsStore.formatCount(128_400L))
        assertEquals(5, ReadingStatsStore.countEffectiveChars("  你好，世界 \n\t"))
    }
}
