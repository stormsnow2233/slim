package com.storm.shijuan.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchCooldownAndFanqieSearchTest {

    private val testSourceIds = listOf(
        "test_404",
        "test_401",
        "test_403",
        "test_empty",
        "test_rule_invalid",
        "test_502",
        "test_504",
        "test_conn_refused",
        "test_timeout",
        "test_dns",
        "test_cd_display",
        "wenku8",
    )

    @After
    fun tearDown() {
        testSourceIds.forEach { BookRepo.clearFailureStateForTest(it) }
    }

    @Test
    fun recordFailureDoesNotBlacklistOn404OrAuthOrEmptyHits() {
        repeat(3) {
            BookRepo.recordFailure("test_404", SourceStatus.SITE_ERROR, 404, "HTTP 404 Not Found")
            BookRepo.recordFailure("test_401", SourceStatus.NEEDS_LOGIN, 401, "搜索需在网页中登录后使用")
            BookRepo.recordFailure("test_403", SourceStatus.ACCESS_RESTRICTED, 403, "HTTP 403 Forbidden")
            BookRepo.recordFailure("test_empty", SourceStatus.UNVERIFIED, 200, "没搜到这本书")
            BookRepo.recordFailure("test_rule_invalid", SourceStatus.RULE_INVALID, 200, "站点改版，没有搜索结果")
        }

        assertFalse("404 must not blacklist source", BookRepo.isBlacklisted("test_404"))
        assertFalse("401/NEEDS_LOGIN must not blacklist source", BookRepo.isBlacklisted("test_401"))
        assertFalse("403 must not blacklist source", BookRepo.isBlacklisted("test_403"))
        assertFalse("empty search result must not blacklist source", BookRepo.isBlacklisted("test_empty"))
        assertFalse("RULE_INVALID must not blacklist source", BookRepo.isBlacklisted("test_rule_invalid"))
    }

    @Test
    fun recordFailureBlacklistsOn5xxAndTransportErrorsWithReasonableCap() {
        BookRepo.recordFailure("test_502", SourceStatus.SITE_ERROR, 502, "HTTP 502 Bad Gateway")
        assertTrue("502 should trigger cooldown", BookRepo.isBlacklisted("test_502"))
        val firstSec = BookRepo.remainingCooldownSec("test_502")
        assertTrue("1st failure cooldown should be ~20s, got $firstSec", firstSec in 15L..21L)

        // Repeated failures must stay capped at <= 60s
        repeat(5) {
            BookRepo.recordFailure("test_502", SourceStatus.SITE_ERROR, 502, "HTTP 502 Bad Gateway")
        }
        val cappedSec = BookRepo.remainingCooldownSec("test_502")
        assertTrue("Repeated 502 cooldown should be capped at <= 60s, got $cappedSec", cappedSec in 50L..61L)

        BookRepo.recordFailure("test_504", SourceStatus.SITE_ERROR, 504, "HTTP 504 Gateway Timeout")
        assertTrue("504 should trigger cooldown", BookRepo.isBlacklisted("test_504"))

        BookRepo.recordFailure("test_conn_refused", SourceStatus.SITE_ERROR, 0, "连接被拒绝 (ConnectException)")
        assertTrue("Connection refused should trigger cooldown", BookRepo.isBlacklisted("test_conn_refused"))

        BookRepo.recordFailure("test_timeout", SourceStatus.SITE_ERROR, 0, "SocketTimeoutException: read timed out")
        assertTrue("SocketTimeout should trigger cooldown", BookRepo.isBlacklisted("test_timeout"))

        BookRepo.recordFailure("test_dns", SourceStatus.SITE_ERROR, 0, "DNS 域名解析失败")
        assertTrue("DNS failure should trigger cooldown", BookRepo.isBlacklisted("test_dns"))
    }

    @Test
    fun searchAllDisplaysActualRemainingCooldownSeconds() {
        val src = Source(id = "test_cd_display", name = "测试冷却源", group = "测试", base = "https://example.invalid")
        BookRepo.markFailed(src.id, 45_000L)

        val results = mutableListOf<SourceResult>()
        BookRepo.searchAll(listOf(src), "测试书名") { results.add(it) }

        assertEquals(1, results.size)
        val err = results.first().error
        assertFalse("Should not hardcode 20s when ~45s remains: $err", err.contains("20秒内跳过"))
        assertTrue("Should show actual remaining seconds (~44-45s): $err", err.contains("45秒内跳过") || err.contains("44秒内跳过"))
    }

    @Test
    fun searchAllNeverSkipsWenku8DueToCooldown() {
        BookRepo.markFailed("wenku8", 60_000L)
        assertTrue(BookRepo.isBlacklisted("wenku8"))

        // Using a source stub with id="wenku8" and no search rule verifies searchAll does NOT short-circuit it as cooldown
        val wenku8Stub = Source(id = "wenku8", name = "轻小说文库", group = "轻小说", base = "https://www.wenku8.cc")
        val results = mutableListOf<SourceResult>()
        BookRepo.searchAll(listOf(wenku8Stub), "不存在的随机测试关键词xyz987654") { results.add(it) }

        assertEquals(1, results.size)
        assertFalse("wenku8 must never be skipped with cooldown error", results.first().error.contains("冷却中"))
    }

    @Test
    fun fanqieMobileParseSearchResponseExtractsBooksAccurately() {
        val sampleJson = """
            {
              "code": 0,
              "message": "success",
              "search_tabs": [
                {
                  "tab_type": 3,
                  "data": [
                    {
                      "book_data": [
                        {
                          "book_id": "7143038691944959011",
                          "book_name": "十日终焉",
                          "author": "杀虫队队员",
                          "abstract": "当我以为这只是寻常的一天时...",
                          "thumb_url": "http://p3-novel.byteimg.com/origin/cover1.jpg",
                          "category": "悬疑脑洞",
                          "word_number": "2850000",
                          "last_chapter_title": "第1358章 终焉"
                        },
                        {
                          "book_id": "7143038691944959011",
                          "book_name": "十日终焉（重复条目）",
                          "author": "杀虫队队员"
                        },
                        {
                          "book_id": "7276384138653862966",
                          "book_name": "我不是戏神",
                          "author": "三九音域",
                          "abstract": "赤色流星划过天际后...",
                          "thumb_url": "https://p3-novel.byteimg.com/origin/cover2.jpg",
                          "category": "都市高武",
                          "word_number": "9500",
                          "last_chapter_title": "第500章 戏幕"
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val books = FanqieMobile.parseSearchResponse(sampleJson, limit = 10)
        assertEquals(2, books.size)

        val first = books[0]
        assertEquals("十日终焉", first.name)
        assertEquals("杀虫队队员", first.author)
        assertEquals("https://fanqienovel.com/page/7143038691944959011", first.url)
        assertEquals("https://p3-novel.byteimg.com/origin/cover1.jpg", first.cover)
        assertEquals("当我以为这只是寻常的一天时...", first.intro)
        assertEquals("悬疑脑洞", first.kind)
        assertEquals("285万字", first.wordCount)
        assertEquals("第1358章 终焉", first.latest)
        assertEquals(Fanqie.ID, first.sourceId)
        assertEquals(Fanqie.source.name, first.sourceName)

        val second = books[1]
        assertEquals("我不是戏神", second.name)
        assertEquals("9500字", second.wordCount)

        // Limit enforcement & invalid JSON safety
        assertEquals(1, FanqieMobile.parseSearchResponse(sampleJson, limit = 1).size)
        assertTrue(FanqieMobile.parseSearchResponse("not-json").isEmpty())
    }
}
