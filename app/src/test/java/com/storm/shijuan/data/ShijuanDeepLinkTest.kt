package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShijuanDeepLinkTest {

    @Test
    fun bookLinkRoundTripPreservesFields() {
        val book = Book(
            sourceId = "fanqie",
            url = "https://fanqienovel.com/page/7143038691944959011",
            name = "诡秘之主",
            author = "爱潜水的乌贼",
            cover = "https://example.com/cover.jpg?w=300&h=400",
            kind = "奇幻",
        )
        val link = ShijuanDeepLink.buildBookLink(book)
        assertTrue(link.startsWith("shijuan://book?"))

        val parsed = ShijuanDeepLink.parse(link) as ShijuanDeepLinkTarget.OpenBook
        assertEquals(book.sourceId, parsed.book.sourceId)
        assertEquals(book.url, parsed.book.url)
        assertEquals(book.name, parsed.book.name)
        assertEquals(book.author, parsed.book.author)
        assertEquals(book.cover, parsed.book.cover)
        assertEquals(book.kind, parsed.book.kind)
    }

    @Test
    fun comicLinkRoundTripAndInvalidRejection() {
        val comic = Comic(
            sourceId = "dm5",
            url = "https://www.dm5.com/manhua-test/",
            name = "电锯人",
            author = "藤本树",
            cover = "https://example.com/c.webp",
        )
        val link = ShijuanDeepLink.buildComicLink(comic)
        assertTrue(link.startsWith("shijuan://comic?"))

        val parsed = ShijuanDeepLink.parse(link) as ShijuanDeepLinkTarget.OpenComic
        assertEquals(comic.sourceId, parsed.comic.sourceId)
        assertEquals(comic.url, parsed.comic.url)
        assertEquals(comic.name, parsed.comic.name)
        assertEquals(comic.author, parsed.comic.author)
        assertEquals(comic.cover, parsed.comic.cover)

        assertNull(ShijuanDeepLink.parse("https://example.com/book"))
        assertNull(ShijuanDeepLink.parse("shijuan://book?s=fanqie"))
        assertNull(ShijuanDeepLink.parse("shijuan://unknown?s=a&u=b"))
    }
}
