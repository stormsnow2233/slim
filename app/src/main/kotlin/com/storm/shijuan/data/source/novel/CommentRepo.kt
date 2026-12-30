package com.storm.shijuan.data.source.novel

import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.model.CommentPage
import com.storm.shijuan.data.source.SourcePackBridge
import com.storm.shijuan.data.storage.Store
import org.jsoup.parser.Parser
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 评论加载触发 Cloudflare 等站点安全验证时抛出的异常，供 UI 引导用户通过内置 WebView 完成验证。
 */
class CommentChallengeException(
    val verifyUrl: String,
    val sourceName: String,
    message: String,
) : IllegalStateException(message)

/**
 * 评论抓取与缓存统一入口。
 * 具体站点评论适配由可选扩展源包通过 [SourcePackBridge] 提供。
 */
object CommentRepo {

    private const val CACHE_TTL_MS = 10L * 60L * 1000L
    private const val CACHE_MAX_ENTRIES = 80

    private val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_BREAK_REGEX = Regex("""</p>\s*<p[^>]*>""", RegexOption.IGNORE_CASE)
    private val HR_TAG_REGEX = Regex("""<hr\s*/?>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")

    private val SHANGHAI_TZ: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")
    private val DATE_PATTERNS = listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm",
        "yyyy年MM月dd日",
        "yyyy-MM-dd",
    )

    private data class CacheKey(
        val kind: String,
        val sourceId: String,
        val targetUrl: String,
        val cursor: String,
    )

    private data class CacheEntry(
        val page: CommentPage,
        val cachedAtMs: Long,
    )

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<CacheKey, CacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CacheEntry>?): Boolean {
            return size > CACHE_MAX_ENTRIES
        }
    }

    fun supportsBookComments(sourceId: String): Boolean =
        SourcePackBridge.supportsBookComments(sourceId)

    fun supportsChapterComments(sourceId: String): Boolean =
        SourcePackBridge.supportsChapterComments(sourceId)

    fun supportsReplies(sourceId: String): Boolean =
        SourcePackBridge.supportsReplies(sourceId)

    fun clearCache() {
        synchronized(cacheLock) { cache.clear() }
    }

    private fun readCache(key: CacheKey, forceRefresh: Boolean): CommentPage? {
        if (forceRefresh) return null
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val entry = cache[key] ?: return null
            if (now - entry.cachedAtMs > CACHE_TTL_MS) {
                cache.remove(key)
                return null
            }
            return entry.page
        }
    }

    private fun writeCache(key: CacheKey, page: CommentPage) {
        synchronized(cacheLock) {
            cache[key] = CacheEntry(page, System.currentTimeMillis())
        }
    }

    /** 拉取书籍评论列表 */
    fun getBookComments(
        book: Book,
        cursor: String = "",
        count: Int = 20,
        forceRefresh: Boolean = false,
        store: Store? = null,
        tag: Any? = null,
    ): Result<CommentPage> {
        val sourceId = book.sourceId
        if (!supportsBookComments(sourceId)) {
            return Result.failure(IllegalArgumentException("该书源暂不支持书评：$sourceId"))
        }
        val key = CacheKey("book", sourceId, book.url, cursor)
        readCache(key, forceRefresh)?.let { return Result.success(it) }

        return runCatching {
            SourcePackBridge.fetchBookComments(book, cursor, count, forceRefresh, store, tag)
        }.onSuccess { page ->
            writeCache(key, page)
        }
    }

    /** 拉取章节评论列表 */
    fun getChapterComments(
        book: Book,
        chapter: Chapter,
        cursor: String = "",
        count: Int = 20,
        forceRefresh: Boolean = false,
        store: Store? = null,
        tag: Any? = null,
    ): Result<CommentPage> {
        val sourceId = book.sourceId
        if (!supportsChapterComments(sourceId)) {
            return Result.failure(IllegalArgumentException("该书源暂不支持章节评论：$sourceId"))
        }
        val key = CacheKey("chapter", sourceId, chapter.url, cursor)
        readCache(key, forceRefresh)?.let { return Result.success(it) }

        return runCatching {
            SourcePackBridge.fetchChapterComments(book, chapter, cursor, count, forceRefresh, store, tag)
        }.onSuccess { page ->
            writeCache(key, page)
        }
    }

    /** 拉取单条评论的楼中楼回复列表 */
    fun getReplies(
        book: Book,
        commentId: String,
        cursor: String = "",
        count: Int = 20,
        forceRefresh: Boolean = false,
        tag: Any? = null,
    ): Result<CommentPage> {
        val sourceId = book.sourceId
        if (!supportsReplies(sourceId)) {
            return Result.failure(IllegalArgumentException("该书源暂不支持楼中楼回复：$sourceId"))
        }
        val targetKey = "${book.url}#$commentId"
        val key = CacheKey("reply", sourceId, targetKey, cursor)
        readCache(key, forceRefresh)?.let { return Result.success(it) }

        return runCatching {
            SourcePackBridge.fetchReplies(book, commentId, cursor, count, forceRefresh, tag)
        }.onSuccess { page ->
            writeCache(key, page)
        }
    }

    /** 清理评论里的 HTML 标签（保留 <br/> 换行并反转义实体）。 */
    internal fun cleanCommentHtml(raw: String): String {
        if (raw.isBlank()) return ""
        val withBreaks = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(BR_TAG_REGEX, "\n")
            .replace(PARAGRAPH_BREAK_REGEX, "\n")
            .replace(HR_TAG_REGEX, "\n")
        val stripped = withBreaks.replace(HTML_TAG_REGEX, "")
        val unescaped = Parser.unescapeEntities(stripped, false)
            .replace('\u00A0', ' ')
        return unescaped
            .lineSequence()
            .map { it.trimEnd() }
            .joinToString("\n")
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }

    /** 将各书源日期字符串统一解析为毫秒时间戳（按北京时间 Asia/Shanghai）。 */
    internal fun parseCommentTimeMs(raw: String): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0L
        for (pattern in DATE_PATTERNS) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = SHANGHAI_TZ
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return 0L
    }

    internal fun resolveUrl(baseUrl: String, relative: String): String {
        val rel = relative.trim()
        if (rel.isEmpty()) return ""
        if (rel.startsWith("http://", ignoreCase = true) || rel.startsWith("https://", ignoreCase = true)) {
            return rel
        }
        if (rel.startsWith("//")) return "https:$rel"
        return runCatching { URI(baseUrl).resolve(rel).toString() }.getOrDefault(rel)
    }
}
