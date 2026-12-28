package com.storm.shijuan.ui

import com.storm.shijuan.ui.components.formatCommentTime
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class CommentTimeFormatTest {

    @Test
    fun formatsRelativeAndAbsoluteTimestamps() {
        val now = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(2026, Calendar.DECEMBER, 28, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        assertEquals("", formatCommentTime(0L, now))
        assertEquals("", formatCommentTime(-1000L, now))
        assertEquals("刚刚", formatCommentTime(now - 10_000L, now))
        assertEquals("刚刚", formatCommentTime(now + 5_000L, now))
        assertEquals("5分钟前", formatCommentTime(now - 5L * 60_000L, now))
        assertEquals("3小时前", formatCommentTime(now - 3L * 3_600_000L, now))
        assertEquals("6天前", formatCommentTime(now - 6L * 86_400_000L, now))
        assertEquals("2026-12-20", formatCommentTime(now - 8L * 86_400_000L, now))
    }
}
