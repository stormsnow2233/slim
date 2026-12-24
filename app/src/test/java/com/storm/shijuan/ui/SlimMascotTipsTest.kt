package com.storm.shijuan.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SlimMascotTipsTest {

    @Test
    fun `easter egg triggers strictly on every 10th launch`() {
        assertFalse(SlimMascotTips.isEasterEggLaunch(-10))
        assertFalse(SlimMascotTips.isEasterEggLaunch(0))
        for (i in 1..9) {
            assertFalse("Launch $i should be normal splash", SlimMascotTips.isEasterEggLaunch(i))
        }
        assertTrue(SlimMascotTips.isEasterEggLaunch(10))
        for (i in 11..19) {
            assertFalse("Launch $i should be normal splash", SlimMascotTips.isEasterEggLaunch(i))
        }
        assertTrue(SlimMascotTips.isEasterEggLaunch(20))
        assertTrue(SlimMascotTips.isEasterEggLaunch(30))
        assertTrue(SlimMascotTips.isEasterEggLaunch(100))
    }

    @Test
    fun `easter egg greetings include launch count and rotate across milestones`() {
        val g10 = SlimMascotTips.easterEggGreeting(10)
        val g20 = SlimMascotTips.easterEggGreeting(20)
        val g30 = SlimMascotTips.easterEggGreeting(30)
        assertTrue(g10.contains("10"))
        assertTrue(g20.contains("20"))
        assertTrue(g30.contains("30"))
        assertNotEquals(g10.replace("10", "N"), g20.replace("20", "N"))
        assertNotEquals(g20.replace("20", "N"), g30.replace("30", "N"))
    }
}
