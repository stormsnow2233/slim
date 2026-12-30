package com.storm.shijuan

import com.storm.shijuan.data.source.novel.BookRepo
import com.storm.shijuan.data.source.comic.ComicRepo
import com.storm.shijuan.data.source.novel.Source
import com.storm.shijuan.data.source.novel.SourceHealthReporter
import com.storm.shijuan.data.source.novel.Sources
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 书源健康度 JVM 主动探测入口与离线单元测试：
 * - 默认（未设置 PROBE_LIVE=true）仅运行毫秒级离线校验，不影响常规单测。
 * - 在私有健康中心 GitHub Actions 中设置 PROBE_LIVE=true 时，执行全部内置小说源 + 漫画源实测探测，
 *   并输出结构化 JSON 报告到 PROBE_OUTPUT_FILE（默认 probe-report.json）。
 */
class SourceHealthProbeRunner {

    @Test
    fun classifyFailTypeAndWhitelistWorkOffline() {
        assertEquals("", SourceHealthReporter.classifyFailType(true, 200, ""))
        assertEquals("HTTP_403", SourceHealthReporter.classifyFailType(false, 403, "Forbidden"))
        assertEquals("HTTP_429", SourceHealthReporter.classifyFailType(false, 429, "Too Many Requests"))
        assertEquals("HTTP_5XX", SourceHealthReporter.classifyFailType(false, 502, "Bad Gateway"))
        assertEquals("TIMEOUT", SourceHealthReporter.classifyFailType(false, 0, "SocketTimeoutException: timed out"))
        assertEquals("NETWORK", SourceHealthReporter.classifyFailType(false, 0, "UnknownHostException"))
        assertEquals("PARSE_EMPTY", SourceHealthReporter.classifyFailType(false, 200, "目录解析失败"))

        assertTrue(SourceHealthReporter.isBuiltinSource("wenku8"))
        assertTrue(SourceHealthReporter.isBuiltinSource("manhuagui"))
        com.storm.shijuan.data.source.SourcePackBridge.extraComicSource("jm")?.let { jm ->
            assertFalse(SourceHealthReporter.isBuiltinSource(jm.id))
        }
        assertFalse(SourceHealthReporter.isBuiltinSource("local"))
        assertFalse(SourceHealthReporter.isBuiltinSource("custom_user_source_xyz"))

        val sanitizedUrl = SourceHealthReporter.sanitizeErrorMessage(
            "HTTP 404\tGET https://example.com/search?q=secret_title&token=abc123\nSocketTimeoutException: timed out"
        )
        assertEquals("HTTP 404 GET <url> SocketTimeoutException: timed out", sanitizedUrl)
        assertFalse(sanitizedUrl.contains("example.com"))
        assertFalse(sanitizedUrl.contains("secret_title"))
        assertFalse(sanitizedUrl.contains("token="))
        assertTrue(sanitizedUrl.contains("HTTP 404"))
        assertTrue(sanitizedUrl.contains("SocketTimeoutException"))

        assertEquals("(<url>)", SourceHealthReporter.sanitizeErrorMessage("(http://sub.domain.test/p?k=v)"))

        val sanitizedQuery = SourceHealthReporter.sanitizeErrorMessage(
            "Failed   /api/chapter?bookId=9981&uid=42）  HTTP 502"
        )
        assertEquals("Failed /api/chapter?<redacted>） HTTP 502", sanitizedQuery)
        assertFalse(sanitizedQuery.contains("bookId"))
        assertFalse(sanitizedQuery.contains("uid=42"))
        assertTrue(sanitizedQuery.contains("HTTP 502"))

        assertEquals("", SourceHealthReporter.sanitizeErrorMessage("  \n\t  "))
        val longSanitized = SourceHealthReporter.sanitizeErrorMessage(
            "SocketTimeoutException " + "a".repeat(200)
        )
        assertEquals(160, longSanitized.length)
        assertTrue(longSanitized.startsWith("SocketTimeoutException "))
    }

    @Test
    fun runActiveProbes() {
        if (System.getenv("PROBE_LIVE") != "true") {
            return
        }

        val events = JSONArray()
        val benchmarks = JSONArray()
        val summaries = JSONArray()

        // 1. 探测全部内置小说源
        for (src in Sources.ALL) {
            probeNovelSource(src, events, benchmarks, summaries)
        }

        // 2. 探测全部内置漫画源
        val comicSources = ComicRepo.sources + listOfNotNull(com.storm.shijuan.data.source.SourcePackBridge.extraComicSource("jm"))
        for (csrc in comicSources) {
            probeComicSource(csrc.id, csrc.name, events, benchmarks, summaries)
        }

        val report = JSONObject().apply {
            put("generatedAt", System.currentTimeMillis())
            put("events", events)
            put("benchmarks", benchmarks)
            put("summaries", summaries)
        }

        val outPath = System.getenv("PROBE_OUTPUT_FILE")?.takeIf { it.isNotBlank() } ?: "probe-report.json"
        val outFile = File(outPath)
        outFile.parentFile?.mkdirs()
        outFile.writeText(report.toString(2), Charsets.UTF_8)
        println("[SourceHealthProbe] Wrote ${events.length()} events, ${benchmarks.length()} benchmarks to ${outFile.absolutePath}")
    }

    private fun benchmarkForNovel(src: Source): Pair<String, String> = when {
        src.probeKeyword.isNotBlank() -> src.probeKeyword to src.group.ifBlank { "轻小说" }
        src.id == "qqreading" -> "三体" to "出版书"
        src.id == "fanqie" -> "十日终焉" to "番茄热门"
        src.group.contains("轻小说") -> "魔王" to "轻小说"
        else -> "凡人修仙传" to "网文"
    }

    private fun probeNovelSource(
        src: Source,
        events: JSONArray,
        benchmarks: JSONArray,
        summaries: JSONArray,
    ) {
        val (workTitle, workCategory) = benchmarkForNovel(src)
        var tSearch = System.currentTimeMillis()
        var searchRes = runCatching {
            BookRepo.searchSource(src, workTitle, deadlineMs = tSearch + 30_000L)
        }.getOrNull()
        var searchMs = System.currentTimeMillis() - tSearch

        // 海外 CI 节点偶发单次超时（如 ESJ Zone），轻量重试一次避免误报
        if (searchRes == null || (!searchRes.ok && SourceHealthReporter.classifyFailType(false, searchRes.httpCode, searchRes.error) == "TIMEOUT")) {
            tSearch = System.currentTimeMillis()
            searchRes = runCatching {
                BookRepo.searchSource(src, workTitle, deadlineMs = tSearch + 30_000L)
            }.getOrNull()
            searchMs = System.currentTimeMillis() - tSearch
        }

        if (searchRes == null || !searchRes.ok || searchRes.books.isEmpty()) {
            val httpCode = searchRes?.httpCode ?: 0
            val err = searchRes?.error?.ifBlank { "搜索无匹配结果" } ?: "搜索异常"
            val failType = SourceHealthReporter.classifyFailType(false, httpCode, err)
            events.put(eventJson(src.id, "search", false, searchMs, httpCode, failType, err))
            benchmarks.put(benchJson(src.id, workTitle, workCategory, false, "search", searchMs, failType, err))
            summaries.put(summaryJson(src.id, false, "搜索失败($failType): $err"))
            return
        }

        events.put(eventJson(src.id, "search", true, searchMs, searchRes.httpCode, "", ""))

        val candidates = searchRes.books.take(5)
        var lastStage = "toc"
        var lastMs = 0L
        var lastErr = "目录为空"
        var tocSucceededOnce = false
        var bestTocMs = 0L

        for (book in candidates) {
            val tToc = System.currentTimeMillis()
            val tocRes = runCatching { BookRepo.getToc(src, book) }
            val tocMs = System.currentTimeMillis() - tToc
            val toc = tocRes.getOrNull()?.getOrNull()

            if (toc == null || toc.chapters.size < 2) {
                lastStage = "toc"
                lastMs = tocMs
                lastErr = tocRes.exceptionOrNull()?.message
                    ?: tocRes.getOrNull()?.exceptionOrNull()?.message
                    ?: "目录章节过少(${toc?.chapters?.size ?: 0}章)"
                continue
            }

            if (!tocSucceededOnce) {
                tocSucceededOnce = true
                bestTocMs = tocMs
            }

            val sampleChapters = listOfNotNull(
                toc.chapters.firstOrNull(),
                toc.chapters.getOrNull(toc.chapters.size / 2),
                toc.chapters.getOrNull(toc.chapters.size / 4),
            ).distinctBy { it.url }

            for (ch in sampleChapters) {
                val tContent = System.currentTimeMillis()
                val chRes = runCatching { BookRepo.getChapter(src, ch, totalTimeoutMs = 20_000L) }
                val contentMs = System.currentTimeMillis() - tContent
                val textLen = chRes.getOrNull()?.getOrNull()?.text?.count { !it.isWhitespace() } ?: 0
                if (textLen >= 80) {
                    events.put(eventJson(src.id, "toc", true, tocMs, 200, "", ""))
                    events.put(eventJson(src.id, "content", true, contentMs, 200, "", ""))
                    benchmarks.put(
                        benchJson(
                            src.id,
                            workTitle,
                            workCategory,
                            true,
                            "content",
                            searchMs + tocMs + contentMs,
                            "",
                            "目录 ${toc.chapters.size} 章 / 正文 $textLen 字",
                        )
                    )
                    summaries.put(summaryJson(src.id, true, ""))
                    return
                }
                lastStage = "content"
                lastMs = contentMs
                lastErr = chRes.exceptionOrNull()?.message
                    ?: chRes.getOrNull()?.exceptionOrNull()?.message
                    ?: "正文内容过短($textLen 字)"
            }
        }

        if (tocSucceededOnce) {
            events.put(eventJson(src.id, "toc", true, bestTocMs, 200, "", ""))
        }
        val failType = SourceHealthReporter.classifyFailType(false, 0, lastErr)
        events.put(eventJson(src.id, lastStage, false, lastMs, 0, failType, lastErr))
        benchmarks.put(benchJson(src.id, workTitle, workCategory, false, lastStage, lastMs, failType, lastErr))
        val stageLabel = if (lastStage == "toc") "目录" else "正文"
        summaries.put(summaryJson(src.id, false, "${stageLabel}失败($failType): $lastErr"))
    }

    private fun probeComicSource(
        sourceId: String,
        sourceName: String,
        events: JSONArray,
        benchmarks: JSONArray,
        summaries: JSONArray,
    ) {
        val (workTitle, workCategory) = when (sourceId) {
            "baozimh" -> "斗罗大陆" to "国漫"
            "jm" -> "原神" to "同人"
            else -> "海贼王" to "日漫"
        }
        val csrc = ComicRepo.source(sourceId)

        val tSearch = System.currentTimeMillis()
        val searchRes = runCatching { csrc.search(workTitle) }
        val searchMs = System.currentTimeMillis() - tSearch
        val list = searchRes.getOrNull().orEmpty()

        if (searchRes.isFailure || list.isEmpty()) {
            val err = searchRes.exceptionOrNull()?.message ?: "漫画搜索无结果($sourceName)"
            val failType = SourceHealthReporter.classifyFailType(false, 0, err)
            events.put(eventJson(sourceId, "search", false, searchMs, 0, failType, err))
            benchmarks.put(benchJson(sourceId, workTitle, workCategory, false, "search", searchMs, failType, err))
            summaries.put(summaryJson(sourceId, false, "漫画搜索失败($failType): $err"))
            return
        }

        events.put(eventJson(sourceId, "search", true, searchMs, 200, "", ""))

        val candidates = list.take(5)
        var lastStage = "toc"
        var lastMs = 0L
        var lastErr = "漫画目录为空"
        var tocSucceededOnce = false
        var bestTocMs = 0L

        for (comic in candidates) {
            val tToc = System.currentTimeMillis()
            val tocRes = runCatching { csrc.chapters(comic) }
            val tocMs = System.currentTimeMillis() - tToc
            val chapters = tocRes.getOrNull().orEmpty()

            if (tocRes.isFailure || chapters.isEmpty()) {
                lastStage = "toc"
                lastMs = tocMs
                lastErr = tocRes.exceptionOrNull()?.message ?: "漫画目录为空"
                continue
            }

            if (!tocSucceededOnce) {
                tocSucceededOnce = true
                bestTocMs = tocMs
            }

            val sampleChapters = listOfNotNull(
                chapters.firstOrNull(),
                chapters.getOrNull(chapters.size / 2),
            ).distinctBy { it.url }

            for (ch in sampleChapters) {
                val tPages = System.currentTimeMillis()
                val pagesRes = runCatching { csrc.pages(comic, ch) }
                val pagesObj = pagesRes.getOrNull()
                val imgs = pagesObj?.images.orEmpty()
                if (pagesRes.isSuccess && imgs.isNotEmpty()) {
                    val imgCheck = verifyComicImageReachable(
                        url = imgs.first(),
                        headers = csrc.headers(),
                        referer = pagesObj?.referer.orEmpty(),
                    )
                    val pagesMs = System.currentTimeMillis() - tPages
                    if (imgCheck.first) {
                        events.put(eventJson(sourceId, "toc", true, tocMs, 200, "", ""))
                        events.put(eventJson(sourceId, "content", true, pagesMs, imgCheck.second, "", ""))
                        benchmarks.put(
                            benchJson(
                                sourceId,
                                workTitle,
                                workCategory,
                                true,
                                "content",
                                searchMs + tocMs + pagesMs,
                                "",
                                "目录 ${chapters.size} 话 / 图源 ${imgs.size} 张 (CDN HTTP ${imgCheck.second})",
                            )
                        )
                        summaries.put(summaryJson(sourceId, true, ""))
                        return
                    }
                    lastStage = "content"
                    lastMs = pagesMs
                    lastErr = "图片 CDN 不可达: ${imgCheck.third}"
                    continue
                }
                val pagesMs = System.currentTimeMillis() - tPages
                lastStage = "content"
                lastMs = pagesMs
                lastErr = pagesRes.exceptionOrNull()?.message ?: "漫画图源解析为空"
            }
        }

        if (tocSucceededOnce) {
            events.put(eventJson(sourceId, "toc", true, bestTocMs, 200, "", ""))
        }
        val failType = SourceHealthReporter.classifyFailType(false, 0, lastErr)
        events.put(eventJson(sourceId, lastStage, false, lastMs, 0, failType, lastErr))
        benchmarks.put(benchJson(sourceId, workTitle, workCategory, false, lastStage, lastMs, failType, lastErr))
        val stageLabel = if (lastStage == "toc") "漫画目录" else "漫画图源"
        summaries.put(summaryJson(sourceId, false, "${stageLabel}失败($failType): $lastErr"))
    }

    private val imageProbeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun verifyComicImageReachable(
        url: String,
        headers: Map<String, String>,
        referer: String,
    ): Triple<Boolean, Int, String> {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Triple(false, 0, "无效图片链接: $url")
        }
        return runCatching {
            val rb = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-1023")
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) rb.header(k, v)
            }
            if (referer.isNotBlank()) {
                rb.header("Referer", referer)
            }
            imageProbeClient.newCall(rb.build()).execute().use { resp ->
                val code = resp.code
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (code !in 200..299) {
                    Triple(false, code, "HTTP $code")
                } else if (ct.contains("text/html")) {
                    Triple(false, code, "返回了 HTML 而非图片")
                } else {
                    Triple(true, code, "")
                }
            }
        }.getOrElse { e ->
            Triple(false, 0, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun eventJson(
        sourceId: String,
        stage: String,
        ok: Boolean,
        latencyMs: Long,
        httpCode: Int,
        failType: String,
        errorMsg: String,
    ) = JSONObject().apply {
        put("sourceId", sourceId)
        put("stage", stage)
        put("ok", ok)
        put("latencyMs", latencyMs)
        put("httpCode", httpCode)
        put("failType", failType)
        if (!ok && errorMsg.isNotBlank()) put("errorMsg", errorMsg.take(180))
    }

    private fun benchJson(
        sourceId: String,
        workTitle: String,
        workCategory: String,
        ok: Boolean,
        stage: String,
        latencyMs: Long,
        failType: String,
        detail: String,
    ) = JSONObject().apply {
        put("sourceId", sourceId)
        put("workTitle", workTitle)
        put("workCategory", workCategory)
        put("ok", ok)
        put("stage", stage)
        put("latencyMs", latencyMs)
        put("failType", failType)
        put("detail", detail.take(180))
    }

    private fun summaryJson(sourceId: String, ok: Boolean, failSummary: String) = JSONObject().apply {
        put("sourceId", sourceId)
        put("ok", ok)
        put("failSummary", failSummary.take(180))
    }
}
