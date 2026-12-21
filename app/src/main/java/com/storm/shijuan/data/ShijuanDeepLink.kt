package com.storm.shijuan.data

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater
import java.util.zip.Inflater

/** 拾卷专属深链解析结果。 */
sealed class ShijuanDeepLinkTarget {
    abstract val rawLink: String
    abstract val displayName: String
    abstract val isComic: Boolean

    data class OpenBook(
        val book: Book,
        override val rawLink: String = "",
    ) : ShijuanDeepLinkTarget() {
        override val displayName: String get() = book.name
        override val isComic: Boolean get() = false
    }

    data class OpenComic(
        val comic: Comic,
        override val rawLink: String = "",
    ) : ShijuanDeepLinkTarget() {
        override val displayName: String get() = comic.name
        override val isComic: Boolean get() = true
    }
}

/**
 * 拾卷专属超短分享链接工具：
 * - 紧凑格式：`shijuan://o/<Base64UrlToken>`（仅编码类型 + 源ID + 压缩URL + 短书名，无需携带封面/简介等冗余字段）
 * - 兼容旧格式：`shijuan://book?...` 与 `shijuan://comic?...`
 * - 支持从任意剪贴板分享文案中自动提取链接（`extractFromText`）
 */
object ShijuanDeepLink {

    const val SCHEME = "shijuan"
    const val HOST_SHORT = "o"
    const val HOST_BOOK = "book"
    const val HOST_COMIC = "comic"

    private val LINK_REGEX = Regex(
        pattern = """shijuan://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+""",
        option = RegexOption.IGNORE_CASE,
    )

    /** 记录本机刚刚分享出去的链接，避免切回拾卷时剪贴板弹窗误触发。 */
    @Volatile
    var lastSharedLink: String? = null
        private set

    fun markLocallyShared(link: String) {
        lastSharedLink = link.trim()
    }

    fun buildBookLink(book: Book): String =
        buildCompactLink(isComic = false, sourceId = book.sourceId, url = book.url, name = book.name)

    fun buildBookShareText(book: Book): String {
        val link = buildBookLink(book)
        markLocallyShared(link)
        return "我在「拾卷」看《${book.name}》\n$link\n复制本段打开拾卷即可直达"
    }

    fun buildComicLink(comic: Comic): String =
        buildCompactLink(isComic = true, sourceId = comic.sourceId, url = comic.url, name = comic.name)

    fun buildComicShareText(comic: Comic): String {
        val link = buildComicLink(comic)
        markLocallyShared(link)
        return "我在「拾卷」看漫画《${comic.name}》\n$link\n复制本段打开拾卷即可直达"
    }

    /** 从整段分享文案或剪贴板文本中自动提取并解析第一个拾卷链接。 */
    fun extractFromText(text: String?): ShijuanDeepLinkTarget? {
        if (text.isNullOrBlank()) return null
        val match = LINK_REGEX.find(text) ?: return null
        val raw = match.value.trimEnd('.', ',', ';', '!', '?', ')', ']', '。', '，', '！', '？')
        return parse(raw)
    }

    fun parse(rawUrl: String?): ShijuanDeepLinkTarget? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null

        if (host == HOST_SHORT) {
            val token = uri.rawPath.orEmpty().trim('/').ifBlank { uri.rawQuery.orEmpty().trim() }
            return parseCompactToken(token, trimmed)
        }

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
                    book = Book(
                        sourceId = sourceId,
                        url = url,
                        name = name,
                        author = author,
                        cover = cover,
                        kind = kind,
                    ),
                    rawLink = trimmed,
                )
            }
            HOST_COMIC -> ShijuanDeepLinkTarget.OpenComic(
                comic = Comic(
                    sourceId = sourceId,
                    url = url,
                    name = name,
                    author = author,
                    cover = cover,
                ),
                rawLink = trimmed,
            )
            else -> null
        }
    }

    private fun buildCompactLink(isComic: Boolean, sourceId: String, url: String, name: String): String {
        val compactUrl = when {
            url.startsWith("https://") -> "^" + url.removePrefix("https://")
            url.startsWith("http://") -> "~" + url.removePrefix("http://")
            else -> url
        }
        val cleanName = name.replace('\n', ' ').trim().take(24)
        val payload = "${if (isComic) "c" else "b"}\n${sourceId.trim()}\n$compactUrl\n$cleanName"
        val rawBytes = payload.toByteArray(StandardCharsets.UTF_8)
        val deflated = deflateRaw(rawBytes)
        val chosen = if (deflated.size < rawBytes.size) {
            byteArrayOf(2) + deflated
        } else {
            byteArrayOf(1) + rawBytes
        }
        val token = base64UrlEncode(chosen)
        return "$SCHEME://$HOST_SHORT/$token"
    }

    private fun parseCompactToken(token: String, rawLink: String): ShijuanDeepLinkTarget? {
        if (token.isBlank()) return null
        val bytes = base64UrlDecode(token) ?: return null
        if (bytes.size < 2) return null
        val flag = bytes[0].toInt()
        val body = bytes.copyOfRange(1, bytes.size)
        val plainBytes = when (flag) {
            1 -> body
            2 -> inflateRaw(body) ?: return null
            else -> return null
        }
        val parts = String(plainBytes, StandardCharsets.UTF_8).split('\n')
        if (parts.size < 3) return null
        val kindFlag = parts[0]
        val sourceId = parts[1].trim()
        val rawCompactUrl = parts[2].trim()
        val name = parts.getOrNull(3)?.trim().orEmpty().ifBlank { "未知作品" }
        if (sourceId.isBlank() || rawCompactUrl.isBlank()) return null

        val url = when {
            rawCompactUrl.startsWith("^") -> "https://" + rawCompactUrl.removePrefix("^")
            rawCompactUrl.startsWith("~") -> "http://" + rawCompactUrl.removePrefix("~")
            else -> rawCompactUrl
        }

        return when (kindFlag) {
            "b" -> ShijuanDeepLinkTarget.OpenBook(
                book = Book(sourceId = sourceId, url = url, name = name),
                rawLink = rawLink,
            )
            "c" -> ShijuanDeepLinkTarget.OpenComic(
                comic = Comic(sourceId = sourceId, url = url, name = name),
                rawLink = rawLink,
            )
            else -> null
        }
    }

    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(input.size)
            val buf = ByteArray(256)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflateRaw(input: ByteArray): ByteArray? {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream(input.size * 2)
            val buf = ByteArray(256)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                    if (out.size() > 8192) return null
                }
            }
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private fun base64UrlEncode(data: ByteArray): String {
        val sb = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else -1
            sb.append(B64_ALPHABET[b0 ushr 2])
            sb.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 ushr 4 else 0)])
            if (b1 >= 0) {
                sb.append(B64_ALPHABET[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 ushr 6 else 0)])
            }
            if (b2 >= 0) {
                sb.append(B64_ALPHABET[b2 and 0x3F])
            }
            i += 3
        }
        return sb.toString()
    }

    private fun base64UrlDecode(text: String): ByteArray? {
        val clean = text.trimEnd('=')
        if (clean.isEmpty()) return null
        val out = ByteArrayOutputStream((clean.length * 3) / 4)
        var buffer = 0
        var bits = 0
        for (ch in clean) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-', '+' -> 62
                '_', '/' -> 63
                else -> return null
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private fun dec(v: String): String = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)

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
