package com.storm.shijuan.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTextSelectionTest {

    @Test
    fun findSentenceRangeAndExpandAcrossSentences() {
        val text = "　　第一句风起青萍。第二句「月落乌啼」？第三句灯火阑珊。\n　　下一段独立成句。"
        val hitIdx = text.indexOf("月落")
        val range = ReaderTextSelection.findSentenceRange(text, hitIdx)
        assertNotNull(range)
        assertEquals("第二句「月落乌啼」？", text.substring(range!!.first, range.last + 1))

        val expandedPrev = ReaderTextSelection.expandPrevSentence(text, range)
        assertEquals("第一句风起青萍。第二句「月落乌啼」？", text.substring(expandedPrev.first, expandedPrev.last + 1))

        val expandedNext = ReaderTextSelection.expandNextSentence(text, expandedPrev)
        assertEquals(
            "第一句风起青萍。第二句「月落乌啼」？第三句灯火阑珊。",
            text.substring(expandedNext.first, expandedNext.last + 1),
        )

        val para = ReaderTextSelection.expandParagraph(text, range)
        assertEquals(
            "第一句风起青萍。第二句「月落乌啼」？第三句灯火阑珊。",
            text.substring(para.first, para.last + 1),
        )
    }

    @Test
    fun findHighlightRangesAndAlreadyHighlightedCheck() {
        val text = "　　山川异域，风月同天。少年自有少年狂。"
        val highlights = listOf("风月同天。")
        val ranges = ReaderTextSelection.findHighlightRanges(text, highlights)
        assertEquals(1, ranges.size)
        assertEquals("风月同天。", text.substring(ranges[0].first, ranges[0].last + 1))

        assertTrue(ReaderTextSelection.isAlreadyHighlighted("风月同天。", highlights))
        assertTrue(ReaderTextSelection.isAlreadyHighlighted("风月同天", highlights))
        assertFalse(ReaderTextSelection.isAlreadyHighlighted("少年自有少年狂。", highlights))
    }
}
