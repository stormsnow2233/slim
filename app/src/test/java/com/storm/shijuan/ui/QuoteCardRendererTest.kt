package com.storm.shijuan.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteCardRendererTest {

    @Test
    fun extractsCleanCandidateQuotesAndStripsImageTags() {
        val raw = """
            [IMG:https://example.com/1.jpg]
            短
            春风拂过书页，拾卷伴你静心阅读。
            山河远阔，人间烟火。无一是你，无一不是你。这一段话故意写得很长很长，用来验证长段落会按照句末标点自动拆分成多个更适合摘录分享的句子。
        """.trimIndent()

        val quotes = QuoteCardRenderer.extractCandidateQuotes(raw)
        assertTrue(quotes.isNotEmpty())
        assertFalse(quotes.any { it.contains("[IMG:") })
        assertFalse(quotes.any { it.length < 6 })
        assertEquals("春风拂过书页，拾卷伴你静心阅读。", quotes.first())
        assertTrue(quotes.any { it.contains("山河远阔") })
    }

    @Test
    fun providesDistinctCuratedQuoteThemes() {
        assertEquals(6, QuoteCardThemes.size)
        assertEquals(QuoteCardThemes.size, QuoteCardThemes.map { it.id }.toSet().size)
    }
}
