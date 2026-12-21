package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShijuanDeepLinkTest {

    @Test
    fun compactBookLinkIsShortAndRoundTrips() {
        val book = Book(
            sourceId = "fanqie",
            url = "https://fanqienovel.com/page/7143038691944959011",
            name = "诡秘之主",
            author = "爱潜水的乌贼",
            cover = "https://example.com/very/long/cover/url.jpg?w=300&h=400",
        )
        val link = ShijuanDeepLink.buildBookLink(book)
        assertTrue(link.startsWith("shijuan://o/"))
        assertTrue("Expected compact link < 100 chars, got ${link.length}: $link", link.length < 100)

        val parsed = ShijuanDeepLink.parse(link) as ShijuanDeepLinkTarget.OpenBook
        assertEquals(book.sourceId, parsed.book.sourceId)
        assertEquals(book.url, parsed.book.url)
        assertEquals(book.name, parsed.book.name)
    }

    @Test
    fun compactComicLinkAndClipboardExtractionWork() {
        val comic = Comic(
            sourceId = "dm5",
            url = "https://www.dm5.com/manhua-test/",
            name = "电锯人",
        )
        val shareText = ShijuanDeepLink.buildComicShareText(comic)
        val extracted = ShijuanDeepLink.extractFromText(shareText) as ShijuanDeepLinkTarget.OpenComic
        assertEquals(comic.sourceId, extracted.comic.sourceId)
        assertEquals(comic.url, extracted.comic.url)
        assertEquals(comic.name, extracted.comic.name)
    }

    @Test
    fun legacyQueryLinksAndInvalidRejection() {
        val legacy = "shijuan://book?s=fanqie&u=https%3A%2F%2Ffanqienovel.com%2Fpage%2F123&n=%E6%B5%8B%E8%AF%95"
        val parsed = ShijuanDeepLink.parse(legacy) as ShijuanDeepLinkTarget.OpenBook
        assertEquals("fanqie", parsed.book.sourceId)
        assertEquals("https://fanqienovel.com/page/123", parsed.book.url)
        assertEquals("测试", parsed.book.name)

        assertNull(ShijuanDeepLink.parse("https://example.com/book"))
        assertNull(ShijuanDeepLink.parse("shijuan://book?s=fanqie"))
        assertNull(ShijuanDeepLink.parse("shijuan://o/invalid!!!"))
        assertNull(ShijuanDeepLink.extractFromText("这里没有任何拾卷链接"))
    }
}
