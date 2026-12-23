package com.storm.shijuan.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * 规则解析引擎（移植自原网页版的核心逻辑，改用 Jsoup 实现）
 * 语法：
 *   selector@text / @html / @texts / @own / @任意属性
 *   a || b                左失败用右
 *   selector@text##正则##替换
 *   空规则 = 根元素自身
 */
object Rules {

    internal fun pick(root: Element, selector: String): Element? {
        if (selector.isBlank()) return root
        return runCatching {
            if (root.`is`(selector)) root else root.selectFirst(selector)
        }.getOrNull()
    }

    private fun pickAll(root: Element, selector: String): List<Element> {
        if (selector.isBlank()) return listOf(root)
        return runCatching { root.select(selector).toList() }.getOrDefault(emptyList())
    }

    private val ONCLICK_URL_REGEX = Regex("""(?:location\.href|window\.open)\s*(?:=|\()\s*['"]([^'"]+)['"]""")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val SCHEME_HOST_REGEX = Regex("https?://[^/]+")
    private val DIGITS_REGEX = Regex("\\d+")
    private val DIGITS_4_REGEX = Regex("\\d{4,}")
    private val DIGITS_2_REGEX = Regex("\\d{2,}")
    private val CHAPTER_TITLE_REGEX = Regex("第.{1,8}[章节回]")
    private val AUTHOR_REGEX = Regex("作\\s*者[:：]\\s*([^\\s|/]{1,20})")
    private val BR_TAG_REGEX = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val HSPACE_REGEX = Regex("[ \t]+")
    private val MULTI_NEWLINE_REGEX = Regex("\n{3,}")
    private val regexCache = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    internal fun applyRegex(s: String, spec: String): String {
        if (spec.isBlank()) return s
        var clean = spec.trim()
        if (clean.startsWith("##")) clean = clean.substring(2)
        if (clean.endsWith("##")) clean = clean.substring(0, clean.length - 2)
        val parts = clean.split("##")
        if (parts.isEmpty() || parts[0].isEmpty()) return s
        val pattern = parts[0]
        val replacement = if (parts.size > 1) parts[1] else ""
        return runCatching {
            if (regexCache.size > 128) regexCache.clear()
            val compiled = regexCache.getOrPut(pattern) { Regex(pattern) }
            s.replace(compiled, replacement)
        }.getOrDefault(s)
    }

    private fun readValue(el: Element?, field: String): String {
        if (el == null) return ""
        return when (field) {
            "text" -> el.text().replace(WHITESPACE_REGEX, " ").trim()
            "html" -> el.html()
            "outer" -> el.outerHtml()
            "own" -> {
                val own = el.ownText().trim()
                if (own.isNotEmpty()) own else el.text().trim()
            }
            "texts" -> el.children().joinToString("\n") { it.text().trim() }
                .ifBlank { el.text().trim() }
            else -> el.attr(field).trim()
        }
    }

    /** 按一条规则取值 */
    fun extract(root: Element, rule: String, baseUrl: String = ""): String {
        if (rule.isBlank()) return ""
        for (branch in rule.split("||")) {
            var expr = branch.trim()
            if (expr.isEmpty()) continue

            var regex = ""
            val hashIdx = expr.indexOf("##")
            if (hashIdx >= 0) {
                regex = expr.substring(hashIdx)
                expr = expr.substring(0, hashIdx)
            }

            val at = expr.lastIndexOf('@')
            val selector: String
            val field: String
            if (at >= 0) {
                selector = expr.substring(0, at).trim()
                field = expr.substring(at + 1).trim().ifBlank { "text" }
            } else {
                val low = expr.lowercase()
                if (low in setOf("text", "html", "outer", "own", "texts", "href", "src", "data-src", "content", "title", "alt")) {
                    selector = ""
                    field = low
                } else {
                    selector = expr
                    field = "text"
                }
            }

            val el = pick(root, selector)
            var v = readValue(el, field)
            if (v.isNotEmpty()) {
                if (regex.isNotEmpty()) v = applyRegex(v, regex)
                if (field == "onclick" && (v.contains("location.href", true) || v.contains("window.open", true))) {
                    val m = ONCLICK_URL_REGEX.find(v)
                    if (m != null) v = m.groupValues[1]
                }
                if (field == "href" || field == "src" || field == "data-src" || field == "content" || field == "onclick") {
                    v = absUrl(baseUrl, v)
                }
                if (v.isNotEmpty() && v != baseUrl) return v
            }
        }
        return ""
    }

    /** 按规则取列表 */
    fun extractList(
        root: Element,
        listSel: String,
        fields: Map<String, String>,
        baseUrl: String,
    ): List<Map<String, String>> {
        val items = pickAll(root, listSel)
        val out = ArrayList<Map<String, String>>()
        for (item in items) {
            val row = HashMap<String, String>()
            var any = false
            for ((k, rule) in fields) {
                val v = extract(item, rule, baseUrl)
                if (v.isNotEmpty()) any = true
                row[k] = v
            }
            if (any) out.add(row)
        }
        return out
    }

    /** 只数列表项有多少个 —— 用来区分「站点改版导致取不到字段」和「本来就搜不到」 */
    fun countList(root: Element, listSel: String): Int =
        if (listSel.isBlank()) 0 else runCatching { pickAll(root, listSel).size }.getOrDefault(0)

    fun absUrl(base: String, url: String): String {
        if (url.isBlank()) return ""
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (url.startsWith("//")) return "https:" + url
        if (url.startsWith("data:")) return url
        return runCatching {
            val b = java.net.URI(base)
            b.resolve(url).toString()
        }.getOrDefault(url)
    }

    fun parse(html: String): Document = Jsoup.parse(html)

    // ─────────── 自动识别（不知道站点结构时兜底） ───────────

    private val BOOK_HREF = Regex("/(?:book|novel|read|txt|info|html)?/?\\d+(?:[_-]\\d+)?(?:\\.html?|/)?$|/\\d+[_-]\\d+/?$|/book/\\d+/")

    private fun normPattern(href: String): String =
        href.replace(SCHEME_HOST_REGEX, "").replace(DIGITS_REGEX, "N")

    private fun linkText(a: Element): String =
        (a.attr("title").ifBlank { a.text() }).replace(WHITESPACE_REGEX, " ").trim()

    private val CATEGORY_HREF = Regex(
        "/(?:sort|fenlei|category|cate|type|top|rank|quanben|over|all|history|user|login|register|tags|author)/",
        RegexOption.IGNORE_CASE,
    )

    private val CATEGORY_NAMES = setOf(
        "玄幻小说", "奇幻小说", "武侠小说", "仙侠小说", "修真小说", "都市小说",
        "言情小说", "历史小说", "军事小说", "游戏小说", "竞技小说", "科幻小说",
        "灵异小说", "悬疑小说", "恐怖小说", "同人小说", "耽美小说", "穿越小说",
        "网游小说", "轻小说", "女生小说", "男生小说", "完结小说", "全本小说",
        "连载小说", "其他小说", "全部小说", "小说分类", "排行榜", "排行榜单",
        "总点击榜", "月点击榜", "周点击榜", "最近更新", "首页", "阅读记录",
    )

    internal fun isCategoryOrNav(el: Element, href: String, text: String): Boolean {
        if (text in CATEGORY_NAMES) return true
        val lowerHref = href.lowercase()
        if (CATEGORY_HREF.containsMatchIn(lowerHref)) return true
        if (el.parents().any { it.tagName().lowercase() in setOf("nav", "header", "footer") }) return true
        return false
    }

    fun autoList(doc: Document, baseUrl: String, chapterMode: Boolean = false): List<Book> {
        val groups = LinkedHashMap<String, MutableList<Triple<Element, String, String>>>()

        for (a in doc.select("a[href]")) {
            val href = a.attr("href")
            if (href.isBlank() || href.startsWith("#") || href.startsWith("javascript")) continue
            val text = linkText(a)
            if (text.isEmpty() || text.length > 60) continue
            if (!chapterMode && isCategoryOrNav(a, href, text)) continue
            val looks = if (chapterMode) {
                DIGITS_4_REGEX.containsMatchIn(href) || CHAPTER_TITLE_REGEX.containsMatchIn(text)
            } else {
                BOOK_HREF.containsMatchIn(href) || DIGITS_2_REGEX.containsMatchIn(href)
            }
            if (!looks) continue
            val key = normPattern(href)
            groups.getOrPut(key) { ArrayList() }.add(Triple(a, href, text))
        }

        var best: List<Triple<Element, String, String>> = emptyList()
        for (arr in groups.values) if (arr.size > best.size) best = arr
        if (best.size < 2) return emptyList()

        return best.mapNotNull { (a, href, text) ->
            val abs = absUrl(baseUrl, href)
            var box: Element? = a.parent()
            var i = 0
            while (i < 3 && box != null) {
                if (box.selectFirst("img, .author, [class*=author]") != null) break
                box = box.parent(); i++
            }
            val img = box?.selectFirst("img")
            val cover = img?.let {
                absUrl(baseUrl, it.attr("src").ifBlank { it.attr("data-src") }.ifBlank { it.attr("data-original") })
            } ?: ""
            var author = ""
            if (box != null) {
                val t = box.text().replace(WHITESPACE_REGEX, " ")
                AUTHOR_REGEX.find(t)?.let { author = it.groupValues[1] }
            }
            val intro = box?.selectFirst("p, dd")?.text()?.replace(WHITESPACE_REGEX, " ")?.take(200) ?: ""
            if (text.isEmpty()) null else Book(name = text, cover = cover, url = abs, author = author, intro = intro)
        }
    }

    /** 自动认出正文容器 */
    fun autoContent(doc: Document): String {
        var best: Element? = null
        var bestScore = 0
        for (el in doc.select("div, article, section, td, main")) {
            val text = el.text().replace(WHITESPACE_REGEX, "")
            if (text.length < 200) continue
            val linkLen = el.select("a").sumOf { it.text().length }
            // 链接字占比高的多半是目录/导航
            if (linkLen * 4 > text.length) continue
            val pCount = el.select("p").size
            val brCount = el.select("br").size
            // 同样文字量下取更靠内层的容器（内层 div 少）
            val score = text.length + pCount * 30 + brCount * 10 - el.select("div").size * 8
            if (score > bestScore) { bestScore = score; best = el }
        }
        val b = best ?: return ""
        b.select("script, style, iframe").remove()
        val ps = b.select("p")
        if (ps.size >= 3) return ps.joinToString("") { "<p>${it.html()}</p>" }
        val text = b.html()
        // 没有 <p> 的站，正文是一整段用 <br> 分行的
        return if (BR_TAG_REGEX.containsMatchIn(text)) {
            text.replace(BR_TAG_REGEX, "</p><p>")
                .let { "<p>$it</p>" }
        } else {
            text
        }
    }

    fun cleanText(html: String): String {
        val d = Jsoup.parse("<div>$html</div>")
        return d.text()
            .replace(HSPACE_REGEX, " ")
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }

    private val AD = Regex(
        "(最新网址|本站网址|请记住本站|一秒记住|手机用户请浏览|本章未完|点击下一页|加入书签|" +
            "www\\.[a-z0-9]+\\.(com|net|cc|la|info|org)|m\\.[a-z0-9]+\\.(com|net|cc))",
        RegexOption.IGNORE_CASE
    )

    /** 轻小说与源站已知支持 HTTPS 访问的图片 CDN 域名 */
    val WENKU8_IMG_HOSTS = setOf(
        "img.wenku8.com", "pic.777743.xyz", "image.wenku8.cc",
        "img.wenku8.cc", "pic.wenku8.com", "pic.wenku8.cn", "dl.wenku8.com",
        "rs.sfacg.com", "img.faloo.com"
    )

    /** 升级 Wenku8 图片明文 http 为 https，规避 Android 明文流量限制与 Mixed Content 拦截 */
    fun upgradeWenku8Image(url: String): String {
        val u = url.trim()
        if (!u.startsWith("http://", ignoreCase = true)) return u
        val afterScheme = u.substring(7)
        val host = afterScheme.substringBefore('/').substringBefore(':').lowercase()
        return if (WENKU8_IMG_HOSTS.contains(host)) "https://$afterScheme" else u
    }

    /** 去掉正文里混进来的广告行（含文库首尾 ul#contentdp 等） */
    fun stripAds(html: String): String {
        val d = Jsoup.parse("<div id=\"__wrap\">$html</div>")
        val wrap = d.getElementById("__wrap") ?: return html
        for (el in wrap.select("ul#contentdp, #contentdp, ul.contentdp")) {
            el.remove()
        }
        for (el in wrap.select("p, div, span")) {
            if (el.children().select("p, div").isEmpty()) {
                val t = el.text().trim()
                if (t.isNotEmpty() && t.length < 70 && AD.containsMatchIn(t)) el.remove()
            }
        }
        return wrap.html()
    }

    /** 把正文 HTML 规范成段落文本（保留段落换行与插图） */
    fun htmlToParagraphs(html: String, baseUrl: String = ""): String {
        // 先把文库等源站原生的 <!--image-->url<!--image--> 规范为统一的 <img> 节点
        val normalized = if (html.contains("<!--image-->")) {
            html.replace(Regex("<!--image-->([\\s\\S]*?)<!--image-->")) {
                val imgUrl = upgradeWenku8Image(it.groupValues[1].trim())
                "<img src=\"$imgUrl\" />"
            }
        } else html

        val d = Jsoup.parse("<div id=\"__c\">$normalized</div>")
        val c = d.getElementById("__c") ?: return cleanText(html)
        c.select("script, style, iframe, ul#contentdp, #contentdp, ul.contentdp").remove()

        val sb = StringBuilder()
        val blocks = setOf("p", "div", "br", "h1", "h2", "h3", "li", "tr", "section", "article", "dd")

        fun walk(node: org.jsoup.nodes.Node) {
            when (node) {
                is org.jsoup.nodes.TextNode -> sb.append(node.text())
                is Element -> {
                    val tag = node.tagName().lowercase()
                    if (tag == "img") {
                        val src = node.attr("src").ifBlank {
                            node.attr("data-src").ifBlank { node.attr("data-original") }
                        }.trim()
                        if (src.isNotBlank() && !src.startsWith("data:")) {
                            val fullUrl = if (baseUrl.isNotBlank()) absUrl(baseUrl, src) else src
                            sb.append("\n<!--image-->").append(upgradeWenku8Image(fullUrl)).append("<!--image-->\n")
                        }
                    } else {
                        val isBlock = tag in blocks
                        if (isBlock) sb.append('\n')
                        node.childNodes().forEach { walk(it) }
                        if (isBlock) sb.append('\n')
                    }
                }
            }
        }
        c.childNodes().forEach { walk(it) }

        return sb.toString()
            .replace('\u00A0', ' ')
            .replace("&nbsp;", " ")
            .replace(Regex("[ \\t]{2,}"), " ")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}
