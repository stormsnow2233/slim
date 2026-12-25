package com.storm.shijuan

import com.storm.shijuan.data.BookRepo
import com.storm.shijuan.data.Net
import com.storm.shijuan.data.SfacgApi
import com.storm.shijuan.data.Source
import com.storm.shijuan.data.Sources
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SfacgApiTest {

    @Test
    fun computeSignMatchesDeterministicVectorAndFormat() {
        val sign = SfacgApi.computeSign(
            nonce = "11111111-2222-3333-4444-555555555555",
            timestamp = "1700000000000",
            deviceToken = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE",
        )
        assertEquals(32, sign.length)
        assertTrue(sign.matches(Regex("^[0-9A-F]{32}$")))
        assertEquals("B0A6417B2FD335502CC3AF68FC27774C", sign)
    }

    @Test
    fun extractIdsAndDirectHostCoverage() {
        assertEquals("791643", SfacgApi.extractNovelId("https://m.sfacg.com/b/791643/"))
        assertEquals("123456", SfacgApi.extractNovelId("https://book.sfacg.com/Novel/123456/"))
        assertEquals("998877", SfacgApi.extractNovelId("https://api.sfacg.com/novels/998877"))
        assertEquals("10091317", SfacgApi.extractChapterId("https://m.sfacg.com/c/10091317/"))
        assertEquals("556677", SfacgApi.extractChapterId("https://book.sfacg.com/Novel/123456/111/556677/"))
        assertTrue(Net.isDomesticDirectHost("api.sfacg.com"))
        assertTrue(Net.isDomesticDirectHost("m.sfacg.com"))
    }

    @Test
    fun parseDirsJsonHandlesVolumesVipAndSkipFilters() {
        val raw = JSONObject(
            """
            {
              "status": { "httpCode": 200 },
              "data": {
                "volumeList": [
                  {
                    "title": "人设画廊",
                    "chapterList": [
                      { "chapId": 1001, "title": "女主立绘", "isVip": false, "needFireMoney": 0 }
                    ]
                  },
                  {
                    "title": "第一卷 魔王再临",
                    "chapterList": [
                      { "chapId": 2001, "title": "序章", "isVip": false, "needFireMoney": 0 },
                      { "chapId": 2002, "title": "插图页", "isVip": false, "needFireMoney": 0 },
                      { "chapId": 2003, "title": "第一章 苏醒", "isVip": true, "needFireMoney": 0 },
                      { "chapId": 2004, "title": "第二章 契约", "isVip": false, "needFireMoney": 15 }
                    ]
                  }
                ]
              }
            }
            """.trimIndent(),
        )

        val chapters = SfacgApi.parseDirsJson(
            json = raw,
            skipVolumeRegex = "人设|画廊",
            skipChapterRegex = "插图",
        )
        assertEquals(3, chapters.size)
        assertEquals(listOf("序章", "第一章 苏醒", "第二章 契约"), chapters.map { it.name })
        assertEquals(listOf(0, 1, 2), chapters.map { it.index })
        assertEquals(listOf(false, true, true), chapters.map { it.isVip })
        assertEquals("https://m.sfacg.com/c/2001/", chapters[0].url)
        assertEquals("第一卷 魔王再临", chapters[0].volume)
    }

    @Test
    fun parseMobileChapterHtmlExtractsTextImagesEntitiesAndDetectsVipLock() {
        val normalHtml = """
            <html>
            <head><title>测试章节</title></head>
            <body>
            <div class="yuedu Content_Frame" style="margin-top:0.4rem;">
              <div style="text-indent: 2em;">
                开篇第一段&nbsp;&amp;&nbsp;试炼&hellip;
                <p>第二段&#x4E2D;&#x6587;内容。</p>
                <p><img src="http://rs.sfacg.com/web/novel/images/test.jpg" /></p>
                <p>   </p>
              </div>
            </div>
            <div class="yuedu_menu">底部菜单不应被提取</div>
            </body>
            </html>
        """.trimIndent()

        val okRes = SfacgApi.parseMobileChapterHtml(normalHtml, "https://m.sfacg.com/c/123/", "第一章")
        assertTrue(okRes.isSuccess)
        val content = okRes.getOrThrow()
        assertEquals("第一章", content.title)
        assertTrue(content.text.contains("开篇第一段 & 试炼…"))
        assertTrue(content.text.contains("第二段中文内容。"))
        assertTrue(content.text.contains("<!--image-->https://rs.sfacg.com/web/novel/images/test.jpg<!--image-->"))
        assertFalse(content.text.contains("底部菜单不应被提取"))

        val vipHtml1 = """
            <div class="yuedu Content_Frame"><p>本章节为VIP章节必须登录购买后才可阅读</p></div>
            <div class="yuedu_menu"></div>
        """.trimIndent()
        assertTrue(SfacgApi.parseMobileChapterHtml(vipHtml1).exceptionOrNull() is SfacgApi.VipChapterRequired)

        val vipHtml2 = """
            <div class="yuedu Content_Frame"></div>
            <div class="yuedu_menu"><a href="/login">点击登录</a></div>
        """.trimIndent()
        assertTrue(SfacgApi.parseMobileChapterHtml(vipHtml2).exceptionOrNull() is SfacgApi.VipChapterRequired)

        val emptyHtml = """
            <div class="yuedu Content_Frame"></div>
            <div class="yuedu_menu"></div>
        """.trimIndent()
        val emptyRes = SfacgApi.parseMobileChapterHtml(emptyHtml)
        assertTrue(emptyRes.isFailure)
        assertFalse(emptyRes.exceptionOrNull() is SfacgApi.VipChapterRequired)
    }

    @Test
    fun liveSearchDetailTocAndChapter() {
        val source = Sources.byId(SfacgApi.ID) ?: Source(
            id = SfacgApi.ID,
            name = "SF轻小说",
            group = "轻小说",
            base = "https://m.sfacg.com",
            apiKind = SfacgApi.ID,
        )
        val search = BookRepo.searchSource(source, "魔王")
        assumeTrue("SF API unreachable in current network: ${search.error}", search.ok)
        assertTrue("Expected search results for 魔王", search.books.isNotEmpty())

        val firstBook = search.books.first()
        val detailed = BookRepo.getDetail(source, firstBook)
        assertTrue(detailed.name.isNotBlank())

        val tocRes = BookRepo.getToc(source, detailed)
        assumeTrue("SF TOC request failed: ${tocRes.exceptionOrNull()?.message}", tocRes.isSuccess)
        val chapters = tocRes.getOrThrow().chapters
        assertTrue("Expected non-empty TOC", chapters.isNotEmpty())

        val vipCount = chapters.count { it.isVip }
        val freeChapter = chapters.firstOrNull { !it.isVip } ?: chapters.first()
        val chapRes = BookRepo.getChapter(source, freeChapter)
        assumeTrue("SF mobile chapter fetch failed: ${chapRes.exceptionOrNull()?.message}", chapRes.isSuccess)
        val chapText = chapRes.getOrThrow().text
        assertTrue("Expected readable chapter text, got len=${chapText.length}", chapText.length > 50)

        println(
            "SF_LIVE_OK: searchCount=${search.books.size}, book=${detailed.name}, " +
                "tocCount=${chapters.size}, vipCount=$vipCount, " +
                "chapter=${freeChapter.name}, chapterChars=${chapText.length}",
        )
    }
}
