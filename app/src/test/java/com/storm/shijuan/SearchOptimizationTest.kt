package com.storm.shijuan

import com.storm.shijuan.data.*
import com.storm.shijuan.ui.aggregateAndRankSearchResults
import org.junit.Assert.*
import org.junit.Test

class SearchOptimizationTest {

    @Test
    fun `NovelAliasHelper normalizes traditional Chinese and avoids NaN on punctuation queries`() {
        val qSimp = NovelAliasHelper.prepareQuery("败北女角太多了")
        val scoreTrad = NovelAliasHelper.matchScore("敗北女角太多了！", "雨森焚火", qSimp)
        assertEquals(3.0, scoreTrad, 0.001)

        val qTrad = NovelAliasHelper.prepareQuery("敗犬女主角太多了")
        val scoreAlias = NovelAliasHelper.matchScore("败北女角太多了！", "雨森焚火", qTrad)
        assertTrue("Expected strong alias match, got $scoreAlias", scoreAlias >= 2.0)

        // 纯标点查询不应除零或产生 NaN
        val punctPrepared = NovelAliasHelper.prepareQuery("……！？（）")
        assertTrue(punctPrepared.isEmpty)
        val punctScore = NovelAliasHelper.matchScore("凡人修仙传", "忘语", "……！？（）")
        assertEquals(0.0, punctScore, 0.0)
        assertFalse(punctScore.isNaN())
    }

    @Test
    fun `NovelAliasHelper scores all merged authors without being penalized by anonymous first author`() {
        val prepared = NovelAliasHelper.prepareQuery("爱潜水的乌贼")
        val score = NovelAliasHelper.matchScore(
            targetTitle = "宿命之环",
            targetAuthors = listOf("佚名", "爱潜水的乌贼"),
            prepared = prepared,
        )
        assertTrue("Expected strong author match, got $score", score >= 2.0)
    }

    @Test
    fun `aggregateAndRankSearchResults merges trad-simp same book and splits same-title different authors`() {
        val resA = SourceResult(
            sourceId = "s1",
            sourceName = "源1",
            ok = true,
            books = listOf(
                Book(name = "詭秘之主", author = "愛潛水的烏賊", url = "https://s1/1", sourceId = "s1", sourceName = "源1"),
                Book(name = "重生", author = "张三", url = "https://s1/2", sourceId = "s1", sourceName = "源1"),
            ),
        )
        val resB = SourceResult(
            sourceId = "s2",
            sourceName = "源2",
            ok = true,
            books = listOf(
                Book(name = "诡秘之主", author = "乌贼", url = "https://s2/1", sourceId = "s2", sourceName = "源2"),
                Book(name = "重生", author = "李四", url = "https://s2/2", sourceId = "s2", sourceName = "源2"),
            ),
        )
        val resC = SourceResult(
            sourceId = "s3",
            sourceName = "源3",
            ok = true,
            books = listOf(
                Book(name = "诡秘之主", author = "佚名", url = "https://s3/1", sourceId = "s3", sourceName = "源3"),
            ),
        )

        val merged = aggregateAndRankSearchResults(
            results = mapOf("s1" to resA, "s2" to resB, "s3" to resC),
            filterSource = null,
            searched = "诡秘之主",
            sourceOrderMap = mapOf("s1" to 0, "s2" to 1, "s3" to 2),
        )

        // 诡秘之主（繁+简+佚名）合并为 1 条并置顶，优先显示简体书名
        assertEquals(3, merged.size)
        val top = merged.first()
        assertEquals("诡秘之主", top.name)
        assertEquals(3, top.sources.size)

        // 两本《重生》作者不同（张三 vs 李四），必须拆分为两条且 groupKey 互不冲突
        val chongsheng = merged.filter { it.name == "重生" }
        assertEquals(2, chongsheng.size)
        assertNotEquals(chongsheng[0].groupKey, chongsheng[1].groupKey)
        assertEquals(setOf("张三", "李四"), chongsheng.flatMap { it.authors }.toSet())
    }

    @Test
    fun `SearchCache caches HTTP 200 explicit no-hit and enforces max entry bound`() {
        SearchCache.clear()
        val noHit = SourceResult("s1", "源1", ok = false, error = "这个站没有这本书", httpCode = 200)
        SearchCache.putNoHit("s1", "冷门无结果书", noHit)
        assertNotNull(SearchCache.get("s1", "冷门无结果书"))
        assertTrue(SearchCache.hasFresh("s1", "冷门无结果书"))

        // 非 200 或网络错误不得进入 no-hit 缓存
        val err502 = SourceResult("s1", "源1", ok = false, error = "502 Bad Gateway", httpCode = 502)
        SearchCache.putNoHit("s1", "502词", err502)
        assertNull(SearchCache.get("s1", "502词"))

        // 写入超上限条目，确认自动淘汰不会无限增长
        val dummyBook = listOf(Book(name = "测试", author = "甲", url = "https://x/1", sourceId = "s1", sourceName = "源1"))
        val hit = SourceResult("s1", "源1", ok = true, books = dummyBook, httpCode = 200)
        for (i in 0..SearchCache.MAX_ENTRIES + 80) {
            SearchCache.put("s1", "kw_$i", hit)
        }
        assertTrue("Cache size ${SearchCache.size()} exceeded cap", SearchCache.size() <= SearchCache.MAX_ENTRIES)
        SearchCache.clear()
    }

    @Test
    fun `BookRepo prioritizes cached and local index sources ahead of slow sources`() {
        SearchCache.clear()
        val cachedSrc = Source(id = "cached_src", name = "缓存源", group = "网文", base = "https://a.test", status = "local")
        val wenkuSrc = Source(id = "wenku8", name = "轻小说文库", group = "轻小说", base = "https://www.wenku8.cc", status = "verified")
        val verifiedSrc = Source(id = "fast_src", name = "优质源", group = "网文", base = "https://b.test", status = "verified")
        val fanqieSrc = Fanqie.source

        val dummyBook = listOf(Book(name = "诡秘之主", author = "乌贼", url = "https://a.test/1", sourceId = "cached_src", sourceName = "缓存源"))
        SearchCache.put("cached_src", "诡秘之主", SourceResult("cached_src", "缓存源", true, dummyBook, httpCode = 200))

        val pCached = BookRepo.sourceDispatchPriority(cachedSrc, "诡秘之主")
        val pWenku = BookRepo.sourceDispatchPriority(wenkuSrc, "诡秘之主")
        val pVerified = BookRepo.sourceDispatchPriority(verifiedSrc, "诡秘之主")
        val pFanqie = BookRepo.sourceDispatchPriority(fanqieSrc, "诡秘之主")

        assertTrue(pCached < pWenku)
        assertTrue(pWenku < pVerified)
        assertTrue(pVerified < pFanqie)
        SearchCache.clear()
    }

    @Test
    fun `ComicRepo merge deduplicates traditional and simplified comic titles`() {
        val hit1 = ComicHit(
            sourceId = "dm5",
            sourceName = "动漫屋",
            list = listOf(Comic(name = "進擊的巨人", author = "諫山創", cover = "", url = "https://a/1", sourceId = "dm5", sourceName = "动漫屋")),
            ok = true,
            ms = 100,
        )
        val hit2 = ComicHit(
            sourceId = "baozi",
            sourceName = "包子漫画",
            list = listOf(Comic(name = "进击的巨人", author = "谏山创", cover = "", url = "https://b/1", sourceId = "baozi", sourceName = "包子漫画")),
            ok = true,
            ms = 120,
        )
        val merged = ComicRepo.merge(listOf(hit1, hit2), "进击的巨人")
        assertEquals(1, merged.size)
    }
}
