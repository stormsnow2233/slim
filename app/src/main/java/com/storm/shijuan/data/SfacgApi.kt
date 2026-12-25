package com.storm.shijuan.data

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * SF 轻小说（菠萝包轻小说）官方匿名 API 客户端：
 *  - 搜索 / 书籍详情 / 目录走 https://api.sfacg.com（带 sfsecurity 签名与 417 自动换 nonce 重试）
 *  - 章节正文走 https://m.sfacg.com/c/<chapId>/ 移动网页（规避 API 782 客户端版本校验）
 */
internal object SfacgApi {
    const val ID = "sfacg"

    private const val API_BASE = "https://api.sfacg.com"
    private const val MOBILE_BASE = "https://m.sfacg.com"
    private const val SALT = "FN_Q29XHVmfV3mYX"
    private const val AUTH_HEADER = "Basic YW5kcm9pZHVzZXI6MWEjJDUxLXl0Njk7KkFjdkBxeHE="
    private const val API_ACCEPT = "application/vnd.sfacg.api+json;version=1"
    private const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"

    private val deviceToken: String by lazy {
        UUID.randomUUID().toString().uppercase(Locale.US)
    }

    private val NOVEL_ID_REGEX = Regex("""/(?:b|Novel|novels)/(\d+)""", RegexOption.IGNORE_CASE)
    private val CHAPTER_ID_REGEX = Regex("""(?:/c/|/Novel/\d+/\d+/)(\d+)""", RegexOption.IGNORE_CASE)
    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

    class VipChapterRequired(
        message: String = "该章节为 SF VIP 付费章节，需登录购买或换源阅读",
    ) : Exception(message)

    /**
     * 计算 sfsecurity 请求头中的 sign 字段（32 位大写十六进制 MD5）。
     */
    internal fun computeSign(nonce: String, timestamp: String, deviceToken: String): String {
        val longNonce = (nonce + nonce + nonce + nonce).toByteArray(Charsets.UTF_8)
        val lengths = intArrayOf(13, 16, 36, 36)
        val nonceReorder = ByteArray(101)
        var pos = 0
        for (k in 0 until 4) {
            val b = if (k < longNonce.size) longNonce[k].toInt() and 0xFF else 0
            val off = b - (b / 36) * 36
            val len = lengths[k]
            for (j in 0 until len) {
                val srcIdx = off + j
                nonceReorder[pos++] = if (srcIdx < longNonce.size) longNonce[srcIdx] else 0
            }
        }

        val authBytes = (timestamp + SALT + deviceToken + nonce).toByteArray(Charsets.UTF_8)
        val result = ByteArray(101)
        for (i in 0 until 101) {
            val aByte = if (i < authBytes.size) authBytes[i].toInt() and 0xFF else 0
            val nByte = nonceReorder[i].toInt() and 0xFF
            result[i] = (((aByte + nByte) and 0xFF) ushr 1).toByte()
        }

        // a(0..12, len 13), b(13..28, len 16), c(29..64, len 36), d(65..100, len 36) -> d + a + c + b
        val reordered = ByteArray(101)
        System.arraycopy(result, 65, reordered, 0, 36)
        System.arraycopy(result, 0, reordered, 36, 13)
        System.arraycopy(result, 29, reordered, 49, 36)
        System.arraycopy(result, 13, reordered, 85, 16)

        val mapped = ByteArray(101)
        for (i in 0 until 101) {
            val ch = reordered[i].toInt() and 0xFF
            val out = when {
                ch < 0x30 -> {
                    val m = ch + 19
                    if (m in 0x3A..0x40) 0x39 else m
                }
                ch in 0x3A..0x40 -> ch + 19
                ch in 0x5B..0x60 -> ch + 19
                else -> ch
            }
            mapped[i] = out.toByte()
        }

        val digest = MessageDigest.getInstance("MD5").digest(mapped)
        val hex = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = HEX_CHARS[v ushr 4]
            hex[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(hex)
    }

    internal fun extractNovelId(url: String): String? =
        NOVEL_ID_REGEX.find(url)?.groupValues?.getOrNull(1)

    internal fun extractChapterId(url: String): String? =
        CHAPTER_ID_REGEX.find(url)?.groupValues?.getOrNull(1)

    private fun buildApiHeaders(cookie: String = ""): Map<String, String> {
        val nonce = UUID.randomUUID().toString().uppercase(Locale.US)
        val timestamp = System.currentTimeMillis().toString()
        val sign = computeSign(nonce, timestamp, deviceToken)
        return buildMap {
            put("Authorization", AUTH_HEADER)
            put("Accept", API_ACCEPT)
            put("Accept-Charset", "UTF-8")
            put("Content-Type", "application/json; charset=UTF-8")
            put("User-Agent", "boluobao/5.2.96(android;35)/H5/${deviceToken.lowercase(Locale.US)}/H5")
            put("sfsecurity", "nonce=$nonce&timestamp=$timestamp&devicetoken=$deviceToken&sign=$sign")
            if (cookie.isNotBlank()) put("Cookie", cookie)
        }
    }

    private data class ApiOutcome(
        val ok: Boolean,
        val httpCode: Int,
        val json: JSONObject? = null,
        val error: String = "",
    )

    private fun apiGet(
        path: String,
        useCache: Boolean = false,
        tag: Any? = null,
        timeoutMs: Long = 0L,
        cookie: String = "",
    ): ApiOutcome {
        val url = "$API_BASE$path"
        var lastCode = 0
        var lastErr = "SF API 请求失败"
        for (attempt in 0..2) {
            if (Thread.currentThread().isInterrupted) {
                return ApiOutcome(false, -1, null, "请求已取消")
            }
            val resp = Net.get(
                url = url,
                charset = "utf-8",
                headers = buildApiHeaders(cookie),
                useCache = useCache && attempt == 0,
                forceRefresh = attempt > 0,
                tag = tag,
                timeoutMs = timeoutMs,
            )
            lastCode = resp.code
            val parsed = runCatching {
                val trimmed = resp.body.trimStart('\uFEFF').trim()
                if (trimmed.startsWith("{")) JSONObject(trimmed) else null
            }.getOrNull()
            val statusObj = parsed?.optJSONObject("status")
            val apiHttpCode = statusObj?.optInt("httpCode", resp.code) ?: resp.code

            if (resp.code == 417 || apiHttpCode == 417) {
                lastCode = 417
                lastErr = statusObj?.optString("msg").orEmpty().ifBlank { "SF 签名校验限流 (417)" }
                if (attempt < 2) {
                    runCatching { Thread.sleep(400L) }
                    continue
                }
                return ApiOutcome(false, 417, parsed, lastErr)
            }

            if (!resp.ok) {
                lastErr = statusObj?.optString("msg").orEmpty()
                    .ifBlank { resp.error.ifBlank { "HTTP ${resp.code}" } }
                return ApiOutcome(false, resp.code, parsed, lastErr)
            }

            if (parsed == null) {
                return ApiOutcome(false, resp.code, null, "SF API 返回格式异常")
            }

            if (apiHttpCode != 200) {
                val msg = statusObj?.optString("msg").orEmpty().ifBlank { "SF API 错误 ($apiHttpCode)" }
                return ApiOutcome(false, apiHttpCode, parsed, msg)
            }

            return ApiOutcome(true, 200, parsed, "")
        }
        return ApiOutcome(false, lastCode, null, lastErr)
    }

    private fun normalizeCover(raw: String): String {
        val p = raw.trim()
        return when {
            p.isEmpty() || p.equals("null", ignoreCase = true) -> ""
            p.startsWith("https://", ignoreCase = true) -> p
            p.startsWith("http://", ignoreCase = true) -> "https://" + p.substring(7)
            p.startsWith("//") -> "https:$p"
            else -> "https://rs.sfacg.com/web/novel/images/NovelCover/Big/$p"
        }
    }

    private fun formatWordCount(charCount: Long): String = when {
        charCount >= 10_000L -> String.format(Locale.US, "%.1f万字", charCount / 10_000.0)
        charCount > 0L -> "${charCount}字"
        else -> ""
    }

    private fun parseBookItem(o: JSONObject, srcId: String, srcName: String): Book? {
        val novelId = o.optLong("novelId", 0L).takeIf { it > 0L }?.toString()
            ?: o.optString("novelId").trim().ifBlank { return null }
        val name = o.optString("novelName").trim()
        if (name.isEmpty()) return null
        val expand = o.optJSONObject("expand")
        val intro = o.optString("intro").takeIf { it.isNotBlank() && it != "null" }
            ?: expand?.optString("intro").orEmpty().takeIf { it.isNotBlank() && it != "null" }
            ?: ""
        val charCount = o.optLong("charCount", 0L)
        val isFinish = o.optBoolean("isFinish", false)
        return Book(
            name = name,
            author = o.optString("authorName").trim(),
            cover = normalizeCover(o.optString("novelCover")),
            intro = intro.trim(),
            latest = o.optString("lastUpdateTime").trim(),
            url = "$MOBILE_BASE/b/$novelId/",
            sourceId = srcId,
            sourceName = srcName,
            kind = if (isFinish) "已完结" else "连载中",
            wordCount = formatWordCount(charCount),
        )
    }

    fun search(
        src: Source,
        key: String,
        deadlineMs: Long = 0L,
        tag: Any? = null,
    ): SourceResult {
        val t0 = System.currentTimeMillis()
        val budgetMs = 20_000L
        val effectiveDeadline = if (deadlineMs > 0L) deadlineMs else (t0 + budgetMs)
        val remaining = (effectiveDeadline - System.currentTimeMillis()).coerceAtLeast(1_500L)
        val encoded = URLEncoder.encode(key.trim(), "UTF-8").replace("+", "%20")

        // 优先走真实关键词搜索端点 /search/novels/result，不可用时回退 /novels?q=...
        var outcome = apiGet(
            path = "/search/novels/result?q=$encoded&page=0&size=20&expand=intro,typeName",
            tag = tag,
            timeoutMs = remaining,
        )
        if (!outcome.ok && outcome.httpCode in setOf(404, 405, 500, 502, 503)) {
            val rem2 = (effectiveDeadline - System.currentTimeMillis()).coerceAtLeast(1_500L)
            outcome = apiGet(
                path = "/novels?q=$encoded&page=1&size=20&expand=intro,typeName",
                tag = tag,
                timeoutMs = rem2,
            )
        }

        val elapsed = System.currentTimeMillis() - t0
        if (!outcome.ok || outcome.json == null) {
            val status = when (outcome.httpCode) {
                401 -> SourceStatus.NEEDS_LOGIN
                403, 417, 429 -> SourceStatus.ACCESS_RESTRICTED
                else -> SourceStatus.SITE_ERROR
            }
            return SourceResult(src.id, src.name, false, emptyList(), outcome.error, elapsed, status, outcome.httpCode)
        }

        val novelsArr: JSONArray? = outcome.json.optJSONArray("data")
            ?: outcome.json.optJSONObject("data")?.optJSONArray("novels")
        val books = if (novelsArr != null) {
            (0 until novelsArr.length()).mapNotNull { i ->
                novelsArr.optJSONObject(i)?.let { parseBookItem(it, src.id, src.name) }
            }
        } else {
            emptyList()
        }

        return if (books.isNotEmpty()) {
            SourceResult(src.id, src.name, true, books, "", elapsed, SourceStatus.NORMAL, 200)
        } else {
            SourceResult(src.id, src.name, false, emptyList(), "没搜到这本书", elapsed, SourceStatus.NORMAL, 200)
        }
    }

    fun detail(book: Book): Book? {
        val novelId = extractNovelId(book.url) ?: return null
        val outcome = apiGet("/novels/$novelId?expand=intro,typeName", useCache = true)
        if (!outcome.ok) return null
        val data = outcome.json?.optJSONObject("data") ?: return null
        val parsed = parseBookItem(data, book.sourceId, book.sourceName) ?: return null
        return book.copy(
            name = parsed.name.ifBlank { book.name },
            author = parsed.author.ifBlank { book.author },
            cover = parsed.cover.ifBlank { book.cover },
            intro = parsed.intro.ifBlank { book.intro },
            latest = parsed.latest.ifBlank { book.latest },
            kind = parsed.kind.ifBlank { book.kind },
            wordCount = parsed.wordCount.ifBlank { book.wordCount },
        )
    }

    internal fun parseDirsJson(
        json: JSONObject,
        skipVolumeRegex: String = "",
        skipChapterRegex: String = "",
    ): List<Chapter> {
        val data = json.optJSONObject("data") ?: json
        val volumes = data.optJSONArray("volumeList") ?: return emptyList()
        val skipVol = skipVolumeRegex.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }
        val skipChap = skipChapterRegex.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }

        val chapters = ArrayList<Chapter>()
        var idx = 0
        for (v in 0 until volumes.length()) {
            val volObj = volumes.optJSONObject(v) ?: continue
            val volTitle = volObj.optString("title").trim()
            if (skipVol != null && volTitle.isNotEmpty() && skipVol.containsMatchIn(volTitle)) {
                continue
            }
            val chapList = volObj.optJSONArray("chapterList") ?: continue
            for (c in 0 until chapList.length()) {
                val chObj = chapList.optJSONObject(c) ?: continue
                val chapId = chObj.optLong("chapId", 0L).takeIf { it > 0L }?.toString()
                    ?: chObj.optString("chapId").trim().ifBlank { continue }
                val title = chObj.optString("title").trim()
                if (title.isEmpty()) continue
                if (skipChap != null && skipChap.containsMatchIn(title)) continue
                val isVip = chObj.optBoolean("isVip", false) ||
                    chObj.optInt("needFireMoney", 0) > 0 ||
                    chObj.optInt("originNeedFireMoney", 0) > 0
                chapters.add(
                    Chapter(
                        name = title,
                        url = "$MOBILE_BASE/c/$chapId/",
                        index = idx++,
                        volume = volTitle,
                        isVip = isVip,
                    ),
                )
            }
        }
        return chapters
    }

    fun toc(src: Source, book: Book): Result<Toc> = runCatching {
        val novelId = requireNotNull(extractNovelId(book.url)) { "SF 轻小说书籍链接无效" }
        val outcome = apiGet("/novels/$novelId/dirs?expand=originNeedFireMoney", useCache = true)
        check(outcome.ok && outcome.json != null) { outcome.error.ifBlank { "SF 目录请求失败" } }
        val chapters = parseDirsJson(
            json = outcome.json,
            skipVolumeRegex = src.toc?.skipVolume.orEmpty(),
            skipChapterRegex = src.toc?.skip.orEmpty(),
        )
        check(chapters.isNotEmpty()) { "SF 轻小说未返回这本书的章节目录" }
        Toc(chapters)
    }

    internal fun parseMobileChapterHtml(
        html: String,
        chapterUrl: String = "",
        fallbackTitle: String = "",
    ): Result<Content> {
        if (html.contains("VIP章节必须登录购买") || html.contains("必须登录购买后才可阅读")) {
            return Result.failure(VipChapterRequired())
        }

        val frameIdx = html.indexOf("yuedu Content_Frame")
        val regionHtml = if (frameIdx >= 0) {
            val startTagEnd = html.indexOf('>', frameIdx)
            val contentStart = if (startTagEnd >= 0) startTagEnd + 1 else frameIdx
            val menuIdx = html.indexOf("yuedu_menu", contentStart)
            val contentEnd = if (menuIdx > contentStart) {
                html.lastIndexOf('<', menuIdx).takeIf { it > contentStart } ?: menuIdx
            } else {
                html.length
            }
            html.substring(contentStart, contentEnd)
        } else {
            ""
        }

        val text = if (regionHtml.isNotBlank()) {
            val fragment = Jsoup.parseBodyFragment(regionHtml, chapterUrl)
            fragment.select("script, style, iframe, .yuedu_menu, .yuedu_nav").remove()
            Rules.htmlToParagraphs(fragment.body().html(), chapterUrl)
        } else {
            ""
        }

        if (text.isBlank()) {
            if (html.contains("点击登录")) {
                return Result.failure(VipChapterRequired())
            }
            return Result.failure(Exception("SF 轻小说未返回可读正文"))
        }

        val title = fallbackTitle.ifBlank {
            Jsoup.parse(html).selectFirst("h1, .yuedu_title, title")?.text().orEmpty().trim()
        }
        return Result.success(Content(title = title, text = text, html = regionHtml))
    }

    fun chapter(
        chapterUrl: String,
        cookie: String = "",
        chapterTitle: String = "",
        tag: Any? = null,
        timeoutMs: Long = 0L,
    ): Result<Content> {
        val chapId = extractChapterId(chapterUrl)
        val targetUrl = if (chapId != null) "$MOBILE_BASE/c/$chapId/" else chapterUrl
        val headers = buildMap {
            put("User-Agent", MOBILE_UA)
            if (cookie.isNotBlank()) put("Cookie", cookie)
        }
        var resp = Net.get(
            url = targetUrl,
            charset = "utf-8",
            referer = "$MOBILE_BASE/",
            headers = headers,
            slow = true,
            tag = tag,
            timeoutMs = timeoutMs,
        )
        if (!resp.ok) {
            runCatching { Thread.sleep(400L) }
            val retry = Net.get(
                url = targetUrl,
                charset = "utf-8",
                referer = "$MOBILE_BASE/",
                headers = headers,
                slow = true,
                tag = tag,
                timeoutMs = timeoutMs,
            )
            if (retry.ok) resp = retry
        }
        if (!resp.ok) {
            val isProbe = resp.via.contains("__readingProbe", ignoreCase = true) ||
                resp.body.contains("请启用 Cookie 后刷新页面继续阅读") ||
                (resp.code == 403 && resp.body.contains("id=\"slider\""))
            val msg = when {
                isProbe -> "SF 轻小说正文触发人机验证（需在浏览器中验证后阅读），建议换源搜同名书"
                resp.error.isNotBlank() -> resp.error
                else -> "SF 正文请求失败"
            }
            return Result.failure(Exception(msg))
        }
        return parseMobileChapterHtml(resp.body, targetUrl, chapterTitle)
    }
}
