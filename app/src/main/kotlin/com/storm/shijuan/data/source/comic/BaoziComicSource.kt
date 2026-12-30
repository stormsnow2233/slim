package com.storm.shijuan.data.source.comic

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.regex.Pattern
import com.storm.shijuan.data.network.Net

/**
 * 包子漫画源 (BaoziMH)
 * 采用极速高可用镜像 cn.webmota.com，免登录免翻墙，超全漫画资源（古见同学等热门日漫全收录且章节完整）
 */
class BaoziComicSource : ComicSource {
    override val id: String = "baozimh"
    override val name: String = "包子漫画"

    private val mirrors: List<String> = listOf(
        "https://www.twmanga.com",
        "https://cn.baozimh.com",
        "https://www.baozimh.com",
        "https://cn.webmota.com",
        "https://www.webmota.com",
    )

    private val appHosts: List<String> = listOf(
        "appgb-vdkr.baozimh.com",
        "appgb1-vdkr.baozimh.com",
        "appgb2-vdkr.baozimh.com",
        "app1-vdkr.baozimh.com",
        "app2-vdkr.baozimh.com",
    )

    private val appHeaders: Map<String, String> = mapOf(
        "User-Agent" to "baozimh_android/1.0.31/gb/adset",
        "Referer" to "https://app.baozimh.com/",
        "app-id" to "cn.sts.xiaoyun.ordermeals",
        "app-version" to "1.0.31",
        "device-code" to "2c712c6ba4e95a9f4157f94e1794a86c",
        "device-id" to "BE2A.250530.026.F3",
    )

    @Volatile
    private var liveBase: String = mirrors.first()
    private val base: String get() = liveBase

    private fun extractPath(urlOrPath: String): String {
        val s = urlOrPath.trim()
        if (s.startsWith("http://") || s.startsWith("https://")) {
            val schemeEnd = s.indexOf("://")
            val pathStart = s.indexOf('/', schemeEnd + 3)
            return if (pathStart >= 0) s.substring(pathStart) else "/"
        }
        return if (s.startsWith("/")) s else "/$s"
    }

    private fun normalizeChapterPath(urlOrPath: String): String {
        val path = extractPath(urlOrPath).replace("&amp;", "&")
        if (path.contains("/user/page_direct")) {
            val comicId = Regex("""[?&]comic_id=([^&]+)""").find(path)?.groupValues?.get(1).orEmpty()
            val sectionSlot = Regex("""[?&]section_slot=(\d+)""").find(path)?.groupValues?.get(1) ?: "0"
            val chapterSlot = Regex("""[?&]chapter_slot=(\d+)""").find(path)?.groupValues?.get(1) ?: "0"
            if (comicId.isNotBlank()) {
                return "/comic/chapter/$comicId/${sectionSlot}_${chapterSlot}.html"
            }
        }
        return path
    }

    private fun fetch(path: String, fast: Boolean = false): Net.Resp {
        val cleanPath = path.replace("&amp;", "&")
        val relPath = normalizeChapterPath(cleanPath)
        val order = listOf(liveBase) + mirrors.filter { it != liveBase }
        val perMirrorTimeout = if (fast) 5_000L else 8_000L
        var lastErr = ""
        for (b in order) {
            val url = "$b$relPath"
            val r = Net.get(url, referer = "$b/", useCache = true, fast = fast, timeoutMs = perMirrorTimeout)
            if (r.ok) {
                if (r.body.contains("Just a moment...") || r.body.contains("cf-browser-verification") || r.body.contains("gk-gatekeeper") || r.body.contains("challenge_required")) {
                    lastErr = "触发防火墙验证"
                    continue
                }
                liveBase = b
                return r
            } else {
                lastErr = r.error.ifBlank { "HTTP ${r.code}" }
            }
        }
        // 搜索与分类在网页镜像全部不可用时，回退至官方 App 通道
        if (relPath.startsWith("/search") || relPath.startsWith("/classify")) {
            for (host in appHosts.take(2)) {
                val appUrl = "https://$host/baozimhapp$relPath"
                val r = Net.get(
                    appUrl,
                    referer = "https://app.baozimh.com/",
                    headers = appHeaders,
                    useCache = true,
                    fast = true,
                    timeoutMs = perMirrorTimeout,
                )
                if (r.ok && !r.body.contains("cf-browser-verification") && !r.body.contains("challenge_required")) {
                    return r
                }
            }
        }
        return Net.Resp(false, 0, "", "包子漫画镜像暂时不可达: ${lastErr.ifBlank { "网络不通或触发验证" }}")
    }

    override fun home(): List<Comic> {
        val r = fetch("/classify", fast = true)
        if (!r.ok) return emptyList()
        return parseComics(r.body)
    }

    override fun search(keyword: String): List<Comic> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val r = fetch("/search?q=$kw", fast = true)
        if (!r.ok) {
            throw IllegalStateException(Net.friendlyError(IllegalStateException(r.error.ifBlank { "HTTP ${r.code}" })))
        }
        val comics = parseComics(r.body)
        if (comics.isEmpty()) {
            throw IllegalStateException("包子漫画未搜到「$keyword」")
        }
        return comics
    }

    private fun parseComics(html: String): List<Comic> {
        // 包子漫画条目形式：<a href="/comic/..." title="..."> 或者内部带有 h3 class="text-truncate"
        val list = mutableListOf<Comic>()
        COMIC_LINK_REGEX.findAll(html).forEach { m ->
            val href = m.groupValues[1]
            val inner = m.groupValues[2]
            // 从 inner 中提取标题
            var title = H3_TRUNCATE_REGEX.find(inner)?.groupValues?.get(1)?.trim().orEmpty()
            if (title.isBlank()) {
                title = ALT_ATTR_REGEX.find(inner)?.groupValues?.get(1)?.trim().orEmpty()
            }
            if (title.isBlank()) {
                title = TITLE_ATTR_REGEX.find(m.value)?.groupValues?.get(1)?.trim().orEmpty()
            }
            title = stripHtml(title)
            if (title.isBlank() || href.contains("/comic/chapter/")) return@forEach

            // 提取封面（过滤站内 logo / 占位图）并统一归一化至高可用 CDN
            val cover = (COVER_SRC_REGEX.find(inner)?.groupValues?.get(1)?.takeIf { isValidCoverUrl(it) }
                ?: AMP_IMG_SRC_REGEX.findAll(inner).map { it.groupValues[1] }.firstOrNull { isValidCoverUrl(it) }.orEmpty())
                .let { if (it.isNotBlank()) normalizeImageUrl(it) else "" }

            val cleanUrl = if (href.startsWith("http")) href else "$base$href"
            list.add(
                Comic(
                    name = title,
                    url = cleanUrl,
                    cover = cover,
                    sourceId = id,
                    sourceName = name,
                )
            )
        }
        return list.distinctBy { it.url }
    }

    override fun detail(comic: Comic): Comic {
        val r = fetch(comic.url)
        if (!r.ok) return comic
        val s = r.body
        val name = DETAIL_TITLE_REGEX.find(s)?.groupValues?.get(1)?.let { stripHtml(it) }?.ifBlank { null }
            ?: PAGE_TITLE_REGEX.find(s)?.groupValues?.get(1)?.let { stripHtml(it).split(" - ").firstOrNull() }
            ?: comic.name

        val detailBox = DETAIL_COVER_BOX_REGEX.find(s)?.value.orEmpty()
        val cover = (OG_IMAGE_REGEX.find(s)?.groupValues?.get(1)?.takeIf { isValidCoverUrl(it) }
            ?: IMG_SRC_ANY_REGEX.findAll(detailBox).map { it.groupValues[1] }.firstOrNull { isValidCoverUrl(it) }
            ?: DETAIL_COVER_IMG_REGEX.find(s)?.groupValues?.get(1)?.takeIf { isValidCoverUrl(it) }
            ?: AMP_IMG_ALT_REGEX.findAll(s).map { it.groupValues[1] }.firstOrNull { isValidCoverUrl(it) }
            ?: comic.cover.takeIf { isValidCoverUrl(it) }.orEmpty())
            .let { if (it.isNotBlank()) normalizeImageUrl(it) else "" }

        val author = DETAIL_AUTHOR_REGEX.find(s)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()

        val intro = DETAIL_DESC_REGEX.find(s)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()

        val latest = DETAIL_TAG_REGEX.findAll(s).map { stripHtml(it.groupValues[1]) }.firstOrNull { it.contains("话") || it.contains("更新") }.orEmpty()

        return comic.copy(
            name = name,
            cover = cover,
            author = author.ifBlank { comic.author },
            intro = intro.ifBlank { comic.intro },
            latest = latest.ifBlank { comic.latest },
            detailed = true,
        )
    }

    override fun chapters(comic: Comic): List<ComicChapter> {
        val r = fetch(comic.url)
        if (!r.ok) {
            throw IllegalStateException(Net.friendlyError(IllegalStateException(r.error.ifBlank { "HTTP ${r.code}" })))
        }
        val s = r.body

        // 关键修复：包子漫画页面顶部有「最新章节」区块（以倒序展示最新20余话），下方才是「章节目录」全部章节。
        // 若直接全文扫描并在首部去重，会导致最新几话倒插在列表开头（如 500-490-1-30）。
        // 因此优先从「章节目录」或专属容器开始解析：
        val catalogStart = listOf(
            s.indexOf("id=\"chapter-items\""),
            s.indexOf("章节目录"),
            s.indexOf("全部章节"),
            s.indexOf("id=\"chapters_other_list\""),
        ).filter { it >= 0 }.minOrNull() ?: 0

        val catalogHtml = if (catalogStart > 0) s.substring(catalogStart) else s

        // 包子漫画章节有两种形式：
        // 形式 1: <a href="/user/page_direct?comic_id=...&section_slot=...&chapter_slot=..."><span>第1话</span></a>
        // 形式 2: <a href="/comic/chapter/...">第1话</a>
        var matches = CHAPTER_LINK_REGEX.findAll(catalogHtml).toList()
        if (matches.isEmpty() && catalogStart > 0) {
            matches = CHAPTER_LINK_REGEX.findAll(s).toList()
        }

        val rawList = mutableListOf<ComicChapter>()
        val seen = mutableSetOf<String>()

        for (m in matches) {
            val href = m.groupValues[1]
            val inner = m.groupValues[2]
            var title = stripHtml(inner).trim()
            val cleanHref = href.replace("&amp;", "&")
            val normalizedHref = normalizeChapterPath(cleanHref)
            val absUrl = if (normalizedHref.startsWith("http")) normalizedHref else "$base$normalizedHref"
            if (!seen.add(absUrl)) continue

            if (title.isBlank()) {
                val slot = extractSlot(cleanHref, "chapter_slot")
                title = "第${slot + 1}话"
            }
            rawList.add(
                ComicChapter(
                    name = title,
                    url = absUrl,
                    index = 0,
                    sourceId = id,
                )
            )
        }

        if (rawList.isEmpty()) {
            throw IllegalStateException("包子漫画暂无章节或已下架")
        }

        // 若链接带有 section_slot 和 chapter_slot 参数或 /section_slot.html，按槽位升序做最终排序校准，保证 100% 正序排列
        val hasSlot = rawList.any { it.url.contains("chapter_slot=") || SLOT_PATH_REGEX.containsMatchIn(it.url) }
        val sortedList = if (hasSlot) {
            rawList.sortedWith(compareBy(
                { extractSlot(it.url, "section_slot") },
                { extractSlot(it.url, "chapter_slot") }
            ))
        } else {
            rawList
        }

        return sortedList.mapIndexed { idx, ch -> ch.copy(index = idx) }
    }

    private fun extractSlot(url: String, key: String): Int {
        val slotRe = if (key == "section_slot") SECTION_SLOT_QUERY_REGEX else CHAPTER_SLOT_QUERY_REGEX
        val querySlot = slotRe.find(url)?.groupValues?.get(1)?.toIntOrNull()
        if (querySlot != null) return querySlot
        val pathMatch = SLOT_PATH_REGEX.find(url)
        if (pathMatch != null) {
            return if (key == "section_slot") {
                pathMatch.groupValues[1].toIntOrNull() ?: 0
            } else {
                pathMatch.groupValues[2].toIntOrNull() ?: 0
            }
        }
        return 0
    }

    override fun pages(comic: Comic, chapter: ComicChapter): ComicPages {
        val cleanPath = normalizeChapterPath(chapter.url)
        val comicSlug = CHAPTER_SLUG_REGEX.find(cleanPath)?.groupValues?.get(1)
            ?: COMIC_SLUG_REGEX.find(comic.url)?.groupValues?.get(1).orEmpty()

        val imgs = mutableListOf<String>()

        // 策略 1: 走 Baozi 官方 App bypass 接口（最新章及单话漫画必备，突破防爬与 1x1 假图）
        for (host in appHosts) {
            val appUrl = "https://$host/baozimhapp$cleanPath"
            val r = Net.get(appUrl, referer = "https://app.baozimh.com/", headers = appHeaders, useCache = true, fast = true)
            if (r.ok && !r.body.contains("cf-browser-verification")) {
                val pageImgs = parseAppImages(r.body, comicSlug)
                if (pageImgs.isNotEmpty()) {
                    imgs.addAll(pageImgs)
                    // 检查是否有后续分页（如“点击进入下一页”）
                    var nextHref = extractNextSubpage(r.body)
                    var subLoops = 0
                    while (!nextHref.isNullOrBlank() && subLoops < 15) {
                        subLoops++
                        val nextClean = normalizeChapterPath(nextHref)
                        val nextUrl = "https://$host/baozimhapp$nextClean"
                        val nextResp = Net.get(nextUrl, referer = "https://app.baozimh.com/", headers = appHeaders, useCache = true, fast = true)
                        if (nextResp.ok) {
                            val subImgs = parseAppImages(nextResp.body, comicSlug)
                            if (subImgs.isNotEmpty()) {
                                imgs.addAll(subImgs)
                            }
                            nextHref = extractNextSubpage(nextResp.body)
                        } else {
                            break
                        }
                    }
                    if (imgs.isNotEmpty()) break
                }
            }
        }

        // 策略 2: 降级回退至网页镜像抓取（轮询所有镜像，避免单一镜像被注入防爬假图或 403）
        if (imgs.isEmpty()) {
            val order = listOf(liveBase) + mirrors.filter { it != liveBase }
            for (b in order) {
                val url = "$b$cleanPath"
                val r = Net.get(url, referer = "$b/", useCache = true, fast = true)
                if (r.ok && !r.body.contains("cf-browser-verification") && !r.body.contains("Just a moment...")) {
                    val pageImgs = parseWebImages(r.body, comicSlug)
                    if (pageImgs.isNotEmpty()) {
                        imgs.addAll(pageImgs)
                        liveBase = b
                        var nextHref = extractNextSubpage(r.body)
                        var subLoops = 0
                        while (!nextHref.isNullOrBlank() && subLoops < 15) {
                            subLoops++
                            val nextClean = normalizeChapterPath(nextHref)
                            val nextResp = Net.get("$b$nextClean", referer = "$b/", useCache = true, fast = true)
                            if (nextResp.ok) {
                                val subImgs = parseWebImages(nextResp.body, comicSlug)
                                if (subImgs.isNotEmpty()) {
                                    imgs.addAll(subImgs)
                                }
                                nextHref = extractNextSubpage(nextResp.body)
                            } else {
                                break
                            }
                        }
                        if (imgs.isNotEmpty()) break
                    }
                }
            }
        }

        val cleanImgs = imgs.distinct()
        if (cleanImgs.isEmpty()) {
            throw IllegalStateException("该章节暂无可用图片或已被下架")
        }
        return ComicPages(
            images = cleanImgs,
            headers = headers(),
            referer = "https://www.baozimh.com/",
        )
    }

    private fun parseAppImages(html: String, comicSlug: String): List<String> {
        val list = mutableListOf<String>()
        DATA_SRC_REGEX.findAll(html).forEach { m ->
            val src = m.groupValues[1]
            if (isValidComicImage(src, comicSlug)) {
                list.add(normalizeImageUrl(src))
            }
        }
        if (list.isEmpty()) {
            IMG_SRC_TAG_REGEX.findAll(html).forEach { m ->
                val src = m.groupValues[1]
                if (isValidComicImage(src, comicSlug)) {
                    list.add(normalizeImageUrl(src))
                }
            }
        }
        return list.distinct()
    }

    private fun parseWebImages(html: String, comicSlug: String): List<String> {
        val list = mutableListOf<String>()
        // 1. amp-state json 数据块
        AMP_STATE_REGEX.findAll(html).forEach { m ->
            val jsonStr = m.groupValues[1].trim()
            runCatching {
                val json = JSONObject(jsonStr)
                val url = json.optString("url")
                if (isValidComicImage(url, comicSlug)) {
                    list.add(normalizeImageUrl(url))
                }
            }
        }
        // 2. amp-img 或 img src/data-src
        AMP_OR_IMG_REGEX.findAll(html).forEach { m ->
            val tag = m.value
            if (tag.contains("""width="1"""") && tag.contains("""height="1"""")) return@forEach
            val src = m.groupValues[1]
            if (isValidComicImage(src, comicSlug)) {
                list.add(normalizeImageUrl(src))
            }
        }
        return list.distinct()
    }

    private fun isValidCoverUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val lower = url.lowercase()
        return !lower.contains("logo") &&
            !lower.contains("favicon") &&
            !lower.contains("apple-icon") &&
            !lower.contains("default_cover") &&
            !lower.contains("placeholder")
    }

    internal fun isValidComicImage(src: String, comicSlug: String): Boolean {
        if (src.isBlank()) return false
        val lower = src.lowercase()
        if (lower.contains("favicon") || lower.contains("apple-icon") || lower.contains("logo") ||
            lower.contains("/cover/") || lower.contains("pixel.gif") || lower.contains("loading.gif") ||
            lower.contains("default_cover")
        ) return false

        val isMangaPath = lower.contains("/scomic/") || lower.contains("/comic/") ||
                lower.contains("static-tw.baozimh.com") ||
                lower.contains(".baozicdn.com") || lower.contains(".bzcdn.net")
        if (!isMangaPath) return false

        // 防爬钓鱼假图过滤：包子漫画对被锁章节会注入其它作品的 1.jpg（例如 meishaonianbangjiashijian）
        if (comicSlug.isNotBlank() && lower.contains("meishaonianbangjiashijian") && !comicSlug.contains("meishaonian")) {
            return false
        }
        return true
    }

    internal fun normalizeImageUrl(url: String): String {
        var clean = url.trim().replace("&amp;", "&")
        if (clean.startsWith("//")) clean = "https:$clean"
        clean = BAOZI_DEAD_CDN_REGEX.replaceFirst(clean, "https://static-tw.baozimh.com")
        return clean
    }

    private fun extractNextSubpage(html: String): String? =
        NEXT_SUBPAGE_REGEX.find(html)?.groupValues?.get(1)

    override fun headers(): Map<String, String> = mapOf(
        "User-Agent" to "baozimh_android/1.0.31/gb/adset",
        "Referer" to "https://www.baozimh.com/",
        "app-id" to "cn.sts.xiaoyun.ordermeals",
        "app-version" to "1.0.31",
        "device-code" to "2c712c6ba4e95a9f4157f94e1794a86c",
        "device-id" to "BE2A.250530.026.F3",
    )

    private fun stripHtml(s: String): String =
        s.replace(HTML_TAG_REGEX, "").replace("&nbsp;", " ")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").trim()

    private companion object {
        val COMIC_LINK_REGEX = Regex("""<a[^>]+href="(/comic/[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val H3_TRUNCATE_REGEX = Regex("""<h3[^>]*class="[^"]*text-truncate[^"]*"[^>]*>([\s\S]*?)</h3>""", RegexOption.IGNORE_CASE)
        val ALT_ATTR_REGEX = Regex("""alt="([^"]+)"""", RegexOption.IGNORE_CASE)
        val TITLE_ATTR_REGEX = Regex("""title="([^"]+)"""", RegexOption.IGNORE_CASE)
        val COVER_SRC_REGEX = Regex("""(?:src|data-src)="([^"]+cover[^"]*)"""", RegexOption.IGNORE_CASE)
        val AMP_IMG_SRC_REGEX = Regex("""amp-img[^>]+src="([^"]+)"""", RegexOption.IGNORE_CASE)
        val DETAIL_TITLE_REGEX = Regex("""<h1[^>]*class="[^"]*comics-detail__title[^"]*"[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
        val PAGE_TITLE_REGEX = Regex("""<title>([^<]+)</title>""", RegexOption.IGNORE_CASE)
        val DETAIL_COVER_BOX_REGEX = Regex("""class="[^"]*comics-detail__cover[^"]*"[\s\S]{0,600}""", RegexOption.IGNORE_CASE)
        val OG_IMAGE_REGEX = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val IMG_SRC_ANY_REGEX = Regex("""<(?:amp-img|img)[^>]+(?:src|data-src)="([^"]+)"""", RegexOption.IGNORE_CASE)
        val DETAIL_COVER_IMG_REGEX = Regex("""<(?:amp-img|img)[^>]+class="[^"]*comics-detail__cover[^"]*"[^>]+(?:src|data-src)="([^"]+)"""", RegexOption.IGNORE_CASE)
        val AMP_IMG_ALT_REGEX = Regex("""<amp-img[^>]+src="([^"]+)"[^>]*alt=""", RegexOption.IGNORE_CASE)
        val DETAIL_AUTHOR_REGEX = Regex("""<h2[^>]*class="[^"]*comics-detail__author[^"]*"[^>]*>([\s\S]*?)</h2>""", RegexOption.IGNORE_CASE)
        val DETAIL_DESC_REGEX = Regex("""<p[^>]*class="[^"]*comics-detail__desc[^"]*"[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        val DETAIL_TAG_REGEX = Regex("""<span[^>]*class="[^"]*tag[^"]*"[^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
        val CHAPTER_LINK_REGEX = Regex("""<a[^>]+href="(/user/page_direct\?[^"]+|/comic/chapter/[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val SLOT_PATH_REGEX = Regex("""/(\d+)_(\d+)\.html""")
        val SECTION_SLOT_QUERY_REGEX = Regex("""[?&]section_slot=(\d+)""")
        val CHAPTER_SLOT_QUERY_REGEX = Regex("""[?&]chapter_slot=(\d+)""")
        val CHAPTER_SLUG_REGEX = Regex("""/comic/chapter/([^/]+)/""")
        val COMIC_SLUG_REGEX = Regex("""/comic/([^/?#]+)""")
        val DATA_SRC_REGEX = Regex("""data-src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val IMG_SRC_TAG_REGEX = Regex("""<img[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val AMP_STATE_REGEX = Regex("""<amp-state[^>]*id="chapter[^"]*Src"[^>]*>[\s\S]*?<script[^>]*type="application/json"[^>]*>([\s\S]*?)</script>[\s\S]*?</amp-state>""", RegexOption.IGNORE_CASE)
        val AMP_OR_IMG_REGEX = Regex("""<(?:amp-img|img)[^>]+(?:src|data-src)="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        val NEXT_SUBPAGE_REGEX = Regex("""<a[^>]+href=["']([^"']+)["'][^>]*>(?:[\s\S]*?)(?:点击进入下一页|點擊進入下一頁)""", RegexOption.IGNORE_CASE)
        val BAOZI_DEAD_CDN_REGEX = Regex("""^https?://(?:[^/]+\.)?(?:baozicdn\.com|bzcdn\.net)(?=/|$)""", RegexOption.IGNORE_CASE)
        val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    }
}
