package com.storm.shijuan.data.source.comic

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.storage.Store

/**
 * 禁漫天堂图片切片混淆还原算法
 */
object JmImageDescrambler {
    const val SCRAMBLE_ID = 220980

    private fun md5(s: String): String {
        val md = MessageDigest.getInstance("MD5")
        val b = md.digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(b.size * 2)
        for (byte in b) {
            val h = (byte.toInt() and 0xFF).toString(16)
            if (h.length == 1) sb.append('0')
            sb.append(h)
        }
        return sb.toString()
    }

    fun parseSrc(src: String): Pair<Int, String>? {
        val s = src.substringBefore('?').substringBefore('#')
        val m = Regex("""/media/photos/(\d+)/([^/]+)$""").find(s) ?: return null
        val aid = m.groupValues[1].toIntOrNull() ?: return null
        val fnWithExt = m.groupValues[2]
        val fn = fnWithExt.substringBeforeLast(".")
        return Pair(aid, fn)
    }

    fun segNum(aid: Int, fn: String): Int {
        if (aid < SCRAMBLE_ID) return 0
        if (aid < 268850) return 10
        val x = if (aid < 421926) 10 else 8
        val h = md5("$aid$fn")
        val c = h.last().code
        return (c % x) * 2 + 2
    }

    fun stripCount(src: String): Int {
        // JM serves GIF pages in reading order, including in scrambled chapters.
        if (src.substringBefore('?').substringBefore('#').endsWith(".gif", ignoreCase = true)) return 0
        val (chapter, filename) = parseSrc(src) ?: return 0
        return segNum(chapter, filename)
    }
}

/**
 * 禁漫天堂 (JMcomic) 漫画源实现
 */
class JmComicSource : ComicSource {
    override val id: String = "jm"
    override val name: String = "JMcomic"

    private val hosts = listOf(
        "https://jm-proxy.us.ci",
        "https://www.cdnhth.club",
    )
    @Volatile
    private var liveHost = hosts.first()

    private var store: Store? = null

    fun init(st: Store) {
        store = st
    }

    private fun candidateHosts(): List<String> {
        val list = mutableListOf<String>()
        val direct = store?.isJmDirectEnabled() ?: false
        if (direct) {
            list.add("https://www.cdnhth.club")
            list.add("https://18comic.vip")
            return list.distinct()
        }
        val custom = store?.jmProxyUrl().orEmpty()
        if (custom.isNotBlank()) {
            list.add(custom.trimEnd('/'))
        }
        list.add(liveHost)
        list.addAll(hosts)
        return list.distinct()
    }

    private val key = "880c64833265ad47a928afcf1b1220f5".toByteArray(Charsets.UTF_8)
    private val token = "1c6fa345eea2e10d5a30880ec2a7e0b3"
    private val tokenParam = "1700000000,2.0.20"
    private val userAgent = "Mozilla/5.0 (Linux; Android 13; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val fallbackImgHost = "https://cdn-msp2.jmdanjonproxy.vip"
    private var cachedImgHost = fallbackImgHost
    private var imgHostExpires = 0L
    private var chapterKey = ""
    private var chapterResponse = ""
    private var chapterExpires = 0L

    override fun headers(): Map<String, String> = imageHeaders()

    fun imageHeaders(): Map<String, String> = mapOf(
        "User-Agent" to userAgent,
        "Referer" to "$liveHost/",
        "X-JM" to "1",
    )

    private fun decryptAes(b64: String): String {
        return runCatching {
            val data = runCatching {
                java.util.Base64.getMimeDecoder().decode(b64)
            }.getOrNull()?.takeIf { it.isNotEmpty() }
                ?: android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            val keySpec = SecretKeySpec(key, "AES")
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec)
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun unwrap(body: String): String {
        if (body.isBlank()) return ""
        val trimmed = body.trim()
        val jsonStart = trimmed.indexOf('{')
        if (jsonStart < 0) return ""
        val jsonStr = trimmed.substring(jsonStart)
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return ""
        if (obj.optInt("code", 200) != 200) return ""
        val data = obj.opt("data") ?: return ""
        return when (data) {
            is String -> decryptAes(data)
            is JSONObject -> data.toString()
            is JSONArray -> data.toString()
            else -> data.toString()
        }
    }

    private fun getApi(path: String, candidates: List<String> = candidateHosts(), timeoutMs: Long = 0): String {
        for (h in candidates) {
            val url = if (path.startsWith("http")) path else "$h$path"
            val reqHeaders = mapOf(
                "token" to token,
                "tokenparam" to tokenParam,
                "User-Agent" to userAgent,
                "Referer" to "$h/",
                "X-JM" to "1",
            )
            val resp = Net.get(url, headers = reqHeaders, referer = "$h/", useCache = false, fast = true, timeoutMs = timeoutMs)
            if (resp.ok && resp.body.isNotBlank()) {
                val unwrapped = unwrap(resp.body)
                if (unwrapped.isNotBlank()) {
                    liveHost = h
                    return unwrapped
                }
            }
        }
        return ""
    }

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    @Synchronized private fun getImgHost(): String {
        if (monotonicMs() < imgHostExpires) return cachedImgHost
        // The image origin is optional; don't stall the first page trying every API mirror.
        val setting = getApi("/setting", listOf(liveHost), timeoutMs = 4_000)
        val raw = runCatching { JSONObject(setting).optString("img_host") }.getOrDefault("").trimEnd('/')
        val host = raw.toHttpUrlOrNull()
        if (host != null) cachedImgHost = host.toString().trimEnd('/')
        imgHostExpires = monotonicMs() + if (host == null) 30_000L else 600_000L
        return cachedImgHost
    }

    // Detail, TOC and the first page list often request the exact same chapter in succession.
    private fun chapterData(id: String): String {
        val route = candidateHosts().first()
        synchronized(this) {
            if (chapterKey == "$route|$id" && monotonicMs() < chapterExpires) return chapterResponse
        }
        val raw = getApi("/chapter?id=$id")
        // Don't pin an incomplete/empty page list for the next retry.
        val hasPages = runCatching { (JSONObject(raw).optJSONArray("images")?.length() ?: 0) > 0 }.getOrDefault(false)
        if (hasPages) synchronized(this) {
            chapterKey = "$route|$id"
            chapterResponse = raw
            chapterExpires = monotonicMs() + 60_000L
        }
        return raw
    }

    override fun home(): List<Comic> {
        return exploreCategory("mr")
    }

    /** 探索分类，例如 "doujin", "single", "short", "hanman", "meiman", "another", "3D", "another_cosplay", "mr", "mv", "tf" */
    fun exploreCategory(catKey: String, page: Int = 1): List<Comic> {
        val path = when (catKey) {
            "mv" -> "/categories/filter?page=$page&order=&c=&o=mv"
            "tf" -> "/categories/filter?page=$page&order=&c=&o=tf"
            "mr" -> "/categories/filter?page=$page&order=&c=&o=mr"
            else -> "/categories/filter?page=$page&order=&c=$catKey&o=mr"
        }
        val raw = getApi(path)
        return parseComicList(raw)
    }

    fun parseAid(s: String): Int? {
        val trimmed = s.trim()
        if (trimmed.all { it.isDigit() } && trimmed.length in 3..9) {
            return trimmed.toIntOrNull()
        }
        val prefixMatch = Regex("""^(?:车牌号?|JM|jm)?[:\s_-]*(\d{3,9})$""", RegexOption.IGNORE_CASE).find(trimmed)
        if (prefixMatch != null) {
            return prefixMatch.groupValues[1].toIntOrNull()
        }
        val urlMatch = Regex("""(?:id=|album/|photo/)(\d{3,9})""").find(trimmed)
        if (urlMatch != null) {
            return urlMatch.groupValues[1].toIntOrNull()
        }
        return null
    }

    fun fetchAlbum(aid: Int): Comic? {
        val raw = getApi("/album?id=$aid").ifBlank { getApi("/chapter?id=$aid") }
        if (raw.isBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val id = obj.optString("id").ifBlank { aid.toString() }
            val name = obj.optString("name").trim()
            if (name.isBlank()) return null
            val authorArr = obj.optJSONArray("author")
            val author = if (authorArr != null && authorArr.length() > 0) {
                (0 until authorArr.length()).map { authorArr.optString(it) }
                    .filter { it.isNotBlank() && it != "N/A" && it != "null" }
                    .joinToString("/")
            } else {
                obj.optString("author").takeIf { it != "N/A" && it != "null" } ?: ""
            }
            val intro = obj.optString("description").trim()
            val imgHost = getImgHost()
            val cover = "$imgHost/media/albums/${id}_3x4.jpg"
            val series = obj.optJSONArray("series")
            val totalPhotos = obj.optInt("total_photos", 0)
            val latest = if (series != null && series.length() > 0) {
                "共 ${series.length()} 话"
            } else if (totalPhotos > 0) {
                "共 $totalPhotos 页"
            } else "JMcomic"
            Comic(
                name = name,
                cover = cover,
                author = author.ifBlank { "JM" },
                intro = intro,
                latest = latest,
                url = "$liveHost/album?id=$id",
                sourceId = "jm",
                sourceName = "JMcomic",
                status = "完结",
                pathWord = id,
                detailed = true,
            )
        }.getOrNull()
    }

    override fun search(keyword: String): List<Comic> {
        val trimmed = keyword.trim()
        val aid = parseAid(trimmed)
        if (aid != null) {
            val direct = fetchAlbum(aid)
            if (direct != null) {
                return listOf(direct)
            }
        }

        val kw = URLEncoder.encode(trimmed, "UTF-8")
        val path = "/search?page=1&o=mr&search_query=$kw&main_tag=0"
        val raw = getApi(path)
        val list = parseComicList(raw)
        if (list.isNotEmpty()) return list

        if (raw.isNotBlank()) {
            val redirectAid = runCatching {
                val obj = JSONObject(raw)
                val directId = obj.optInt("redirect_aid", 0).takeIf { it > 0 }
                    ?: obj.optString("redirect_aid").toIntOrNull()
                directId
            }.getOrNull()
            if (redirectAid != null && redirectAid > 0) {
                val direct = fetchAlbum(redirectAid)
                if (direct != null) return listOf(direct)
            }
        }

        return emptyList()
    }

    private fun parseComicList(jsonStr: String): List<Comic> {
        if (jsonStr.isBlank()) return emptyList()
        val imgHost = getImgHost()
        val out = mutableListOf<Comic>()
        runCatching {
            val arr: JSONArray = if (jsonStr.trim().startsWith("[")) {
                JSONArray(jsonStr)
            } else {
                val obj = JSONObject(jsonStr)
                obj.optJSONArray("content") ?: JSONArray()
            }
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id")
                if (id.isBlank()) continue
                val name = item.optString("name").trim()
                var author = item.optString("author").trim()
                if (author == "N/A" || author == "null") author = ""
                val cat = item.optJSONObject("category")?.optString("title").orEmpty()
                val subCat = item.optJSONObject("category_sub")?.optString("title").orEmpty()
                val kind = listOf(cat, subCat).filter { it.isNotBlank() }.joinToString("/")
                val intro = item.optString("description").trim()
                val cover = "$imgHost/media/albums/${id}_3x4.jpg"
                val latest = if (kind.isNotBlank()) kind else "JMcomic"
                out.add(
                    Comic(
                        name = name,
                        cover = cover,
                        author = author.ifBlank { "JM" },
                        intro = intro,
                        latest = latest,
                        url = "$liveHost/album?id=$id",
                        sourceId = "jm",
                        sourceName = "JMcomic",
                        status = "完结",
                        pathWord = id,
                        detailed = false,
                    )
                )
            }
        }
        return out
    }

    override fun detail(comic: Comic): Comic {
        val aid = comic.pathWord.ifBlank {
            Regex("""(?:id=|album/)(\d+)""").find(comic.url)?.groupValues?.get(1).orEmpty()
        }
        if (aid.isBlank()) return comic
        val raw = chapterData(aid)
        if (raw.isBlank()) return comic
        return runCatching {
            val obj = JSONObject(raw)
            val name = obj.optString("name").ifBlank { comic.name }
            val authorArr = obj.optJSONArray("author")
            val author = if (authorArr != null && authorArr.length() > 0) {
                (0 until authorArr.length()).joinToString("/") { authorArr.optString(it) }
            } else comic.author
            val intro = obj.optString("description").ifBlank { comic.intro }
            val series = obj.optJSONArray("series")
            val totalPhotos = obj.optInt("total_photos", 0)
            val latest = if (series != null && series.length() > 0) {
                "共 ${series.length()} 话"
            } else if (totalPhotos > 0) {
                "共 $totalPhotos 页"
            } else comic.latest
            comic.copy(
                name = name,
                author = author,
                intro = intro,
                latest = latest,
                detailed = true,
            )
        }.getOrDefault(comic)
    }

    override fun chapters(comic: Comic): List<ComicChapter> {
        val aid = comic.pathWord.ifBlank {
            Regex("""(?:id=|album/)(\d+)""").find(comic.url)?.groupValues?.get(1).orEmpty()
        }
        if (aid.isBlank()) return emptyList()
        val raw = chapterData(aid)
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val obj = JSONObject(raw)
            val series = obj.optJSONArray("series")
            val out = mutableListOf<ComicChapter>()
            if (series != null && series.length() > 0) {
                for (i in 0 until series.length()) {
                    val s = series.optJSONObject(i) ?: continue
                    val sid = s.optString("id")
                    if (sid.isBlank()) continue
                    val sname = s.optString("name").ifBlank { "第 ${s.optString("sort", "${i + 1}")} 话" }
                    out.add(
                        ComicChapter(
                            name = sname,
                            url = "$liveHost/chapter?id=$sid",
                            index = i,
                            sourceId = "jm",
                        )
                    )
                }
            } else {
                val sname = obj.optString("name").ifBlank { "全一话" }
                out.add(
                    ComicChapter(
                        name = sname,
                        url = "$liveHost/chapter?id=$aid",
                        index = 0,
                        sourceId = "jm",
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    override fun pages(comic: Comic, chapter: ComicChapter): ComicPages {
        val cid = Regex("""(?:id=|chapter/)(\d+)""").find(chapter.url)?.groupValues?.get(1)
            ?: chapter.url.filter { it.isDigit() }.ifBlank { comic.pathWord }
        val raw = chapterData(cid)
        if (raw.isBlank()) return ComicPages(chapter.name, emptyList(), "$liveHost/")
        return runCatching {
            val obj = JSONObject(raw)
            val imagesArr = obj.optJSONArray("images") ?: JSONArray()
            val imgHost = getImgHost()
            val imgs = mutableListOf<String>()
            for (i in 0 until imagesArr.length()) {
                val fn = imagesArr.optString(i)
                if (fn.isNotBlank()) {
                    imgs.add("$imgHost/media/photos/$cid/$fn")
                }
            }
            ComicPages(
                title = chapter.name,
                images = imgs,
                referer = "$liveHost/",
                headers = imageHeaders(),
            )
        }.getOrDefault(ComicPages(chapter.name, emptyList(), "$liveHost/"))
    }
}
