package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** 移动端 XHTML 转纯文本后的标题去重逻辑。 */
class FanqieMobileTextTest {

    @Test
    fun stripsLeadingHeadingThatDuplicatesTitle() {
        val text = "第300章 孤独的参与者们\n\n宋七站在窗前。\n\n李警官推门进来。"
        assertEquals(
            "宋七站在窗前。\n\n李警官推门进来。",
            FanqieMobile.stripLeadingTitle(text, "第300章 孤独的参与者们"),
        )
    }

    @Test
    fun keepsTextWhoseFirstLineDiffersFromTitle() {
        val text = "宋七站在窗前。\n\n李警官推门进来。"
        assertEquals(text, FanqieMobile.stripLeadingTitle(text, "第300章 孤独的参与者们"))
    }

    @Test
    fun matchesTitleIgnoringSpaces() {
        val text = "第300章孤独的参与者们\n正文"
        assertEquals("正文", FanqieMobile.stripLeadingTitle(text, "第300章 孤独的参与者们"))
    }

    @Test
    fun blankTitleLeavesTextUntouched() {
        val text = "只有一行"
        assertEquals(text, FanqieMobile.stripLeadingTitle(text, ""))
    }
}
