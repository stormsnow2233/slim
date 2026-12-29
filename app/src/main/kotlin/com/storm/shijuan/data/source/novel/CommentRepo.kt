package com.storm.shijuan.data.source.novel

import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.BookComment
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.model.CommentPage
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.storage.Store
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLEncoder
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
 * 多书源只读评论抓取与解析仓库。
 *
 * 支持书源：
 * - `fanqie`：书评、章节评论、楼中楼回复（App 网关 JSON）
 * - `qqreading`：书评、回复（book.qq.com JSON API）
 * - `esjzone`：书评、章节评论（HTML 解析）
 * - `lnovel`：书评及内嵌回复（HTML 解析）
 * - `sfacg`：简评、回复（book.sfacg.com ashx AJAX JSON）
 * - `wenku8`：书评列表与帖子楼层回复（GBK 论坛 HTML 解析）
 */
object CommentRepo {

    private val BOOK_COMMENT_SOURCES = setOf("fanqie", "qqreading", "esjzone", "lnovel", "sfacg", "wenku8")
    private val CHAPTER_COMMENT_SOURCES = setOf("fanqie", "esjzone")
    private val REPLY_COMMENT_SOURCES = setOf("fanqie", "qqreading", "sfacg", "wenku8")

    private const val CACHE_TTL_MS = 10L * 60L * 1000L
    private const val CACHE_MAX_ENTRIES = 80
    internal const val SFACG_MAINTENANCE_NOTICE = "SF 轻小说评论区当前暂未向游客开放（站方维护中）"

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val FANQIE_BOOK_ID_REGEX = Regex("""/page/(\d+)""")
    private val FANQIE_ITEM_ID_REGEX = Regex("""/reader/(\d+)""")
    private val QQ_BOOK_ID_REGEX = Regex("""book-detail/(\d+)""")
    private val ESJ_BARE_DOMAIN_REGEX = Regex("""^https?://esjzone\.cc(/|$)""", RegexOption.IGNORE_CASE)
    private val WENKU8_RID_REGEX = Regex("""rid=(\d+)""")
    private val WENKU8_UID_REGEX = Regex("""uid=(\d+)""")
    private val WENKU8_PAGE_STATS_REGEX = Regex("""(\d+)\s*/\s*(\d+)""")
    private val WENKU8_FLOOR_REGEX = Regex("""(\d+#)""")
    private val DIGITS_REGEX = Regex("""(\d+)""")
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

    fun supportsBookComments(sourceId: String): Boolean = sourceId in BOOK_COMMENT_SOURCES

    fun supportsChapterComments(sourceId: String): Boolean = sourceId in CHAPTER_COMMENT_SOURCES

    fun supportsReplies(sourceId: String): Boolean = sourceId in REPLY_COMMENT_SOURCES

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
            when (sourceId) {
                "fanqie" -> fetchFanqieBookComments(book, cursor, count, tag)
                "qqreading" -> fetchQqBookComments(book, cursor, forceRefresh, tag)
                "esjzone" -> fetchEsjComments(book.url, forceRefresh, store, tag)
                "lnovel" -> fetchLnovelComments(book.url, forceRefresh, tag)
                "sfacg" -> fetchSfacgBookComments(book, cursor, count, forceRefresh, tag)
                "wenku8" -> fetchWenku8BookComments(book, cursor, forceRefresh, tag)
                else -> error("不支持的书源：$sourceId")
            }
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
            when (sourceId) {
                "fanqie" -> fetchFanqieChapterComments(book, chapter, cursor, count, tag)
                "esjzone" -> fetchEsjComments(chapter.url, forceRefresh, store, tag)
                else -> error("不支持的书源：$sourceId")
            }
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
            when (sourceId) {
                "fanqie" -> fetchFanqieReplies(book, commentId, cursor, count, tag)
                "qqreading" -> fetchQqReplies(book, commentId, cursor, forceRefresh, tag)
                "sfacg" -> fetchSfacgReplies(book, commentId, cursor, count, forceRefresh, tag)
                "wenku8" -> fetchWenku8Replies(book, commentId, cursor, forceRefresh, tag)
                else -> error("不支持的书源：$sourceId")
            }
        }.onSuccess { page ->
            writeCache(key, page)
        }
    }

    // ------------------------------------------------------------------
    //  番茄小说
    // ------------------------------------------------------------------

    private fun extractFanqieBookId(url: String): String =
        FANQIE_BOOK_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: Fanqie.bookIdFromUrl(url)
            ?: error("无法从番茄链接提取书号：$url")

    private fun extractFanqieItemId(url: String): String =
        FANQIE_ITEM_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: error("无法从番茄章节链接提取章节号：$url")

    private fun fetchFanqieBookComments(
        book: Book,
        cursor: String,
        count: Int,
        tag: Any?,
    ): CommentPage {
        val bookId = extractFanqieBookId(book.url)
        val offset = cursor.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val data = FanqieMobile.fetchBookComments(bookId, offset = offset, count = count, tag = tag)
        return parseFanqieCommentPage(data)
    }

    private fun fetchFanqieChapterComments(
        book: Book,
        chapter: Chapter,
        cursor: String,
        count: Int,
        tag: Any?,
    ): CommentPage {
        val bookId = extractFanqieBookId(book.url)
        val itemId = extractFanqieItemId(chapter.url)
        val offset = cursor.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val data = FanqieMobile.fetchItemComments(bookId, itemId, offset = offset, count = count, tag = tag)
        return parseFanqieCommentPage(data)
    }

    private fun fetchFanqieReplies(
        book: Book,
        commentId: String,
        cursor: String,
        count: Int,
        tag: Any?,
    ): CommentPage {
        val bookId = extractFanqieBookId(book.url)
        val data = FanqieMobile.fetchCommentReplies(commentId, bookId, cursor = cursor, count = count, tag = tag)
        return parseFanqieReplyPage(data)
    }

    internal fun parseFanqieCommentPage(data: JSONObject): CommentPage {
        val arr = data.optJSONArray("comment")
        val comments = ArrayList<BookComment>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val content = o.str("text").trim()
                val images = parseFanqieImages(o)
                if (content.isBlank() && images.isEmpty()) continue
                val userInfo = o.optJSONObject("user_info")
                val replies = parseFanqiePreviewReplies(o.optJSONArray("detail_reply_list"))
                comments.add(
                    BookComment(
                        id = o.str("comment_id"),
                        user = userInfo?.str("user_name")?.trim().orEmpty().ifBlank { "匿名书友" },
                        avatar = userInfo?.str("user_avatar")?.trim().orEmpty(),
                        content = content,
                        timeMs = secToMs(o.optLong("create_timestamp", 0L)),
                        likes = o.optInt("digg_count", 0),
                        replyCount = o.optInt("reply_count", 0),
                        isAuthor = userInfo?.optBoolean("is_author", false) ?: false,
                        images = images,
                        replies = replies,
                    ),
                )
            }
        }
        val hasMore = data.optBoolean("has_more", false)
        val nextOffset = data.optInt("next_offset", -1)
        val nextCursor = if (hasMore && nextOffset >= 0) nextOffset.toString() else ""
        val totalCount = data.optInt("comment_cnt", comments.size)
        return CommentPage(
            comments = comments,
            totalCount = totalCount,
            nextCursor = nextCursor,
            hasMore = hasMore && nextCursor.isNotEmpty(),
        )
    }

    private fun parseFanqiePreviewReplies(arr: JSONArray?): List<BookComment> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<BookComment>(arr.length())
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val content = r.str("text").trim()
            val images = parseFanqieImages(r)
            if (content.isBlank() && images.isEmpty()) continue
            val userInfo = r.optJSONObject("user_info")
            out.add(
                BookComment(
                    id = r.str("reply_id").ifBlank { r.str("comment_id") },
                    user = userInfo?.str("user_name")?.trim().orEmpty().ifBlank { "匿名书友" },
                    avatar = userInfo?.str("user_avatar")?.trim().orEmpty(),
                    content = content,
                    timeMs = secToMs(r.optLong("create_timestamp", 0L)),
                    likes = r.optInt("digg_count", 0),
                    replyCount = r.optInt("reply_cnt", r.optInt("reply_count", 0)),
                    isAuthor = userInfo?.optBoolean("is_author", false) ?: false,
                    images = images,
                ),
            )
        }
        return out
    }

    internal fun parseFanqieReplyPage(data: JSONObject): CommentPage {
        val arr = data.optJSONArray("reply_list")
        val replies = ArrayList<BookComment>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                // 注意：楼中楼返回里字段名为首字母大写的 Common
                val common = o.optJSONObject("Common") ?: o.optJSONObject("common")
                val contentObj = common?.optJSONObject("content")
                val content = contentObj?.str("text")?.trim().orEmpty()
                val images = parseFanqieReplyImages(contentObj)
                if (content.isBlank() && images.isEmpty()) continue
                val baseInfo = common?.optJSONObject("user_info")?.optJSONObject("base_info")
                val stat = o.optJSONObject("stat")
                replies.add(
                    BookComment(
                        id = o.str("reply_id"),
                        user = baseInfo?.str("user_name")?.trim().orEmpty().ifBlank { "匿名书友" },
                        avatar = baseInfo?.str("user_avatar")?.trim().orEmpty(),
                        content = content,
                        timeMs = secToMs(common?.optLong("create_timestamp", 0L) ?: 0L),
                        likes = stat?.optInt("digg_count", 0) ?: 0,
                        replyCount = stat?.optInt("reply_count", 0) ?: 0,
                        isAuthor = baseInfo?.optBoolean("is_author", false) ?: false,
                        images = images,
                    ),
                )
            }
        }
        val listInfo = data.optJSONObject("comment_list_info")
        val nextCursor = listInfo?.str("cursor")?.trim().orEmpty()
        val hasMore = (listInfo?.optBoolean("has_more", false) ?: false) && nextCursor.isNotBlank()
        val totalCount = listInfo?.optInt("total", replies.size) ?: replies.size
        return CommentPage(
            comments = replies,
            totalCount = totalCount,
            nextCursor = if (hasMore) nextCursor else "",
            hasMore = hasMore,
        )
    }

    private fun extractFanqieImageItemUrl(item: JSONObject): String {
        val direct = item.str("expand_web_url").trim()
            .ifEmpty { item.str("dynamic_url").trim() }
            .ifEmpty { item.str("web_url").trim() }
        if (direct.startsWith("http://", ignoreCase = true) || direct.startsWith("https://", ignoreCase = true)) {
            return direct
        }
        val thumbs = item.optJSONArray("thumb_nails")
        if (thumbs != null) {
            for (i in 0 until thumbs.length()) {
                val t = thumbs.optJSONObject(i) ?: continue
                val u = t.str("dynamic_url").trim().ifEmpty { t.str("web_url").trim() }
                if (u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)) {
                    return u
                }
            }
        }
        return ""
    }

    /** 解析番茄章节评论与书评预览 detail_reply_list 中的图片 URL（保持签名原样，不修改参数） */
    internal fun parseFanqieImages(obj: JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        val dataArr = obj.optJSONArray("image_data")
        if (dataArr != null) {
            for (i in 0 until dataArr.length()) {
                val item = dataArr.optJSONObject(i) ?: continue
                val u = extractFanqieImageItemUrl(item)
                if (u.isNotEmpty()) out.add(u)
            }
        }
        if (out.isEmpty()) {
            val urlArr = obj.optJSONArray("expand_image_url") ?: obj.optJSONArray("image_url")
            if (urlArr != null) {
                for (i in 0 until urlArr.length()) {
                    val u = urlArr.optString(i, "").trim()
                    if (u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)) {
                        out.add(u)
                    }
                }
            }
        }
        return out.toList()
    }

    /** 解析番茄楼中楼 Common.content.image_data_list.image_data 中的图片 URL */
    internal fun parseFanqieReplyImages(commonContent: JSONObject?): List<String> {
        val list = commonContent?.optJSONObject("image_data_list")?.optJSONArray("image_data")
            ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val u = extractFanqieImageItemUrl(item)
            if (u.isNotEmpty()) out.add(u)
        }
        return out.toList()
    }

    // ------------------------------------------------------------------
    //  QQ 阅读
    // ------------------------------------------------------------------

    private fun extractQqBookId(url: String): String =
        QQ_BOOK_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: error("无法从 QQ 阅读链接提取书号：$url")

    private fun fetchQqBookComments(
        book: Book,
        cursor: String,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        val bid = extractQqBookId(book.url)
        val url = buildString {
            append("https://book.qq.com/api/bookcomment/list?bid=").append(bid)
            if (cursor.isNotBlank()) append("&cursor=").append(urlEncode(cursor))
        }
        val resp = Net.get(
            url = url,
            charset = "utf-8",
            referer = book.url,
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            tag = tag,
        )
        if (!resp.ok) error("QQ 阅读评论加载失败（HTTP ${resp.code}）")
        return parseQqCommentPage(resp.body)
    }

    private fun fetchQqReplies(
        book: Book,
        commentId: String,
        cursor: String,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        val bid = extractQqBookId(book.url)
        val url = buildString {
            append("https://book.qq.com/api/bookcomment/detail?commentId=")
                .append(urlEncode(commentId))
                .append("&bid=")
                .append(bid)
            if (cursor.isNotBlank()) append("&cursor=").append(urlEncode(cursor))
        }
        val resp = Net.get(
            url = url,
            charset = "utf-8",
            referer = book.url,
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            tag = tag,
        )
        if (!resp.ok) error("QQ 阅读回复加载失败（HTTP ${resp.code}）")
        return parseQqReplyPage(resp.body)
    }

    internal fun parseQqCommentPage(raw: String): CommentPage {
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0) error("QQ 阅读评论接口异常（code=$code）")
        val data = root.optJSONObject("data") ?: return CommentPage(emptyList())
        val arr = data.optJSONArray("comments")
        val comments = ArrayList<BookComment>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val content = cleanCommentHtml(o.str("content"))
                val title = cleanCommentHtml(o.str("title"))
                val images = parseStringUrlArray(o.optJSONArray("images"))
                if (content.isBlank() && title.isBlank() && images.isEmpty()) continue
                val userObj = o.optJSONObject("user")
                comments.add(
                    BookComment(
                        id = o.str("commentId"),
                        user = userObj?.str("nickname")?.trim().orEmpty().ifBlank { "匿名书友" },
                        avatar = userObj?.str("icon")?.trim().orEmpty(),
                        content = content,
                        timeMs = o.optLong("createTime", 0L),
                        title = title,
                        likes = o.optInt("agreeCount", 0),
                        replyCount = o.optInt("replyCount", 0),
                        isAuthor = (userObj?.optInt("isAuthor", 0) ?: 0) != 0,
                        images = images,
                    ),
                )
            }
        }
        val nextCursor = data.str("cursor").trim()
        val hasMore = nextCursor.isNotBlank() && comments.isNotEmpty()
        val totalCount = data.optInt("commentCount", comments.size)
        return CommentPage(
            comments = comments,
            totalCount = totalCount,
            nextCursor = if (hasMore) nextCursor else "",
            hasMore = hasMore,
        )
    }

    internal fun parseQqReplyPage(raw: String): CommentPage {
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0) error("QQ 阅读回复接口异常（code=$code）")
        val data = root.optJSONObject("data") ?: return CommentPage(emptyList())
        val arr = data.optJSONArray("replies")
        val replies = ArrayList<BookComment>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val body = cleanCommentHtml(o.str("content"))
                if (body.isBlank()) continue
                val userObj = o.optJSONObject("user")
                val replyUser = o.optJSONObject("replyUser")
                val replyUid = replyUser?.optLong("uid", -1L) ?: -1L
                val replyNick = replyUser?.str("nickname")?.trim().orEmpty()
                val content = if (replyUid > 0L && replyNick.isNotBlank()) {
                    "回复 @$replyNick：$body"
                } else {
                    body
                }
                val quote = o.optJSONObject("reply")?.str("content")?.let { cleanCommentHtml(it) }.orEmpty()
                replies.add(
                    BookComment(
                        id = o.str("replyId"),
                        user = userObj?.str("nickname")?.trim().orEmpty().ifBlank { "匿名书友" },
                        avatar = userObj?.str("icon")?.trim().orEmpty(),
                        content = content,
                        timeMs = o.optLong("createTime", 0L),
                        quote = quote,
                        likes = o.optInt("agreeCount", 0),
                        replyCount = o.optInt("replyCount", 0),
                        isAuthor = (userObj?.optInt("isAuthor", 0) ?: 0) != 0,
                    ),
                )
            }
        }
        val nextCursor = data.str("cursor").trim()
        val hasMore = nextCursor.isNotBlank() && replies.isNotEmpty()
        val totalCount = data.optJSONObject("comment")?.optInt("replyCount", replies.size) ?: replies.size
        return CommentPage(
            comments = replies,
            totalCount = totalCount,
            nextCursor = if (hasMore) nextCursor else "",
            hasMore = hasMore,
        )
    }

    // ------------------------------------------------------------------
    //  ESJ Zone（书籍详情页 & 章节页通用 HTML 解析）
    // ------------------------------------------------------------------

    internal fun normalizeEsjUrl(url: String, proxyBase: String = ""): String {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return trimmed
        // 避免请求裸域 esjzone.cc（实测 301 到无路径首页）
        val wwwUrl = ESJ_BARE_DOMAIN_REGEX.replace(trimmed, "https://www.esjzone.cc$1")
        val proxy = proxyBase.trim().trimEnd('/')
        if (proxy.isNotBlank()) {
            val uri = runCatching { URI(wwwUrl) }.getOrNull() ?: return wwwUrl
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            if (host.contains("esjzone.")) {
                val pUri = runCatching { URI(proxy) }.getOrNull() ?: return wwwUrl
                return URI(pUri.scheme, pUri.authority, uri.rawPath, uri.rawQuery, uri.rawFragment).toString()
            }
        }
        return wwwUrl
    }

    private fun fetchEsjComments(
        rawUrl: String,
        forceRefresh: Boolean,
        store: Store?,
        tag: Any?,
    ): CommentPage {
        val proxyBase = store?.esjProxyUrl().orEmpty()
        val directUrl = normalizeEsjUrl(rawUrl, "")
        val requestUrl = if (proxyBase.isNotBlank()) {
            normalizeEsjUrl(rawUrl, proxyBase)
        } else {
            Sources.byId("esjzone")?.let { BookRepo.applyProxyBase(it, directUrl) } ?: directUrl
        }

        var resp = Net.get(
            url = requestUrl,
            charset = "utf-8",
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            tag = tag,
        )
        // ESJ Cloudflare 边缘偶发 522，失败重试一次
        if (!resp.ok) {
            resp = Net.get(
                url = requestUrl,
                charset = "utf-8",
                useCache = false,
                forceRefresh = true,
                tag = tag,
            )
        }
        if (!resp.ok && requestUrl != directUrl) {
            resp = Net.get(
                url = directUrl,
                charset = "utf-8",
                useCache = false,
                forceRefresh = true,
                tag = tag,
            )
        }
        if (!resp.ok) error("ESJ Zone 评论加载失败（HTTP ${resp.code}）")
        return parseEsjComments(resp.body)
    }

    internal fun parseEsjComments(html: String): CommentPage {
        val doc = Rules.parse(html).apply { outputSettings().prettyPrint(false) }
        val nodes = doc.select("section.comments-section div.comment")
        val comments = ArrayList<BookComment>(nodes.size)
        for (el in nodes) {
            val id = el.id().trim().ifBlank {
                el.selectFirst("a.reply-link")?.attr("data-comment")?.trim().orEmpty()
            }
            val user = el.selectFirst(".comment-title")?.text()?.trim().orEmpty().ifBlank { "匿名书友" }
            val avatar = el.selectFirst(".lazyload-author-ava")?.attr("data-src")?.trim().orEmpty()
                .ifBlank { el.selectFirst(".comment-author-ava img")?.attr("src")?.trim().orEmpty() }
            val floor = el.selectFirst(".comment-floor")?.text()?.trim().orEmpty()
            val timeText = el.select(".comment-meta:not(.comment-floor)").firstOrNull()?.text()?.trim().orEmpty()
            val quote = el.selectFirst("blockquote")?.let { cleanCommentHtml(it.html()) }.orEmpty()
            val content = el.selectFirst("p.comment-text")?.let { cleanCommentHtml(it.html()) }.orEmpty()
            if (content.isBlank() && quote.isBlank()) continue
            comments.add(
                BookComment(
                    id = id.ifBlank { "esj-${comments.size}" },
                    user = user,
                    avatar = avatar,
                    content = content,
                    timeMs = parseCommentTimeMs(timeText),
                    floor = floor,
                    quote = quote,
                ),
            )
        }
        return CommentPage(
            comments = comments,
            totalCount = comments.size,
            hasMore = false,
        )
    }

    // ------------------------------------------------------------------
    //  轻小说百科 lnovel.tw（备用 lnovel.org）
    // ------------------------------------------------------------------

    private fun fetchLnovelComments(
        bookUrl: String,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        var usedUrl = bookUrl
        var resp = Net.get(
            url = bookUrl,
            charset = "utf-8",
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            tag = tag,
        )
        if (!resp.ok && bookUrl.contains("lnovel.tw", ignoreCase = true)) {
            val fallbackUrl = bookUrl.replace("lnovel.tw", "lnovel.org", ignoreCase = true)
            usedUrl = fallbackUrl
            resp = Net.get(
                url = fallbackUrl,
                charset = "utf-8",
                useCache = !forceRefresh,
                forceRefresh = forceRefresh,
                tag = tag,
            )
        }
        if (!resp.ok) error("轻小说百科评论加载失败（HTTP ${resp.code}）")
        return parseLnovelComments(resp.body, baseUrl = originOf(usedUrl, "https://lnovel.tw"))
    }

    internal fun parseLnovelComments(html: String, baseUrl: String = "https://lnovel.tw"): CommentPage {
        val doc = Rules.parse(html).apply { outputSettings().prettyPrint(false) }
        val rows = doc.select("div.row.g-3.mb-2")
        val comments = ArrayList<BookComment>(rows.size)
        for ((idx, row) in rows.withIndex()) {
            val headerCols = row.select(".row.mb-1.small .col")
            val user = headerCols.firstOrNull { !it.hasClass("text-end") }?.text()?.trim().orEmpty()
            val dateText = row.selectFirst(".row.mb-1.small .col.text-end")?.text()?.trim().orEmpty()
            val content = row.selectFirst(".border-bottom p.mb-2")?.let { cleanCommentHtml(it.html()) }.orEmpty()
            if (user.isBlank() && content.isBlank()) continue
            val avatarRaw = row.selectFirst("img")?.attr("src")?.trim().orEmpty()
            val avatar = resolveUrl(baseUrl, avatarRaw)

            val replyEls = row.select("div.bg-body-tertiary.rounded-3.mb-1")
            val replies = ArrayList<BookComment>(replyEls.size)
            for ((rIdx, rEl) in replyEls.withIndex()) {
                val rUser = rEl.selectFirst(".col-auto")?.text()?.trim().orEmpty().ifBlank { "匿名书友" }
                val rContent = rEl.selectFirst("p.mb-2")?.let { cleanCommentHtml(it.html()) }.orEmpty()
                if (rContent.isBlank()) continue
                replies.add(
                    BookComment(
                        id = "lnovel-$idx-r$rIdx",
                        user = rUser,
                        content = rContent,
                    ),
                )
            }
            comments.add(
                BookComment(
                    id = "lnovel-$idx",
                    user = user.ifBlank { "匿名书友" },
                    avatar = avatar,
                    content = content,
                    timeMs = parseCommentTimeMs(dateText),
                    replyCount = replies.size,
                    replies = replies,
                ),
            )
        }
        return CommentPage(
            comments = comments,
            totalCount = comments.size,
            hasMore = false,
        )
    }

    // ------------------------------------------------------------------
    //  SF 轻小说（book.sfacg.com ashx AJAX）
    // ------------------------------------------------------------------

    private fun extractSfacgNovelId(url: String): String =
        SfacgApi.extractNovelId(url)
            ?: DIGITS_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: error("无法从 SF 轻小说链接提取书号：$url")

    private fun fetchSfacgBookComments(
        book: Book,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        val nid = extractSfacgNovelId(book.url)
        val page = cursor.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val ps = count.coerceIn(1, 50)
        val url = "https://book.sfacg.com/ajax/ashx/Common.ashx" +
            "?op=getcmtlist&nid=$nid&pi=$page&ps=$ps&ctype=short&len=200&so=usenum"
        val resp = Net.get(
            url = url,
            charset = "utf-8",
            referer = "https://book.sfacg.com/Novel/$nid/",
            headers = mapOf("User-Agent" to DESKTOP_UA),
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            slow = true,
            tag = tag,
        )
        if (!resp.ok) error("SF 轻小说评论加载失败（HTTP ${resp.code}）")
        return parseSfacgCommentPage(resp.body, page = page, pageSize = ps)
    }

    private fun fetchSfacgReplies(
        book: Book,
        commentId: String,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        val nid = extractSfacgNovelId(book.url)
        val page = cursor.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val ps = if (count <= 0 || count == 20) 10 else count.coerceIn(1, 20)
        val url = "https://book.sfacg.com/ajax/ashx/Common.ashx" +
            "?op=getCmtReply&cid=${urlEncode(commentId)}&pi=$page&ps=$ps&order=desc"
        val resp = Net.get(
            url = url,
            charset = "utf-8",
            referer = "https://book.sfacg.com/Novel/$nid/",
            headers = mapOf("User-Agent" to DESKTOP_UA),
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            slow = true,
            tag = tag,
        )
        if (!resp.ok) error("SF 轻小说回复加载失败（HTTP ${resp.code}）")
        return parseSfacgReplyPage(resp.body, page = page, pageSize = ps)
    }

    private fun isSfacgPlaceholder(commentId: Long, displayName: String, title: String): Boolean =
        commentId == 0L || (displayName == "SF轻小说" && title == "公告")

    internal fun parseSfacgCommentPage(raw: String, page: Int = 0, pageSize: Int = 20): CommentPage {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("Cmts") ?: root.optJSONArray("ShortComments")
        val comments = ArrayList<BookComment>(arr?.length() ?: 0)
        var filteredPlaceholder = false
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val commentId = o.optLong("CommentID", 0L)
                val displayName = o.str("DisplayName").trim()
                val title = o.str("Title").trim()
                if (isSfacgPlaceholder(commentId, displayName, title)) {
                    filteredPlaceholder = true
                    continue
                }
                val content = cleanCommentHtml(o.str("Content"))
                val cleanTitle = cleanCommentHtml(title)
                if (content.isBlank() && cleanTitle.isBlank()) continue
                comments.add(
                    BookComment(
                        id = commentId.toString(),
                        user = displayName.ifBlank { "匿名书友" },
                        avatar = o.str("Avatar").trim(),
                        content = content,
                        timeMs = parseCommentTimeMs(o.str("CreateTime")),
                        title = cleanTitle,
                        likes = o.optInt("UsefulNum", 0),
                        replyCount = o.optInt("ReplyNum", 0),
                    ),
                )
            }
        }
        val notice = if (comments.isEmpty() && filteredPlaceholder) SFACG_MAINTENANCE_NOTICE else ""
        val hasMore = comments.size >= pageSize && !filteredPlaceholder
        val totalCount = root.optInt("ShortCommentNum", comments.size)
        return CommentPage(
            comments = comments,
            totalCount = totalCount,
            nextCursor = if (hasMore) (page + 1).toString() else "",
            hasMore = hasMore,
            notice = notice,
        )
    }

    internal fun parseSfacgReplyPage(raw: String, page: Int = 0, pageSize: Int = 10): CommentPage {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("Replys")
        val replies = ArrayList<BookComment>(arr?.length() ?: 0)
        var filteredPlaceholder = false
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val commentId = o.optLong("CommentID", 0L)
                val displayName = o.str("DisplayName").trim()
                val title = o.str("Title").trim()
                if (isSfacgPlaceholder(commentId, displayName, title)) {
                    filteredPlaceholder = true
                    continue
                }
                val content = cleanCommentHtml(o.str("Content"))
                if (content.isBlank()) continue
                replies.add(
                    BookComment(
                        id = commentId.toString(),
                        user = displayName.ifBlank { "匿名书友" },
                        avatar = o.str("Avatar").trim(),
                        content = content,
                        timeMs = parseCommentTimeMs(o.str("CreateTime")),
                        likes = o.optInt("UsefulNum", 0),
                    ),
                )
            }
        }
        val hasMore = replies.size >= pageSize && !filteredPlaceholder
        return CommentPage(
            comments = replies,
            totalCount = replies.size,
            nextCursor = if (hasMore) (page + 1).toString() else "",
            hasMore = hasMore,
        )
    }

    // ------------------------------------------------------------------
    //  轻小说文库 wenku8（老式 GBK 论坛 HTML 书评与帖子楼层）
    // ------------------------------------------------------------------

    internal fun extractWenku8Aid(url: String): Int =
        Wenku8Direct.extractAid(url)
            ?: error("无法从轻小说文库链接提取书号：$url")

    private fun wenku8AvatarUrl(uid: String): String {
        val clean = uid.trim()
        if (clean.isEmpty()) return ""
        return "http://avatar.wenku8.com/${clean.take(3)}/$clean.jpg"
    }

    private fun isWenku8CloudflareBlocked(code: Int, body: String): Boolean {
        if (Net.isCloudflareChallenge(code, body)) return true
        if (code == 403 || code == 503) return true
        if (body.contains("Just a moment", ignoreCase = true) && !body.contains("table", ignoreCase = true)) {
            return true
        }
        return false
    }

    private fun fetchWenku8BookComments(
        book: Book,
        cursor: String,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        val aid = extractWenku8Aid(book.url)
        val page = cursor.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = "https://www.wenku8.net/modules/article/reviews.php?aid=$aid&type=all&page=$page"
        val resp = Net.get(
            url = url,
            charset = "gbk",
            referer = "https://www.wenku8.net/book/$aid.htm",
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            slow = true,
            tag = tag,
        )
        if (isWenku8CloudflareBlocked(resp.code, resp.body)) {
            throw CommentChallengeException(
                verifyUrl = url,
                sourceName = "轻小说文库",
                message = "轻小说文库触发 Cloudflare 安全验证，请先完成验证后重试",
            )
        }
        if (!resp.ok) error("轻小说文库书评加载失败（HTTP ${resp.code}）")
        return parseWenku8BookCommentPage(resp.body, currentPage = page)
    }

    private fun fetchWenku8Replies(
        book: Book,
        commentId: String,
        cursor: String,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage {
        val aid = runCatching { extractWenku8Aid(book.url) }.getOrNull()
        val rid = commentId.trim()
        if (rid.isEmpty()) error("无效的轻小说文库书评帖子编号")
        val page = cursor.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = "https://www.wenku8.net/modules/article/reviewshow.php?rid=$rid&page=$page"
        val referer = if (aid != null) {
            "https://www.wenku8.net/modules/article/reviews.php?aid=$aid&type=all"
        } else {
            "https://www.wenku8.net/"
        }
        val resp = Net.get(
            url = url,
            charset = "gbk",
            referer = referer,
            useCache = !forceRefresh,
            forceRefresh = forceRefresh,
            slow = true,
            tag = tag,
        )
        if (isWenku8CloudflareBlocked(resp.code, resp.body)) {
            throw CommentChallengeException(
                verifyUrl = url,
                sourceName = "轻小说文库",
                message = "轻小说文库触发 Cloudflare 安全验证，请先完成验证后重试",
            )
        }
        if (!resp.ok) error("轻小说文库帖子详情加载失败（HTTP ${resp.code}）")
        return parseWenku8ReplyPage(resp.body, rid = rid, currentPage = page)
    }

    private fun parseWenku8PageStats(doc: org.jsoup.nodes.Document, fallbackPage: Int): Pair<Int, Int> {
        val statsText = doc.selectFirst("em#pagestats")?.text().orEmpty()
        val match = WENKU8_PAGE_STATS_REGEX.find(statsText)
        val cur = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: fallbackPage
        val total = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: cur
        return cur.coerceAtLeast(1) to total.coerceAtLeast(1)
    }

    internal fun parseWenku8BookCommentPage(html: String, currentPage: Int = 1): CommentPage {
        val doc = Rules.parse(html).apply { outputSettings().prettyPrint(false) }
        val (pageNum, totalPages) = parseWenku8PageStats(doc, currentPage)
        val rows = doc.select("table.grid tr")
        val comments = ArrayList<BookComment>(rows.size)
        for (tr in rows) {
            val a = tr.selectFirst("td.odd a[href*=reviewshow]") ?: continue
            val rid = WENKU8_RID_REGEX.find(a.attr("href"))?.groupValues?.getOrNull(1) ?: continue
            val title = a.text().trim()
            // 过滤全站/版块置顶公告帖（如 [顶] 小说资源交流专贴）
            if (title.isBlank() || title.startsWith("[顶]")) continue

            val evenCells = tr.select("td.even")
            val rv = evenCells.firstOrNull()?.text().orEmpty().split("/")
            val replyCount = rv.firstOrNull()?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val timeText = evenCells.lastOrNull()?.text()?.trim().orEmpty()

            val userLink = tr.selectFirst("td.odd a[href*=userpage]")
            val uid = WENKU8_UID_REGEX.find(userLink?.attr("href").orEmpty())?.groupValues?.getOrNull(1).orEmpty()
            val user = userLink?.text()?.trim().orEmpty().ifBlank { "匿名书友" }

            comments.add(
                BookComment(
                    id = rid,
                    user = user,
                    avatar = wenku8AvatarUrl(uid),
                    content = "",
                    timeMs = parseCommentTimeMs(timeText),
                    title = title,
                    replyCount = replyCount,
                ),
            )
        }
        val hasMore = totalPages > pageNum
        return CommentPage(
            comments = comments,
            totalCount = if (totalPages <= 1) comments.size else 0,
            nextCursor = if (hasMore) (pageNum + 1).toString() else "",
            hasMore = hasMore,
        )
    }

    internal fun parseWenku8ReplyPage(
        html: String,
        rid: String = "",
        currentPage: Int = 1,
    ): CommentPage {
        val doc = Rules.parse(html).apply { outputSettings().prettyPrint(false) }
        val (pageNum, totalPages) = parseWenku8PageStats(doc, currentPage)
        val tables = doc.select("table.grid")
        val replies = ArrayList<BookComment>(tables.size)
        for (t in tables) {
            val body = t.selectFirst("td.even div[style*=text-align:left]") ?: continue
            val bodyClone = body.clone()
            var postTitle = ""
            val firstStrong = bodyClone.selectFirst("strong")
            if (firstStrong != null) {
                val strongText = firstStrong.text().trim()
                if (strongText.startsWith("主题：") || strongText.startsWith("主题:")) {
                    postTitle = strongText.substringAfter("：").substringAfter(":").trim()
                    firstStrong.remove()
                }
            }
            val content = cleanCommentHtml(bodyClone.html()).ifBlank { cleanCommentHtml(body.html()) }
            if (content.isBlank() && postTitle.isBlank()) continue

            val userLink = t.selectFirst("td.odd a[href*=userpage]")
            val uid = WENKU8_UID_REGEX.find(userLink?.attr("href").orEmpty())?.groupValues?.getOrNull(1).orEmpty()
            val user = t.selectFirst("td.odd strong a")?.text()?.trim().orEmpty()
                .ifBlank { userLink?.text()?.trim().orEmpty() }
                .ifBlank { "匿名书友" }

            val timeText = t.selectFirst("td.even div[style*=float:right]")?.text()
                ?.substringBefore("|")
                ?.trim()
                .orEmpty()
            val anchor = t.selectFirst("td.even a[name^=yid]")
            val yid = anchor?.attr("name")?.trim().orEmpty()
            val floor = WENKU8_FLOOR_REGEX.find(anchor?.text().orEmpty())?.groupValues?.getOrNull(1).orEmpty()

            replies.add(
                BookComment(
                    id = yid.ifBlank { "w8_${rid}_${uid}_${floor.ifBlank { replies.size.toString() }}" },
                    user = user,
                    avatar = wenku8AvatarUrl(uid),
                    content = content,
                    timeMs = parseCommentTimeMs(timeText),
                    floor = floor,
                    title = postTitle,
                    replyCount = 0,
                ),
            )
        }
        val hasMore = totalPages > pageNum
        return CommentPage(
            comments = replies,
            totalCount = 0,
            nextCursor = if (hasMore) (pageNum + 1).toString() else "",
            hasMore = hasMore,
        )
    }

    // ------------------------------------------------------------------
    //  通用文本 / 时间 / URL 工具
    // ------------------------------------------------------------------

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

    private fun secToMs(sec: Long): Long = if (sec > 0L) sec * 1000L else 0L

    private fun urlEncode(s: String): String =
        runCatching { URLEncoder.encode(s, "UTF-8") }.getOrDefault(s)

    private fun originOf(url: String, fallback: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return fallback
        val scheme = uri.scheme ?: return fallback
        val authority = uri.authority ?: return fallback
        return "$scheme://$authority"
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

    private fun parseStringUrlArray(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val raw = when (val item = arr.opt(i)) {
                is String -> item.trim()
                is JSONObject -> item.str("url").trim().ifEmpty { item.str("src").trim() }
                else -> ""
            }
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                out.add(raw)
            }
        }
        return out.toList()
    }

    private fun JSONObject.str(name: String): String {
        val v = opt(name) ?: return ""
        if (v == JSONObject.NULL) return ""
        return v.toString()
    }
}
