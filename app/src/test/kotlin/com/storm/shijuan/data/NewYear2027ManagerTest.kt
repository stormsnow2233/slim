package com.storm.shijuan.data

import androidx.compose.ui.graphics.Color
import com.storm.shijuan.data.core.NewYear2027Manager
import com.storm.shijuan.data.core.Summary2026
import com.storm.shijuan.ui.components.SlimMascotTips
import com.storm.shijuan.ui.components.formatNewYear2026SummaryText
import com.storm.shijuan.ui.theme.ThemePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class NewYear2027ManagerTest {

    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun `veteran eligibility honors pre-2027 install or pre-2027 reading activity`() {
        val cutoff = NewYear2027Manager.newYear2027StartMs(utc)

        // Installed strictly before 2027-01-01 00:00:00 -> veteran
        assertTrue(NewYear2027Manager.isVeteranInstall(cutoff - 1L, hasPre2027Activity = false, cutoffMs = cutoff))
        // Installed on 2027-01-01 00:00:00 without prior activity -> not veteran
        assertFalse(NewYear2027Manager.isVeteranInstall(cutoff, hasPre2027Activity = false, cutoffMs = cutoff))
        // Installed after 2027-01-01 without prior activity -> not veteran
        assertFalse(NewYear2027Manager.isVeteranInstall(cutoff + 86_400_000L, hasPre2027Activity = false, cutoffMs = cutoff))
        // Installed after 2027-01-01 (e.g. reinstall/new phone) WITH pre-2027 restored activity -> veteran
        assertTrue(NewYear2027Manager.isVeteranInstall(cutoff + 86_400_000L, hasPre2027Activity = true, cutoffMs = cutoff))
        // Invalid/zero install time without prior activity -> not veteran
        assertFalse(NewYear2027Manager.isVeteranInstall(0L, hasPre2027Activity = false, cutoffMs = cutoff))
        // Invalid/zero install time WITH pre-2027 activity -> veteran
        assertTrue(NewYear2027Manager.isVeteranInstall(0L, hasPre2027Activity = true, cutoffMs = cutoff))
    }

    @Test
    fun `greeting dialog triggers once at or after 2027-01-01`() {
        val start = NewYear2027Manager.newYear2027StartMs(utc)

        assertFalse(NewYear2027Manager.shouldShowGreeting(start - 1L, alreadyShown = false, startMs = start))
        assertTrue(NewYear2027Manager.shouldShowGreeting(start, alreadyShown = false, startMs = start))
        assertTrue(NewYear2027Manager.shouldShowGreeting(start + 10_000_000L, alreadyShown = false, startMs = start))

        // Once shown, never triggers again
        assertFalse(NewYear2027Manager.shouldShowGreeting(start, alreadyShown = true, startMs = start))
        assertFalse(NewYear2027Manager.shouldShowGreeting(start + 10_000_000L, alreadyShown = true, startMs = start))
    }

    @Test
    fun `holiday window spans exactly Jan 1 through Jan 3 2027 and auto-reverts on Jan 4`() {
        val start = NewYear2027Manager.newYear2027StartMs(utc)
        val end = NewYear2027Manager.newYear2027HolidayEndMs(utc)

        assertEquals(3L * 24L * 60L * 60L * 1000L, end - start)
        assertFalse(NewYear2027Manager.isHolidayWindow(start - 1L, startMs = start, endMs = end))
        assertTrue(NewYear2027Manager.isHolidayWindow(start, startMs = start, endMs = end))
        assertTrue(NewYear2027Manager.isHolidayWindow(end - 1L, startMs = start, endMs = end))
        assertFalse(NewYear2027Manager.isHolidayWindow(end, startMs = start, endMs = end))

        // Splash subtitle swaps during local holiday window and reverts on Jan 4
        val localStart = NewYear2027Manager.newYear2027StartMs()
        val localEnd = NewYear2027Manager.newYear2027HolidayEndMs()
        assertEquals(SlimMascotTips.NEW_YEAR_2027_SPLASH_SUBTITLE, SlimMascotTips.splashGreeting(localStart))
        assertEquals(SlimMascotTips.NEW_YEAR_2027_SPLASH_SUBTITLE, SlimMascotTips.splashGreeting(localEnd - 1L))
        assertNotEquals(SlimMascotTips.NEW_YEAR_2027_SPLASH_SUBTITLE, SlimMascotTips.splashGreeting(localEnd))
    }

    @Test
    fun `theme presets includes permanent SuiChao crimson gold color`() {
        val preset = ThemePresets.list.firstOrNull { it.name == "岁朝赤金" }
        assertNotNull("ThemePresets.list 应包含「岁朝赤金」", preset)
        assertEquals(Color(0xFFC83E37), preset!!.color)
    }

    @Test
    fun `summary 2026 text formats reading stats or warm fallback`() {
        val empty = Summary2026(booksCount = 0, totalMinutes = 0)
        assertFalse(empty.hasReadingData)
        assertEquals("岁启新卷，愿 2027 与你共赴下一段好故事", formatNewYear2026SummaryText(empty))

        val active = Summary2026(booksCount = 12, totalMinutes = 390)
        assertTrue(active.hasReadingData)
        assertEquals("2026 年你在拾卷共读了 12 本书 · 6.5 小时", formatNewYear2026SummaryText(active))
    }
}
