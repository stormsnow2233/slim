package com.storm.shijuan.data

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** 拾卷专属深链解析结果。 */
sealed class ShijuanDeepLinkTarget {
    data class OpenBook(val book: Book) : ShijuanDeepLinkTarget()
    data class OpenComic(val comic: Comic) : ShijuanDeepLinkTarget()
}

/**
 * 拾卷专属分享链接工具：
 * - 小说：`shijuan://book?s=<sourceId>&u=<url>&n=<name>&a=<author>&c=<cover>&k=<kind>`
 * - 漫画：`shijuan://comic?s=<sourceId>&u=<url>&n=<name>&a=<author>&c=<cover>`
 * 纯 JVM 实现，便于在单元测试中直接验证编解码往返。
 */
object ShijuanDeepLink {

    const val SCHEME = "shijuan"
    const val HOST_BOOK = "book"
    const val HOST_COMIC = "comic"

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun dec(v: String): String = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)

    fun buildBookLink(book: Book): String {
        val params = ArrayList<String>(6)
        params += "s=${enc(book.sourceId)}"
        params += "u=${enc(book.url)}"
        if (book.name.isNotBlank()) params += "n=${enc(book.name)}"
        if (book.author.isNotBlank()) params += "a=${enc(book.author)}"
        if (book.cover.isNotBlank()) params += "c=${enc(book.cover)}"
        if (book.kind.isNotBlank()) params += "k=${enc(book.kind)}"
        return "$SCHEME://$HOST_BOOK?${params.joinToString("&")}"
    }

    fun buildBookShareText(book: Book): String {
        val authorPart = if (book.author.isNotBlank()) "（${book.author}）" else ""
        val link = buildBookLink(book)
        return "我在「拾卷」看《${book.name}》$authorPart\n点此在拾卷打开：$link"
    }

    fun buildComicLink(comic: Comic): String {
        val params = ArrayList<String>(5)
        params += "s=${enc(comic.sourceId)}"
        params += "u=${enc(comic.url)}"
        if (comic.name.isNotBlank()) params += "n=${enc(comic.name)}"
        if (comic.author.isNotBlank()) params += "a=${enc(comic.author)}"
        if (comic.cover.isNotBlank()) params += "c=${enc(comic.cover)}"
        return "$SCHEME://$HOST_COMIC?${params.joinToString("&")}"
    }

    fun parse(rawUrl: String?): ShijuanDeepLinkTarget? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null
        val query = parseQuery(uri.rawQuery)

        val sourceId = query["s"].orEmpty().trim()
        val url = query["u"].orEmpty().trim()
        if (sourceId.isBlank() || url.isBlank()) return null

        val name = query["n"].orEmpty().trim().ifBlank { "未知作品" }
        val author = query["a"].orEmpty().trim()
        val cover = query["c"].orEmpty().trim()

        return when (host) {
            HOST_BOOK -> {
                val kind = query["k"].orEmpty().trim()
                ShijuanDeepLinkTarget.OpenBook(
                    Book(
                        sourceId = sourceId,
                        url = url,
                        name = name,
                        author = author,
                        cover = cover,
                        kind = kind,
                    ),
                )
            }
            HOST_COMIC -> ShijuanDeepLinkTarget.OpenComic(
                Comic(
                    sourceId = sourceId,
                    url = url,
                    name = name,
                    author = author,
                    cover = cover,
                ),
            )
            else -> null
        }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = dec(pair.substring(0, eq))
            val value = dec(pair.substring(eq + 1))
            map[key] = value
        }
        return map
    }
}
