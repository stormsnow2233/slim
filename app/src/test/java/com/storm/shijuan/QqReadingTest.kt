package com.storm.shijuan

import com.storm.shijuan.data.BookRepo
import com.storm.shijuan.data.Chapter
import com.storm.shijuan.data.Net
import com.storm.shijuan.data.NovelContentCache
import com.storm.shijuan.data.QqReading
import com.storm.shijuan.data.Sources
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class QqReadingTest {
    @Test fun catalogDeduplicatesBothOrdersAndIgnoresOtherBooks() {
        fun row(book: Int, chapter: Int, locked: Boolean = false): String {
            val lock = if (locked) """ <i class="lock"></i>""" else ""
            return """<li><a class="list-a" href="//book.qq.com/book-read/$book/$chapter"><span class="name">第${chapter}章</span></a>$lock</li>"""
        }
        val catalog = "<ul class='book-dir'>${row(42, 10, locked = true)}${row(42, 2)}</ul>" +
            "<ul class='book-dir'>${row(42, 2)}${row(42, 10)}${row(24, 1)}</ul>"
        val chapters = QqReading.parseChapters("42", catalog)
        assertEquals(listOf("第2章", "第10章"), chapters.map { it.name })
        assertEquals(listOf(0, 1), chapters.map { it.index })
        assertEquals(listOf(false, true), chapters.map { it.isVip })
    }

    @Test fun purchaseNoticeTakesPrecedenceOverReadablePreview() {
        val chapter = Chapter("第一章", "https://book.qq.com/book-read/42/1")
        val article = "<div class='chapter-content' id='article'><p>第一段</p><p>第二段</p></div>"
        assertEquals("第一段\n第二段", QqReading.chapter(chapter, article).getOrThrow().text)
        val gated = QqReading.chapter(chapter, "$article<div class='purchase'>订阅</div>")
        assertTrue(gated.exceptionOrNull() is QqReading.SubscriptionRequired)
        assertTrue(QqReading.chapter(chapter, "<div class='rec-book'>推荐书单</div>").isFailure)
    }

    @Test fun detectsFontEncryptedEmptyArticle() {
        val chapter = Chapter("完结感言", "https://book.qq.com/book-read/55191363/653")
        val html = """<div id="article" class="chapter-content isTxt font-encrypt"></div>"""
        val result = QqReading.chapter(chapter, html)
        assertTrue(result.exceptionOrNull() is QqReading.FontEncrypted)
    }

    @Test fun recognizes404EmptySearchAndDirectHosts() {
        assertTrue(QqReading.isEmptySearchResponse(404, """<div class="error-page"><div class="title">暂无结果，换个词试试～</div></div>"""))
        assertFalse(QqReading.isEmptySearchResponse(500, "暂无结果"))
        assertFalse(QqReading.isEmptySearchResponse(404, "<html><body>Not Found</body></html>"))
        assertTrue(Net.isDomesticDirectHost("book.qq.com"))
        assertTrue(Net.isDomesticDirectHost("wfqqreader-1252317822.image.myqcloud.com"))
        assertFalse(QqReading.source.enabledByDefault)
        assertFalse(Sources.defaultEnabled.contains(QqReading.ID))
    }

    @Test fun officialSearchDetailCatalogAndReader() {
        assumeTrue(System.getenv("SHIJUAN_QQ_LIVE_TEST") == "1")
        val source = requireNotNull(Sources.byId(QqReading.ID))
        val search = BookRepo.searchSource(source, "三体")
        assertTrue(search.error, search.ok)
        val book = search.books.single { it.url == "https://book.qq.com/book-detail/695233" }
        assertEquals("刘慈欣", book.author)
        val (details, result) = BookRepo.getDetailAndToc(source, book)
        assertEquals("刘慈欣", details.author)
        assertTrue(details.wordCount.toInt() > 800_000)
        val chapters = result.getOrThrow().chapters
        assertEquals(89, chapters.size)
        assertTrue(chapters.first().url.endsWith("/1"))
        assertFalse(chapters.first().isVip)
        assertTrue(chapters.last().isVip)
        assertTrue(BookRepo.getChapter(source, chapters.first()).getOrThrow().text.length > 100)
        assertTrue(BookRepo.getChapter(source, chapters.last()).exceptionOrNull() is QqReading.SubscriptionRequired)
        assertNull(NovelContentCache.get(source.id, chapters.last().url))
    }
}
