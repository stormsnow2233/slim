package com.storm.shijuan.data

import org.json.JSONObject

internal object QqReading {
    const val ID = "qqreading"
    private const val BASE = "https://book.qq.com"

    val source = Source(
        id = ID, name = "QQ阅读", group = "出版书", base = BASE,
        note = "官网书目和目录；公开章节可在拾卷阅读，订阅章节前往 QQ 阅读。",
        status = "verified", enabledByDefault = false, probeKeyword = "三体",
        search = SearchRule(
            url = "/book-search/{key}", list = ".result-item",
            fields = mapOf(
                "name" to "a.wrap@title", "bookUrl" to "a.wrap@href",
                "author" to "a[href*=/book-writer/]@text", "intro" to ".intro@text",
                "cover" to "img@data-src || img@src",
            ),
        ),
    )

    private val bookPage = Regex("""https://book\.qq\.com/book-detail/(\d+)/?""")
    private fun bookId(url: String) = bookPage.matchEntire(url)?.groupValues?.get(1)

    fun detail(book: Book): Book {
        val bid = bookId(book.url) ?: return book
        val response = Net.get("$BASE/api/book/detail?bid=$bid", referer = book.url, useCache = true)
        if (!response.ok) return book
        val json = runCatching { JSONObject(response.body) }.getOrNull() ?: return book
        val data = json.optJSONObject("data") ?: return book
        if (json.optInt("code", -1) != 0 || data.optString("bid") != bid) return book
        return book.copy(
            name = data.optString("title").ifBlank { book.name },
            author = data.optString("author").ifBlank { book.author },
            intro = data.optString("intro").ifBlank { book.intro },
            kind = data.optString("category3Name").ifBlank { book.kind },
            wordCount = data.optString("totalWords").ifBlank { book.wordCount },
            latest = data.optString("updateTimeStr").ifBlank { book.latest },
        )
    }

    fun cover(bookUrl: String): String {
        val bid = bookId(bookUrl) ?: return ""
        val bucket = bid.toLongOrNull()?.rem(1000) ?: return ""
        return "https://wfqqreader-1252317822.image.myqcloud.com/cover/$bucket/$bid/t5_$bid.jpg"
    }

    fun toc(book: Book): Result<Toc> = runCatching {
        val bid = requireNotNull(bookId(book.url)) { "QQ 阅读书籍链接无效" }
        val response = Net.get("$BASE/book-chapter/$bid", referer = book.url, useCache = true)
        check(response.ok) { response.error.ifBlank { "QQ 阅读目录请求失败" } }
        Toc(parseChapters(bid, response.body))
    }

    /** QQ 阅读官网在搜索无结果时返回 HTTP 404 并渲染「暂无结果，换个词试试～」。 */
    fun isEmptySearchResponse(code: Int, body: String): Boolean =
        code == 404 && (body.contains("暂无结果") || body.contains("error-page"))

    internal fun parseChapters(bid: String, html: String): List<Chapter> {
        // 官网同时输出正序和倒序两份目录。章节链接末段是本书内的章节序号。
        val prefix = "$BASE/book-read/$bid/"
        val chapters = sortedMapOf<Long, Chapter>()
        for (link in Rules.parse(html).select(".book-dir a.list-a[href]")) {
            val url = Rules.absUrl(BASE, link.attr("href"))
            if (!url.startsWith(prefix)) continue
            val number = url.removePrefix(prefix).toLongOrNull() ?: continue
            val name = link.selectFirst(".name")?.text().orEmpty()
            val locked = link.selectFirst(".lock") != null || link.parent()?.selectFirst(".lock") != null
            if (name.isNotBlank()) {
                val prevLocked = chapters[number]?.isVip == true
                chapters[number] = Chapter(name, url, isVip = locked || prevLocked)
            }
        }
        check(chapters.isNotEmpty()) { "QQ 阅读未返回这本书的章节目录" }
        return chapters.values.mapIndexed { index, chapter -> chapter.copy(index = index) }
    }

    class SubscriptionRequired : Exception("QQ 阅读仅公开了本章试读。请前往官网使用有阅读权限的账号继续，或换源阅读。")

    class FontEncrypted : Exception("QQ 阅读本章启用了网页字体加密，暂不支持直读。请换源或前往官网查看。")

    fun chapter(chapter: Chapter, html: String): Result<Content> = runCatching {
        val doc = Rules.parse(html)
        if (doc.selectFirst(".purchase") != null) throw SubscriptionRequired()
        val article = doc.selectFirst("#article.chapter-content")
        val body = article?.html().orEmpty()
        val text = Rules.htmlToParagraphs(body, chapter.url)
        if (text.isBlank()) {
            if (article?.hasClass("font-encrypt") == true ||
                (html.contains("font-encrypt") && html.contains("fontResponse"))
            ) {
                throw FontEncrypted()
            }
            error("QQ 阅读未返回可读正文，可在官网查看本章。")
        }
        Content(doc.selectFirst(".chapter-title")?.text().orEmpty().ifBlank { chapter.name }, text, body)
    }
}
