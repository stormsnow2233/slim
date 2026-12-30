package com.storm.shijuan.data.source.novel

import com.storm.shijuan.data.core.DevLog
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.model.Content
import com.storm.shijuan.data.model.Toc
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.storage.NovelContentCache
import com.storm.shijuan.data.storage.SearchCache
import com.storm.shijuan.data.storage.Store
import java.net.URLEncoder
import java.util.concurrent.*


object BookRepo {

    private fun threadFactory(name: String): ThreadFactory {
        val count = java.util.concurrent.atomic.AtomicInteger(1)
        return ThreadFactory { r ->
            Thread(r, "$name-${count.getAndIncrement()}").apply { isDaemon = true }
        }
    }

    // 搜索有界独立线程池：8~16 线程，有界队列 128
    val searchPool = ThreadPoolExecutor(
        8, 16, 60L, TimeUnit.SECONDS,
        LinkedBlockingQueue(128),
        threadFactory("novel-search"),
        ThreadPoolExecutor.CallerRunsPolicy()
    )
    val pool: ThreadPoolExecutor get() = searchPool

    // 正文独立线程池：4~8 线程，有界队列 64
    val contentPool = ThreadPoolExecutor(
        4, 8, 60L, TimeUnit.SECONDS,
        LinkedBlockingQueue(64),
        threadFactory("novel-content"),
        ThreadPoolExecutor.CallerRunsPolicy()
    )

    // 预取独立线程池：2~3 线程，有界队列 32，超载自动丢弃最旧任务
    private val prefetchPool = ThreadPoolExecutor(
        2, 3, 30L, TimeUnit.SECONDS,
        ArrayBlockingQueue(32),
        threadFactory("novel-prefetch"),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private var storeRef: Store? = null

    /** 初始化：关联 Store 并恢复 ActiveBases 与历史健康指标 */
    fun init(store: Store) {
        storeRef = store
        val bases = store.loadActiveBases()
        bases.forEach { (sid, p) ->
            ActiveBases[sid] = p.first
            healthTracker.activeBaseTimes[sid] = p.second
        }
        loadPersistedMetrics(store)
        SourceHealthReporter.setEnabled(store.isHealthReportEnabled)
    }

    private fun enc(s: String, charset: String = "UTF-8"): String =
        runCatching { URLEncoder.encode(s, charset) }.getOrDefault(URLEncoder.encode(s, "UTF-8"))

    private fun fill(tpl: String, key: String, charset: String = "utf-8"): String {
        val encoded = enc(key, if (charset.contains("gb")) "GBK" else "UTF-8")
        val inPath = tpl.startsWith('/') && "{key}" in tpl.substringBefore('?')
        return tpl.replace("{key}", if (inPath) encoded.replace("+", "%20") else encoded)
    }


    private val healthTracker = BookRepoHealth { storeRef }
    val sourceMetrics: ConcurrentHashMap<String, SourceHealthMetrics> get() = healthTracker.sourceMetrics
    private fun persistMetrics() = healthTracker.persistMetrics(storeRef)
    private fun loadPersistedMetrics(store: Store) = healthTracker.loadPersistedMetrics(store)
    fun classifyStatus(ok: Boolean, httpCode: Int, error: String, booksCount: Int): SourceStatus = healthTracker.classifyStatus(ok, httpCode, error, booksCount)
    fun calculateBackoffMs(consecutiveFailures: Int): Long = healthTracker.calculateBackoffMs(consecutiveFailures)
    fun recordSuccess(sourceId: String, res: SourceResult) = healthTracker.recordSuccess(sourceId, res)
    internal fun shouldCooldownFailure(status: SourceStatus, httpCode: Int, msg: String): Boolean = healthTracker.shouldCooldownFailure(status, httpCode, msg)
    fun recordFailure(sourceId: String, status: SourceStatus, httpCode: Int, msg: String) = healthTracker.recordFailure(sourceId, status, httpCode, msg)
    fun recordTocResult(sourceId: String, ok: Boolean, httpCode: Int = 200, error: String = "") = healthTracker.recordTocResult(sourceId, ok, httpCode, error)
    fun recordContentResult(sourceId: String, ok: Boolean, httpCode: Int = 200, error: String = "") = healthTracker.recordContentResult(sourceId, ok, httpCode, error)
    val ActiveBases: ConcurrentHashMap<String, String> get() = healthTracker.ActiveBases
    fun recordActiveBase(sourceId: String, base: String) = healthTracker.recordActiveBase(sourceId, base)
    fun getActiveBase(src: Source): String? = healthTracker.getActiveBase(src)
    fun isBlacklisted(sourceId: String): Boolean = healthTracker.isBlacklisted(sourceId)
    fun remainingCooldownSec(sourceId: String): Long = healthTracker.remainingCooldownSec(sourceId)
    fun markFailed(sourceId: String, durationMs: Long) = healthTracker.markFailed(sourceId, durationMs)
    internal fun clearFailureStateForTest(sourceId: String) = healthTracker.clearFailureStateForTest(sourceId)

    fun resolveBase(src: Source): String {
        when (src.id) {
            // wenku8-proxy 仅反代 /down.php 全本通道，不反代 /novel/.../index.htm 等静态网页；网页直连 src.base
            "esjzone" -> storeRef?.esjProxyUrl()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return getActiveBase(src) ?: src.base
    }

    fun applyProxyBase(src: Source, url: String): String {
        if (url.isBlank()) return url
        if (src.id == "esjzone") {
            val proxy = (storeRef?.esjProxyUrl().orEmpty().ifBlank { src.base }).trim().trimEnd('/')
            if (proxy.isNotBlank()) {
                val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return url
                val host = uri.host?.lowercase().orEmpty()
                if (host.contains("esjzone.")) {
                    val pUri = runCatching { java.net.URI(proxy) }.getOrNull() ?: return url
                    return java.net.URI(pUri.scheme, pUri.authority, uri.rawPath, uri.rawQuery, uri.rawFragment).toString()
                }
            }
        }
        return url
    }

    // ── 任务取消管理 ──
    private val activeSearchFutures = ConcurrentHashMap<Any, MutableList<java.util.concurrent.Future<*>>>()

    fun cancelSearch(tag: Any) {
        val futures = activeSearchFutures.remove(tag)
        futures?.forEach { runCatching { it.cancel(true) } }
        Net.cancelCalls(tag)
    }


    /** 搜索单个书源 —— 依次尝试镜像与备用路径，共享单源 Deadline 预算 */
    fun searchSource(
        src: Source,
        key: String,
        deadlineMs: Long = 0L,
        tag: Any? = null,
    ): SourceResult {
        val t0 = System.currentTimeMillis()
        val cached = SearchCache.get(src.id, key)
        if (cached != null) {
            return cached
        }

        val budgetMs = com.storm.shijuan.data.source.SourcePackBridge.searchTimeoutMs(src) ?: 15_000L
        val effectiveDeadline = if (deadlineMs > 0L) deadlineMs else (t0 + budgetMs)

        com.storm.shijuan.data.source.SourcePackBridge.tryDirectSearch(src, key, storeRef, effectiveDeadline, tag)?.let { res ->
            if (res.ok) recordSuccess(src.id, res) else recordFailure(src.id, res.status, res.httpCode, res.error)
            SearchCache.put(src.id, key, res)
            return res
        }
        val rule = src.search ?: return SourceResult(src.id, src.name, false, error = "该源未配置搜索规则", status = SourceStatus.RULE_INVALID)

        val keyCharset = if (rule.keyCharset.equals("utf-8", true) && src.charset.contains("gb")) "gbk"
        else rule.keyCharset

        var lastErr = "连接不上"
        var lastHttpCode = 0
        val known = getActiveBase(src)
        val customProxyBase = when (src.id) {
            "esjzone" -> storeRef?.esjProxyUrl()?.takeIf { it.isNotBlank() }
            else -> null
        }
        val ordered = if (customProxyBase != null) {
            listOf(customProxyBase) + src.bases.filter { it != customProxyBase }
        } else if (known != null && src.bases.contains(known)) {
            listOf(known) + src.bases.filter { it != known }
        } else src.bases

        for (base in ordered) {
            val now = System.currentTimeMillis()
            if (now >= effectiveDeadline - 800L) {
                lastErr = "搜索超时（已达到单源时间预算）"
                break
            }
            val remainingBudget = effectiveDeadline - now

            val urls = buildList {
                add(fill(rule.url, key, keyCharset))
                rule.extraUrls.forEach { add(fill(it, key, keyCharset)) }
            }
            for (path in urls) {
                val loopNow = System.currentTimeMillis()
                if (loopNow >= effectiveDeadline - 500L) {
                    lastErr = "搜索超时（已达到单源时间预算）"
                    break
                }
                val iterBudget = effectiveDeadline - loopNow
                val full = if (path.startsWith("http")) path else base + path
                val isPost = if (path.contains("so.php")) true else rule.method.equals("POST", true)
                val resp = if (isPost) {
                    val body = HashMap<String, String>()
                    val rawBody = if (rule.body.isNotBlank()) rule.body else "searchtype=articlename&searchkey={key}&charset=gbk"
                    fill(rawBody, key, keyCharset).split("&").forEach {
                        val kv = it.split("=", limit = 2)
                        if (kv.size == 2) body[kv[0]] = kv[1]
                    }
                    if (body.isEmpty()) body["searchkey"] = enc(key, keyCharset)
                    Net.post(full, body, src.charset, base + "/", encoded = true, fast = true, tag = tag, timeoutMs = iterBudget, profile = src.requestProfile)
                } else {
                    Net.get(full, src.charset, base + "/", fast = true, tag = tag, timeoutMs = iterBudget, profile = src.requestProfile)
                }

                if (!resp.ok) {
                    if (com.storm.shijuan.data.source.SourcePackBridge.isEmptySearchResponse(src, resp.code, resp.body)) {
                        recordActiveBase(src.id, base)
                        val res = SourceResult(
                            src.id, src.name, false, emptyList(),
                            "这个站没有这本书", System.currentTimeMillis() - t0,
                            SourceStatus.NORMAL, 200,
                        )
                        return res
                    }
                    if ((src.id == "lnovel" || base.contains("lnovel.")) && resp.code == 404) {
                        recordActiveBase(src.id, base)
                        return SourceResult(
                            src.id, src.name, false, emptyList(),
                            "没搜到这本书", System.currentTimeMillis() - t0,
                            SourceStatus.NORMAL, 404,
                        )
                    }
                    lastErr = resp.error
                    lastHttpCode = resp.code
                    val localHits = com.storm.shijuan.data.source.SourcePackBridge.tryLocalFallbackSearch(src, key)
                    if (localHits.isNotEmpty()) {
                        recordActiveBase(src.id, base)
                        val res = SourceResult(src.id, src.name, true, localHits, "", System.currentTimeMillis() - t0, SourceStatus.NORMAL, 200)
                        recordSuccess(src.id, res)
                        SearchCache.put(src.id, key, res)
                        return res
                    }
                    if (resp.code == 403 || resp.error.contains("Cloudflare") || resp.error.contains("安全质询")) {
                        val st = SourceStatus.ACCESS_RESTRICTED
                        val res = SourceResult(src.id, src.name, false, emptyList(), resp.error, System.currentTimeMillis() - t0, st, resp.code)
                        recordFailure(src.id, st, resp.code, resp.error)
                        return res
                    }
                    continue
                }

                val lowerBody = resp.body.lowercase()
                val lowerVia = resp.via.lowercase()

                if (lowerBody.contains("aliyunwaf") || lowerBody.contains("acw_sc__v2")) {
                    val st = SourceStatus.SITE_ERROR
                    val err = "源站已启用阿里云盾反爬，暂不支持直连搜索"
                    val res = SourceResult(src.id, src.name, false, emptyList(), err, System.currentTimeMillis() - t0, st, 403)
                    recordFailure(src.id, st, 403, err)
                    return res
                }

                if (lowerBody.contains("<h1>welcome</h1>") || lowerBody.contains("just a moment") || lowerBody.contains("cf-browser-verification")) {
                    val st = SourceStatus.ACCESS_RESTRICTED
                    val err = "触发源站浏览器安全验证（Cloudflare/WAF），需在书源管理中网页验证"
                    val res = SourceResult(src.id, src.name, false, emptyList(), err, System.currentTimeMillis() - t0, st, 403)
                    recordFailure(src.id, st, 403, err)
                    return res
                }

                // 登录跳转或未登录提示拦截
                val isLoginRequired = lowerVia.contains("login.php") || (src.id == "wenku8" && (lowerBody.contains("login.php") || lowerBody.contains("您尚未登录") || lowerBody.contains("请先登录")))
                if (isLoginRequired) {
                    val localHits = com.storm.shijuan.data.source.SourcePackBridge.tryLocalFallbackSearch(src, key)
                    if (localHits.isNotEmpty()) {
                        recordActiveBase(src.id, base)
                        val res = SourceResult(src.id, src.name, true, localHits, "", System.currentTimeMillis() - t0, SourceStatus.NORMAL, 200)
                        recordSuccess(src.id, res)
                        SearchCache.put(src.id, key, res)
                        return res
                    }
                    val st = SourceStatus.NEEDS_LOGIN
                    val err = "${src.name}搜索需在网页中登录后使用"
                    val res = SourceResult(src.id, src.name, false, emptyList(), err, System.currentTimeMillis() - t0, st, 401)
                    recordFailure(src.id, st, 401, err)
                    return res
                }

                // 源站搜索频率限制拦截
                if (resp.body.contains("两次搜索的间隔时间") || resp.body.contains("搜索间隔时间不得少于") || resp.body.contains("搜索间隔时间")) {
                    val localHits = com.storm.shijuan.data.source.SourcePackBridge.tryLocalFallbackSearch(src, key)
                    if (localHits.isNotEmpty()) {
                        recordActiveBase(src.id, base)
                        val res = SourceResult(src.id, src.name, true, localHits, "", System.currentTimeMillis() - t0, SourceStatus.NORMAL, 200)
                        recordSuccess(src.id, res)
                        SearchCache.put(src.id, key, res)
                        return res
                    }
                    val st = SourceStatus.ACCESS_RESTRICTED
                    val err = "源站限制两次搜索间隔不得少于 5 秒，请稍后重试"
                    val res = SourceResult(src.id, src.name, false, emptyList(), err, System.currentTimeMillis() - t0, st, 429)
                    recordFailure(src.id, st, 429, err)
                    return res
                }

                if (resp.via.isNotBlank() && resp.via != full) {
                    singleBookFromPage(src, resp, full, key)?.let { one ->
                        recordActiveBase(src.id, base)
                        val res = SourceResult(src.id, src.name, true, listOf(one), "", System.currentTimeMillis() - t0, SourceStatus.NORMAL, 200)
                        recordSuccess(src.id, res)
                        SearchCache.put(src.id, key, res)
                        return res
                    }
                }
                val books = parseSearchPage(src, resp.body, resp.via.ifBlank { full }, rule, key)
                if (books.isNotEmpty()) {
                    recordActiveBase(src.id, base)
                    val res = SourceResult(src.id, src.name, true, books, "", System.currentTimeMillis() - t0, SourceStatus.NORMAL, 200)
                    recordSuccess(src.id, res)
                    SearchCache.put(src.id, key, res)
                    return res
                }
                val rows = Rules.countList(Rules.parse(resp.body).body(), rule.list)
                val noEcho = key.isNotBlank() && !resp.body.contains(key, ignoreCase = true)
                lastErr = when {
                    noEcho -> "站点搜索不可用（返回的是导航/首页，不是结果页）"
                    rows > 0 -> "站点改版，列表 ${rows} 项但取不到书名"
                    looksLikeNoResult(resp.body) -> "这个站没有这本书"
                    else -> "没搜到这本书"
                }
            }
        }
        val localHits = com.storm.shijuan.data.source.SourcePackBridge.tryLocalFallbackSearch(src, key)
        if (localHits.isNotEmpty()) {
            val res = SourceResult(src.id, src.name, true, localHits, "", System.currentTimeMillis() - t0, SourceStatus.NORMAL, 200)
            recordSuccess(src.id, res)
            SearchCache.put(src.id, key, res)
            return res
        }
        val st = classifyStatus(false, lastHttpCode, lastErr, 0)
        val res = SourceResult(src.id, src.name, false, emptyList(), lastErr, System.currentTimeMillis() - t0, st, lastHttpCode)
        recordFailure(src.id, st, lastHttpCode, lastErr)
        return res
    }

    private val TOC_BOOK_ID_REGEX = Regex("/(?:b|Novel|book|info)/(\\d+)")
    private val DIGITS_3PLUS_REGEX = Regex("(\\d{3,})")
    private val FAKE_CAT_URL_REGEX = Regex("/(?:sort|fenlei|category|cate|type|top|rank|quanben|over)/")
    private val WENKU8_BOOK_ID_REGEX = Regex("""/book/(\d+)\.htm""")
    private val WENKU8_BOOK_LINK_REGEX = Regex("""/book/(\d+)\.htm"[^>]*>([^<]{1,60})</a>""")
    private val WHITESPACE_MULTI_REGEX = Regex("\\s+")
    private val WHITESPACE_SINGLE_REGEX = Regex("\\s")
    private val DIGITS_RUN_REGEX = Regex("\\d+")
    private val NEXT_PAGE_URL_REGEX = Regex("[_\\-/]\\d+(_\\d+)?\\.html?$")
    private val BOOK_TITLE_PATTERNS = listOf(
        Regex("^《(.+?)》"),
        Regex("^(.+?)[-_|｜（(]"),
        Regex("^(.+?)最新章节"),
    )
    private val BOOK_GUILLEMET_REGEX = Regex("[《》]")

    /** 把目录页模板里的 {id}/{idk}/{book}/{page} 换成真值 */
    private fun fillTocPage(tpl: String, bookUrl: String): String = fillTocPage(tpl, bookUrl, 1)

    private fun fillTocPage(tpl: String, bookUrl: String, page: Int): String {
        val id = TOC_BOOK_ID_REGEX.find(bookUrl)?.groupValues?.get(1)
            ?: DIGITS_3PLUS_REGEX.find(bookUrl)?.groupValues?.get(1).orEmpty()
        val idk = (id.toLongOrNull()?.let { it / 1000 } ?: 0).toString()
        return tpl.replace("{book}", bookUrl)
            .replace("{id}", id)
            .replace("{idk}", idk)
            .replace("{page}", page.toString())
    }

    /** 页面里明确写了「没有结果」这类话，就说明是站点上没这本书，不是我们解析坏了 */
    private fun looksLikeNoResult(html: String): Boolean {
        if (html.length > 200_000) return false
        val heads = html.substring(0, minOf(html.length, 20_000))
        return listOf(
            "没有找到", "未找到", "无搜索结果", "没有搜索结果", "暂无结果", "抱歉",
            "没有相关", "找不到相关", "no result", "0 条结果", "0条结果",
        ).any { heads.contains(it, ignoreCase = true) }
    }

    /** 过滤误将站点登录/注册/找回密码/分类分区导航链接当成书籍的假条目 */
    fun isFakeBook(name: String, url: String): Boolean {
        val lowerUrl = url.lowercase()
        if (lowerUrl.contains("login") || lowerUrl.contains("register") || lowerUrl.contains("getpass")) return true
        if (FAKE_CAT_URL_REGEX.containsMatchIn(lowerUrl)) return true
        val blockedNames = listOf(
            "新用户注册", "用户登录", "注册新用户", "取回密码", "忘记密码", "退出登录",
            "玄幻小说", "奇幻小说", "武侠小说", "仙侠小说", "修真小说", "都市小说",
            "言情小说", "历史小说", "军事小说", "游戏小说", "竞技小说", "科幻小说",
            "灵异小说", "悬疑小说", "恐怖小说", "同人小说", "耽美小说", "穿越小说",
            "网游小说", "女生小说", "男生小说", "完结小说", "全本小说", "连载小说",
            "其他小说", "全部小说", "小说分类", "排行榜单", "总点击榜", "月点击榜", "周点击榜", "最近更新",
        )
        return blockedNames.any { name.equals(it, ignoreCase = true) || (it.length >= 4 && name.equals(it, ignoreCase = true)) }
            || listOf("新用户注册", "用户登录", "注册新用户", "取回密码", "忘记密码", "退出登录").any { name.contains(it) }
    }

    internal fun normalizeCover(src: Source, cover: String, bookUrl: String): String {
        var c = Rules.upgradeWenku8Image(cover.trim())
        // 清理部分源站 HTML 拼错的双协议封面（如 https://www.wuquge.comhttps://wfqqreader-...）
        val nestedProto = maxOf(c.lastIndexOf("https://"), c.lastIndexOf("http://"))
        if (nestedProto > 0) {
            c = c.substring(nestedProto)
        }
        if (c.isBlank()) {
            val fb = com.storm.shijuan.data.source.SourcePackBridge.fallbackCover(src, bookUrl)
            if (fb.isNotBlank()) return fb
        }
        if (src.id == "wenku8" || c.contains("wenku8") || c.contains("777743")) {
            if (c.isBlank() && bookUrl.isNotBlank()) {
                val aid = WENKU8_BOOK_ID_REGEX.find(bookUrl)?.groupValues?.get(1)
                if (aid != null) {
                    val gid = (aid.toLongOrNull() ?: 0L) / 1000L
                    c = "https://img.wenku8.com/image/$gid/$aid/${aid}s.jpg"
                }
            }
        }
        if (c.isNotBlank() && !c.startsWith("http://") && !c.startsWith("https://") && !c.startsWith("file://") && !c.startsWith("content://")) {
            val root = bookUrl.ifBlank { src.base }
            if (root.isNotBlank()) {
                c = Rules.absUrl(root, c)
            }
        }
        return c
    }

    private fun parseSearchPage(src: Source, html: String, pageUrl: String, rule: SearchRule, key: String = ""): List<Book> {
        val doc = Rules.parse(html)
        var rows: List<Map<String, String>> = emptyList()
        if (rule.list.isNotBlank() && rule.fields.isNotEmpty()) {
            rows = Rules.extractList(doc.body(), rule.list, rule.fields, pageUrl)
        }
        var books = rows.mapNotNull { row ->
            val name = row["name"].orEmpty().trim()
            val rawUrl = row["bookUrl"].orEmpty().trim()
            val url = applyProxyBase(src, rawUrl)
            if (name.isEmpty() || url.isEmpty() || isFakeBook(name, url)) null
            else Book(
                name = name,
                author = row["author"].orEmpty().trim(),
                cover = normalizeCover(src, row["cover"].orEmpty().trim(), url),
                intro = row["intro"].orEmpty().trim(),
                latest = row["latest"].orEmpty().trim(),
                url = url,
                sourceId = src.id,
                sourceName = src.name,
                kind = row["kind"].orEmpty(),
                wordCount = row["wordCount"].orEmpty(),
            )
        }
        // Wenku8 专用正则兜底（参考 wenku8_client.py）
        if (books.isEmpty() && src.id == "wenku8") {
            val base = if (pageUrl.startsWith("http")) pageUrl.substringBefore("/modules").substringBefore("/book") else src.base
            val hits = WENKU8_BOOK_LINK_REGEX.findAll(html)
            val seen = mutableSetOf<String>()
            val blockedTexts = listOf("我要阅读", "立即阅读", "点击阅读", "加入书架", "放入书架", "推荐", "投推荐票", "小说目录", "最新章节")
            val fallbackBooks = mutableListOf<Book>()
            for (m in hits) {
                val aid = m.groupValues[1]
                val title = m.groupValues[2].trim()
                if (aid.isEmpty() || title.isEmpty() || blockedTexts.any { title.contains(it) } || isFakeBook(title, "/book/$aid.htm") || !seen.add(aid)) continue
                val aidLong = aid.toLongOrNull() ?: 0L
                val gid = aidLong / 1000L
                val coverUrl = "https://img.wenku8.com/image/$gid/$aid/${aid}s.jpg"
                val bookUrl = if (base.isNotBlank()) "${base.trimEnd('/')}/book/$aid.htm" else "https://www.wenku8.cc/book/$aid.htm"
                fallbackBooks.add(
                    Book(
                        name = title,
                        author = "",
                        cover = coverUrl,
                        intro = "",
                        latest = "",
                        url = bookUrl,
                        sourceId = src.id,
                        sourceName = src.name,
                    )
                )
            }
            if (fallbackBooks.isNotEmpty()) {
                books = fallbackBooks
            }
        }
        // auto 兜底最容易翻车：站点没有搜索结果时，页面上的导航/推荐位也会被当成「书籍列表」，
        // 于是列表里全是书名不对、点进去是伪目录的条目。要求页面里真出现了搜索词才采纳。
        val echoKey = key.isBlank() || html.contains(key, ignoreCase = true)
        if (books.isEmpty() && rule.auto && echoKey) {
            books = Rules.autoList(doc, pageUrl)
                .filterNot { isFakeBook(it.name, it.url) }
                .map {
                    it.copy(sourceId = src.id, sourceName = src.name)
                }
        }
        return books.take(60)
    }

    /** 一次 meta 取值：property 和 name 两种写法都认 */
    private fun metaText(doc: org.jsoup.nodes.Document, key: String): String {
        val el = doc.selectFirst("meta[property=\"$key\"]") ?: doc.selectFirst("meta[name=\"$key\"]")
            ?: return ""
        return el.attr("content").replace(WHITESPACE_MULTI_REGEX, " ").trim()
    }

    /** 一眼像「书页」：og:type=book，或者标题里写着「最新章节 / 全文阅读」（速读谷的书页标题就是这样） */
    private fun looksLikeBookPage(doc: org.jsoup.nodes.Document): Boolean {
        if (metaText(doc, "og:type").equals("book", true)) return true
        val title = runCatching { doc.title() }.getOrDefault("")
        return title.contains("最新章节") || title.contains("全文阅读") || title.contains("无弹窗")
    }

    /**
     * 有的站拿搜索词一查就直接 302 到书页（速读谷就是这样：搜「凡人修仙传」直接落到 /191/）。
     * 这时把落地的书页本身当成「唯一一条结果」，比丢一句「没搜到这本书」有用得多。
     */
    private fun singleBookFromPage(src: Source, resp: Net.Resp, requestUrl: String, key: String): Book? {
        val landed = resp.via.ifBlank { requestUrl }
        if (landed == requestUrl || landed == src.base || landed == src.base + "/") return null
        val doc = runCatching { Rules.parse(resp.body) }.getOrNull() ?: return null
        if (!looksLikeBookPage(doc)) return null
        val pageText = runCatching { doc.body()?.text().orEmpty() }.getOrDefault("")
        if (key.isNotBlank() && !pageText.contains(key)) return null
        // og:title 常见形态：《书名》作者著-站名；标题常见形态：书名-站名-作者小说-最新章节…
        val raw = metaText(doc, "og:novel:book_name")
            .ifBlank { metaText(doc, "og:title") }
            .ifBlank { metaText(doc, "title") }
            .ifBlank { runCatching { doc.selectFirst("h1 a")?.text().orEmpty() }.getOrDefault("") }
            .ifBlank { runCatching { doc.selectFirst("h1")?.text().orEmpty() }.getOrDefault("") }
            .ifBlank { runCatching { doc.title() }.getOrDefault("") }
        val name = (BOOK_TITLE_PATTERNS
            .firstNotNullOfOrNull { p -> p.find(raw)?.groupValues?.get(1)?.trim()?.takeIf { it.length >= 2 } }
            ?: raw).replace(BOOK_GUILLEMET_REGEX, "").trim()
        if (name.isBlank() || isFakeBook(name, landed)) return null
        return Book(
            name = name,
            author = metaText(doc, "og:novel:author").ifBlank { metaText(doc, "author") },
            cover = normalizeCover(src, metaText(doc, "og:image"), landed),
            intro = metaText(doc, "og:description").ifBlank { metaText(doc, "description") }.take(400),
            url = landed,
            sourceId = src.id,
            sourceName = src.name,
        )
    }

    /** 详情页：补作者/封面/简介（失败不致命） */
    fun getDetail(src: Source, book: Book): Book {
        var curBook = book
        com.storm.shijuan.data.source.SourcePackBridge.tryCustomDetail(src, curBook, storeRef)?.let { res ->
            curBook = res.book
            if (res.terminal) return curBook
        }
        val base = ActiveBases[src.id] ?: src.base
        val resp = Net.get(curBook.url, src.charset, base + "/", useCache = true)
        if (!resp.ok) return curBook
        val doc = Rules.parse(resp.body)
        val d = src.detail
        var name = curBook.name
        var author = curBook.author
        var cover = normalizeCover(src, curBook.cover, curBook.url)
        var intro = curBook.intro
        if (d != null) {
            val root = doc
            if (d.name.isNotBlank()) Rules.extract(root, d.name, book.url).ifBlank { null }?.let { name = it }
            if (d.author.isNotBlank()) Rules.extract(root, d.author, book.url).ifBlank { null }?.let { author = it }
            if (d.cover.isNotBlank()) Rules.extract(root, d.cover, book.url).ifBlank { null }?.let { cover = normalizeCover(src, it, book.url) }
            if (d.intro.isNotBlank()) Rules.extract(root, d.intro, book.url).ifBlank { null }?.let { intro = it }
        }
        if (author.isBlank()) {
            doc.selectFirst("meta[name=author]")?.attr("content")?.ifBlank { null }?.let { author = it }
        }
        if (intro.isBlank()) {
            doc.selectFirst("meta[name=description]")?.attr("content")?.ifBlank { null }?.let { intro = it }
        }
        // 通用兜底：og 标签
        if (cover.isBlank()) {
            doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { cover = normalizeCover(src, it, book.url) }
        }
        return book.copy(name = name, author = author, cover = cover, intro = intro)
    }

    /**
     * 详情 + 目录一次拿全。
     * 两者并行解析，若首选域名失败则尝试镜像。
     */
    fun getDetailAndToc(src: Source, book: Book): Pair<Book, Result<Toc>> {
        val detRef = java.util.concurrent.atomic.AtomicReference(book)
        val tocRef = java.util.concurrent.atomic.AtomicReference<Result<Toc>>(
            Result.failure(Exception("未执行"))
        )
        val a = Thread { detRef.set(runCatching { getDetail(src, book) }.getOrDefault(book)) }
        val b = Thread { tocRef.set(runCatching { getToc(src, book) }.getOrElse { Result.failure(it) }) }
        a.isDaemon = true; b.isDaemon = true
        a.start(); b.start()
        // 共享总预算：不能对两个并行任务分别 join 35s（最坏会拖到 70s）。
        // 超时后中断尚未完成的任务，避免详情/目录继续占用调用线程。
        val budgetNs = if (src.id == "wenku8") 120_000_000_000L else 35_000_000_000L
        val deadline = System.nanoTime() + budgetNs
        fun awaitUntilDone(t: Thread) {
            val remaining = deadline - System.nanoTime()
            if (remaining > 0L) runCatching { t.join((remaining + 999_999L) / 1_000_000L) }
        }
        awaitUntilDone(a)
        awaitUntilDone(b)
        if (a.isAlive) a.interrupt()
        if (b.isAlive) b.interrupt()
        return detRef.get() to tocRef.get()
    }

    /** 后台预取指定章节正文（翻页时直接命中缓存） */
    fun prefetchChapter(src: Source, chapter: Chapter, store: Store) {
        if (NovelContentCache.get(src.id, chapter.url) != null || store.loadContent(chapter.url, src.id) != null) return
        runCatching {
            prefetchPool.execute {
                runCatching { getChapter(src, chapter) }
            }
        }
    }

    /** 从一张页面上按规则 / 兜底认出章节列表 */
    internal fun resolveTocLink(doc: org.jsoup.nodes.Document, pageUrl: String, t: TocRule?): String? {
        val linkSel = t?.link?.ifBlank { "a:contains(小说目录), a:contains(完整目录), a:contains(章节目录)" }
            ?: "a:contains(小说目录), a:contains(完整目录), a:contains(章节目录)"
        val linkTarget = if (linkSel.contains("@")) {
            Rules.extract(doc, linkSel, pageUrl).ifBlank { null }
        } else {
            doc.selectFirst(linkSel)?.let { it.attr("href").ifBlank { it.attr("data-href") } }
        }
        if (linkTarget.isNullOrBlank()) return null
        val absLink = Rules.absUrl(pageUrl, linkTarget)
        return absLink.takeIf { it.isNotBlank() && it != pageUrl }
    }

    internal fun parseTocList(
        doc: org.jsoup.nodes.Document,
        pageUrl: String,
        t: TocRule?,
        allowFallback: Boolean = true,
    ): List<Chapter> {
        var list: List<Chapter> = emptyList()
        val skipVol = t?.skipVolume?.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }

        /** 这个章节属于哪一卷：往上找几层，向前查找卷标题（SF 是 div.mulu，Wenku8 是 table.css 中的 td.vcss） */
        fun volumeOf(el: org.jsoup.nodes.Element): String {
            val sel = t?.volume.orEmpty()
            if (sel.isBlank()) return ""
            var n: org.jsoup.nodes.Element? = el
            var depth = 0
            while (n != null && depth++ < 6) {
                var prev = n.previousElementSibling()
                while (prev != null) {
                    if (runCatching { prev.`is`(sel) }.getOrDefault(false)) {
                        return prev.text().replace(WHITESPACE_MULTI_REGEX, " ").trim()
                    }
                    val found = runCatching { prev.selectFirst(sel) }.getOrNull()
                    if (found != null) {
                        return found.text().replace(WHITESPACE_MULTI_REGEX, " ").trim()
                    }
                    prev = prev.previousElementSibling()
                }
                n = n.parent()
            }
            return ""
        }

        if (t != null && t.list.isNotBlank()) {
            for (branch in t.list.split("||")) {
                val sel = branch.trim()
                if (sel.isEmpty()) continue
                val elements = runCatching { doc.select(sel) }.getOrDefault(emptyList())
                if (elements.isEmpty()) continue
                val parsed = elements.mapIndexedNotNull { idx, el ->
                    val vol = volumeOf(el)
                    // 整卷都是插图/人设的话（SF 每本书几乎都有），这一卷的章节一个都不要
                    if (skipVol != null && skipVol.containsMatchIn(vol)) return@mapIndexedNotNull null
                    val target = if (el.tagName().equals("a", true)) el else el.selectFirst("a") ?: el
                    val name = when {
                        t.name.isBlank() || t.name == "@text" || t.name == "text" ->
                            target.text().replace(WHITESPACE_MULTI_REGEX, " ").trim()
                        else -> Rules.extract(el, t.name, pageUrl).ifBlank {
                            target.text().replace(WHITESPACE_MULTI_REGEX, " ").trim()
                        }
                    }
                    val url = when {
                        t.url.isBlank() || t.url == "@href" || t.url == "href" -> {
                            val href = target.attr("href").ifBlank { target.attr("data-href") }.trim()
                            Rules.absUrl(pageUrl, href)
                        }
                        else -> Rules.extract(el, t.url, pageUrl).ifBlank {
                            val href = target.attr("href").ifBlank { target.attr("data-href") }.trim()
                            Rules.absUrl(pageUrl, href)
                        }
                    }
                    if (name.isEmpty() || url.isEmpty() || url == pageUrl) null else Chapter(name, url, idx, vol)
                }
                if (parsed.size >= 2) {
                    list = parsed
                    break
                }
            }
        }
        if (allowFallback) {
            if (list.size < 2) {
                val guess = guessToc(doc, pageUrl)
                if (guess.size >= 2) list = guess
            }
            if (list.size < 2) {
                val auto = Rules.autoList(doc, pageUrl, chapterMode = true)
                if (auto.size >= 2) list = auto.mapIndexed { i, b -> Chapter(b.name, b.url, i) }
            }
        }
        // 去重 + 去导航 + 去读不了的章节（插图页/人设页这类只有图片的章节，规则里用 skip 指定）
        val nav = setOf("上一页", "下一页", "首页", "尾页", "目录", "返回", "加入书签", "上一章", "下一章")
        val skip = t?.skip?.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }
        val seen = HashSet<String>()
        var idx = 0
        val filtered = list.mapNotNull { c ->
            if (c.name in nav) return@mapNotNull null
            if (!seen.add(c.url)) return@mapNotNull null
            if (skip != null && skip.containsMatchIn(c.name)) return@mapNotNull null
            c.copy(index = idx++)
        }
        return if (filtered.isEmpty() && list.isNotEmpty()) {
            var rawIdx = 0
            val rawSeen = HashSet<String>()
            list.mapNotNull { c ->
                if (c.name in nav || !rawSeen.add(c.url)) null else c.copy(index = rawIdx++)
            }
        } else filtered
    }

    /** 目录（支持单页抓取与基于 nextPage / page 模板的真实多页分页拉取） */
    fun getToc(src: Source, book: Book): Result<Toc> {
        if (src.id == "local") return Result.success(Toc(chapters = emptyList()))
        com.storm.shijuan.data.source.SourcePackBridge.tryCustomToc(src, book, storeRef)?.let { res ->
            recordTocResult(src.id, res.isSuccess, error = res.exceptionOrNull()?.message.orEmpty())
            return res
        }
        val base = resolveBase(src)
        val targetBookUrl = applyProxyBase(src, book.url)
        val t = src.toc
        // 有的站书页和目录页是分开的两页（SF 手机站就是），规则里可以单独给目录页模板
        val tocTpl = t?.page.orEmpty()
        val tocUrl = if (tocTpl.isBlank()) targetBookUrl
        else Rules.absUrl(base + "/", fillTocPage(tocTpl, targetBookUrl, page = 1))
        var resp = Net.get(tocUrl, src.charset, base + "/", useCache = true)
        DevLog.d("Toc", "[${src.id}] book=${book.url} -> tocUrl=$tocUrl ok=${resp.ok} code=${resp.code} len=${resp.body.length} err=${resp.error}")
        // 目录页偶发挂了（限流/换版），回书页再试一次，别直接判死
        if (!resp.ok && tocUrl != targetBookUrl) {
            val alt = Net.get(targetBookUrl, src.charset, base + "/", useCache = true)
            if (alt.ok) resp = alt
        }
        // HTTP 200 但返回错误/验证空壳时也必须切镜像。
        if ((!resp.ok || isSoftError(resp.body)) && src.mirrors.isNotEmpty()) {
            val curUri = runCatching { java.net.URI(tocUrl) }.getOrNull()
            if (curUri != null) {
                for (mirror in src.mirrors) {
                    val mirrorUri = runCatching { java.net.URI(mirror) }.getOrNull() ?: continue
                    val altUrl = java.net.URI(mirrorUri.scheme, mirrorUri.authority, curUri.path, curUri.query, curUri.fragment).toString()
                    val r2 = Net.get(altUrl, src.charset, "$mirror/", useCache = true)
                    if (r2.ok && !isSoftError(r2.body)) {
                        resp = r2
                        recordActiveBase(src.id, mirror)
                        break
                    }
                }
            }
        }
        if (!resp.ok) {
            com.storm.shijuan.data.source.SourcePackBridge.tryFallbackToc(src, book)?.let { fb ->
                if (fb.isSuccess && fb.getOrNull()?.chapters?.isNotEmpty() == true) {
                    recordTocResult(src.id, ok = true)
                    return fb
                }
            }
            recordTocResult(src.id, ok = false, error = resp.error)
            return Result.failure(Exception(resp.error))
        }
        var doc = Rules.parse(resp.body)
        var pageUrl = resp.via.ifBlank { tocUrl }
        // 先只用显式 toc.list 规则解析；若显式规则不足 2 章且页面存在「小说目录」等跳转链接，
        // 优先跟随目录链接再兜底，避免 guessToc 在详情页把「推一下! / 加入书架」等按钮误抓成章节。
        var list = parseTocList(doc, pageUrl, t, allowFallback = false)
        DevLog.d("Toc", "[${src.id}] explicit parseTocList size=${list.size} via=$pageUrl")

        // 若当前页尚未解析出目录（如搜索结果直接落到详情页），尝试按 link 规则或「小说目录」链接跳转真实章节页
        if (list.size < 2 || !tocLooksReal(book.url, list)) {
            val absLink = resolveTocLink(doc, pageUrl, t)
            if (absLink != null) {
                val rLink = Net.get(absLink, src.charset, base + "/", useCache = true)
                if (rLink.ok) {
                    val dLink = Rules.parse(rLink.body)
                    val pLink = rLink.via.ifBlank { absLink }
                    val lLink = parseTocList(dLink, pLink, t, allowFallback = true)
                    if (lLink.size >= 2 && tocLooksReal(book.url, lLink)) {
                        doc = dLink; pageUrl = pLink; list = lLink
                    }
                }
            }
        }

        if (list.size < 2 || !tocLooksReal(book.url, list)) {
            val fallbackList = parseTocList(doc, pageUrl, t, allowFallback = true)
            if (fallbackList.size > list.size) {
                list = fallbackList
            }
        }
        DevLog.d("Toc", "[${src.id}] parseTocList size=${list.size} via=$pageUrl")

        // 目录页认不出来（页面换版 / 认成推荐书单），换书页再认一遍
        if ((list.size < 2 || !tocLooksReal(book.url, list)) && pageUrl != book.url) {
            val r2 = Net.get(book.url, src.charset, base + "/", useCache = true)
            if (r2.ok) {
                val d2 = Rules.parse(r2.body)
                val p2 = r2.via.ifBlank { book.url }
                val l2 = parseTocList(d2, p2, t)
                if (l2.size > list.size && tocLooksReal(book.url, l2)) {
                    doc = d2; pageUrl = p2; list = l2
                }
            }
        }
        if (list.isEmpty()) {
            if (src.id == "sfacg") {
                recordTocResult(src.id, ok = false, error = "该书在SF手机站已清空章节或暂未收录")
                return Result.failure(Exception("该书在SF手机站暂未开放或已清空章节，建议换源阅读同名书"))
            }
            if (isTakenDownPage(doc, "")) {
                com.storm.shijuan.data.source.SourcePackBridge.tryFallbackToc(src, book)?.let { fb ->
                    if (fb.isSuccess && fb.getOrNull()?.chapters?.isNotEmpty() == true) {
                        recordTocResult(src.id, ok = true)
                        return fb
                    }
                }
                recordTocResult(src.id, ok = false, error = "书籍已下架")
                return Result.failure(Exception("该书已下架（源站因版权或作者要求已停止提供在线阅读）"))
            }
            val textLen = runCatching {
                doc.body()?.text()?.replace(WHITESPACE_SINGLE_REGEX, "")?.length ?: 0
            }.getOrDefault(0)
            val scripts = runCatching { doc.select("script").size }.getOrDefault(0)
            if (textLen < 400 && scripts >= 3) {
                recordTocResult(src.id, ok = false, error = "目录靠 JS 渲染")
                return Result.failure(Exception("这站的目录靠 JS 渲染，App 抓静态页面拿不到（起点这类站点都这样），换别的源搜同名书吧"))
            }
            recordTocResult(src.id, ok = false, error = "没认出章节目录")
            return Result.failure(Exception("没认出章节目录，可能这站改版了"))
        }

        if (!tocLooksReal(book.url, list)) {
            recordTocResult(src.id, ok = false, error = "抓到的是书籍列表而非目录")
            return Result.failure(Exception("这页上认不出章节目录（抓到的是书籍列表），可能这站改版了"))
        }

        // ── 多页目录分页自动提取（支持 nextPage 选择器与 {page} 模板，最多抓取 maxPages 页，保留原始顺序并防环去重） ──
        if (t != null && (t.nextPage.isNotBlank() || (t.page.contains("{page}") && t.maxPages > 1))) {
            val allChapters = ArrayList<Chapter>()
            val seenChapterUrls = HashSet<String>()
            val seenPageUrls = HashSet<String>()
            seenPageUrls.add(pageUrl)

            fun appendNewChapters(chs: List<Chapter>): Int {
                var count = 0
                for (ch in chs) {
                    if (ch.url.isNotBlank() && seenChapterUrls.add(ch.url)) {
                        allChapters.add(ch)
                        count++
                    }
                }
                return count
            }

            appendNewChapters(list)

            var curDoc = doc
            var curPageUrl = pageUrl
            var pageCount = 1
            val maxPages = t.maxPages.coerceIn(1, 100)

            while (pageCount < maxPages) {
                val nextPageSelector = t.nextPage.trim()
                val nextPageTarget = if (nextPageSelector.isNotBlank()) {
                    if (nextPageSelector.contains("@")) Rules.extract(curDoc, nextPageSelector, curPageUrl).ifBlank { null }
                    else curDoc.selectFirst(nextPageSelector)?.let { it.attr("href").ifBlank { it.attr("data-href") } }
                } else if (t.page.contains("{page}")) {
                    Rules.absUrl(base + "/", fillTocPage(t.page, book.url, page = pageCount + 1))
                } else null

                if (nextPageTarget.isNullOrBlank()) break

                val absNextUrl = Rules.absUrl(curPageUrl, nextPageTarget)
                if (absNextUrl.isBlank() || !seenPageUrls.add(absNextUrl)) {
                    // 已访问过或无效目标，立即停止，防止死循环
                    break
                }

                val nextResp = Net.get(absNextUrl, src.charset, base + "/", useCache = true)
                if (!nextResp.ok) break

                curDoc = Rules.parse(nextResp.body)
                curPageUrl = nextResp.via.ifBlank { absNextUrl }
                val nextList = parseTocList(curDoc, curPageUrl, t)
                val added = appendNewChapters(nextList)
                if (added == 0) {
                    // 连续没有新增章节时提前停止
                    break
                }
                pageCount++
            }
            if (allChapters.size >= list.size) {
                list = allChapters.mapIndexed { idx, ch -> ch.copy(index = idx) }
            }
        }

        val tocUrlReal = pageUrl

        var cover = book.cover
        var intro = book.intro
        var author = book.author
        val detailDoc = if (tocUrlReal == book.url) doc else {
            val r = Net.get(book.url, src.charset, base + "/", useCache = true)
            if (r.ok) Rules.parse(r.body) else doc
        }
        detailDoc.selectFirst("meta[property=og:image]")?.attr("content")?.let {
            if (cover.isBlank()) cover = Rules.absUrl(book.url, it)
        }
        src.detail?.let { d ->
            if (d.cover.isNotBlank() && cover.isBlank())
                Rules.extract(detailDoc, d.cover, book.url).ifBlank { null }?.let { cover = normalizeCover(src, it, book.url) }
            if (d.intro.isNotBlank() && intro.isBlank())
                Rules.extract(detailDoc, d.intro, book.url).ifBlank { null }?.let { intro = it }
            if (d.author.isNotBlank() && author.isBlank())
                Rules.extract(detailDoc, d.author, book.url).ifBlank { null }?.let { author = it }
        }
        if (author.isBlank()) {
            detailDoc.selectFirst("meta[name=author]")?.attr("content")?.ifBlank { null }?.let { author = it }
        }
        cover = normalizeCover(src, cover, book.url)
        val mappedList = list.map { ch ->
            val u = applyProxyBase(src, ch.url)
            if (u != ch.url) ch.copy(url = u) else ch
        }
        recordTocResult(src.id, ok = true)
        return Result.success(Toc(mappedList, cover, intro, author))
    }


    fun isTranscodeOrPiracyError(text: String): Boolean = BookRepoTocUtils.isTranscodeOrPiracyError(text)
    fun isSoftError(body: String): Boolean = BookRepoTocUtils.isSoftError(body)

    fun getChapter(src: Source, chapter: Chapter, totalTimeoutMs: Long = 35_000L, tag: Any? = null): Result<Content> {
        val deadlineNs = if (totalTimeoutMs > 0L) System.nanoTime() + totalTimeoutMs * 1_000_000L else Long.MAX_VALUE
        fun remainingTimeoutMs(): Long = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
        if (src.id == "local") {
            val file = java.io.File(chapter.url.removePrefix("file://"))
            if (file.exists()) {
                val text = file.readText()
                NovelContentCache.put("local", chapter.url, text)
                return Result.success(Content(chapter.name, text, text))
            }
        }
        // 1. 优先命中正文两级缓存（L1 内存 / L2 磁盘）
        val cached = NovelContentCache.get(src.id, chapter.url)
        if (cached != null) {
            DevLog.d("Chapter", "[${src.id}] 命中缓存 ${chapter.name} len=${cached.length}")
            return Result.success(Content(chapter.name, cached, cached))
        }
        DevLog.d("Chapter", "[${src.id}] 请求正文 ${chapter.name} url=${chapter.url}")

        // 1.1 私有书源直连通道（含中继/签名网关/整本解包等）
        com.storm.shijuan.data.source.SourcePackBridge.tryCustomChapter(src, chapter, storeRef, tag, remainingTimeoutMs())?.let { result ->
            result.onSuccess { NovelContentCache.put(src.id, chapter.url, it.text) }
            val err = result.exceptionOrNull()
            if (result.isSuccess) {
                recordContentResult(src.id, true, 200)
            } else if (err !is com.storm.shijuan.data.source.SourcePaywallException) {
                recordContentResult(src.id, false, error = err?.message.orEmpty())
            }
            return result
        }

        // 2. 模式检查：若配置为 WEBVIEW 渲染模式，提示在阅读器中触发网页渲染
        if (src.renderMode.equals("WEBVIEW", ignoreCase = true)) {
            val msg = "当前书源已配置为 WebView 渲染模式，请在阅读器中触发网页渲染"
            recordContentResult(src.id, ok = false, error = msg)
            return Result.failure(Exception(msg))
        }

        val base = resolveBase(src)
        val targetChapterUrl = applyProxyBase(src, chapter.url)
        val isSlow = src.id == "sfacg" || targetChapterUrl.contains("sfacg.com")
        var resp = Net.get(targetChapterUrl, src.charset, base + "/", slow = isSlow, tag = tag, timeoutMs = remainingTimeoutMs(), profile = src.requestProfile)
        if (!resp.ok || isSoftError(resp.body)) {
            // 正文拿失败、或拿到软错误页 → 隔 450ms 重试一次（SF 等源站偶发错误页/排队抖动，重试大多能成功）
            runCatching { Thread.sleep(450) }
            val retry = Net.get(targetChapterUrl, src.charset, base + "/", slow = isSlow, tag = tag, timeoutMs = remainingTimeoutMs(), profile = src.requestProfile)
            if (retry.ok && !isSoftError(retry.body)) {
                resp = retry
            }
        }
        // HTTP 200 软错误同样触发镜像，避免把错误页当作源站成功。
        if ((!resp.ok || isSoftError(resp.body)) && src.mirrors.isNotEmpty()) {
            val curUri = runCatching { java.net.URI(chapter.url) }.getOrNull()
            if (curUri != null) {
                for (mirror in src.mirrors) {
                    val mirrorUri = runCatching { java.net.URI(mirror) }.getOrNull() ?: continue
                    val altUrl = java.net.URI(mirrorUri.scheme, mirrorUri.authority, curUri.path, curUri.query, curUri.fragment).toString()
                    val r2 = Net.get(altUrl, src.charset, "$mirror/", slow = isSlow, tag = tag, timeoutMs = remainingTimeoutMs(), profile = src.requestProfile)
                    if (r2.ok && !isSoftError(r2.body)) {
                        resp = r2
                        recordActiveBase(src.id, mirror)
                        break
                    }
                }
            }
        }
        if (!resp.ok) {
            com.storm.shijuan.data.source.SourcePackBridge.tryFallbackChapter(src, chapter)?.let { fb ->
                if (fb.isSuccess) {
                    recordContentResult(src.id, ok = true)
                    return fb
                }
            }
            val err = resp.error
            val isSfReadingProbe = src.id == "sfacg" && (
                resp.via.contains("__readingProbe", ignoreCase = true) ||
                    resp.body.contains("请启用 Cookie 后刷新页面继续阅读") ||
                    (resp.code == 403 && resp.body.contains("id=\"slider\""))
                )
            val msg = when {
                isSfReadingProbe -> "SF 轻小说正文触发人机验证（需在浏览器中验证后阅读），建议换源搜同名书"
                err.contains("超时") -> "正文请求超时（源站排队过慢，建议稍后刷新重试）"
                err.contains("403") -> "源站 403 拦截（防爬机制触发，建议换源或稍后再试）"
                err.isNotBlank() -> "网络请求失败：$err"
                else -> "正文请求失败"
            }
            recordContentResult(src.id, ok = false, httpCode = resp.code, error = msg)
            return Result.failure(Exception(msg))
        }

        com.storm.shijuan.data.source.SourcePackBridge.tryCustomChapterFromHtml(src, chapter, resp.body)?.let { result ->
            result.onSuccess { NovelContentCache.put(src.id, chapter.url, it.text) }
            val err = result.exceptionOrNull()
            if (result.isSuccess) {
                recordContentResult(src.id, true, resp.code)
            } else if (err !is com.storm.shijuan.data.source.SourcePaywallException) {
                recordContentResult(src.id, false, resp.code, err?.message.orEmpty())
            }
            return result
        }

        if (isSoftError(resp.body) || isTranscodeOrPiracyError(resp.body)) {
            val lower = resp.body.lowercase()
            val isTakenDown = resp.body.contains("本书已下架") || resp.body.contains("因版权问题") || resp.body.contains("文章不存在")
            val isTranscode = resp.body.contains("转码失败") || resp.body.contains("换源切换源站阅读") || resp.body.contains("前往源网站进行阅读")
            val isChallenge = lower.contains("<h1>welcome</h1>") || lower.contains("just a moment") || lower.contains("cf-browser-verification")
            val msg = when {
                isTakenDown -> "该书籍在源站已下架（因版权或源站调整下线），换个源搜同名书试试"
                isTranscode -> "源站转码失败或该章节未收录（返回转码失败/推荐占位），建议换源阅读"
                isChallenge -> "源站触发浏览器安全验证（Cloudflare/WAF），请在书源管理中完成网页验证"
                src.id == "sfacg" -> "该章节在SF手机站暂未开放或已下线（如外链/公告），建议换下一章或选择目录"
                else -> "源站返回「页面暂时无法访问」（该老书在手机站未开放或章节已下线），换个源搜同名书试试"
            }
            recordContentResult(src.id, ok = false, httpCode = resp.code, error = msg)
            return Result.failure(Exception(msg))
        }

        val doc = Rules.parse(resp.body)
        val c = src.content

        var html = ""
        if (c != null && c.body.isNotBlank()) {
            for (br in c.body.split("||")) {
                var expr = br.trim()
                if (expr.isEmpty()) continue
                var regex = ""
                val hashIdx = expr.indexOf("##")
                if (hashIdx >= 0) {
                    regex = expr.substring(hashIdx)
                    expr = expr.substring(0, hashIdx)
                }
                val at = expr.lastIndexOf('@')
                val sel = if (at >= 0) expr.substring(0, at).trim() else expr
                val field = if (at >= 0) expr.substring(at + 1).trim().ifBlank { "html" } else "html"
                val el = runCatching { if (sel.isBlank()) doc.body() else doc.selectFirst(sel) }.getOrNull()
                if (el != null) {
                    var text = when (field) {
                        "html" -> el.html()
                        "texts" -> el.children().joinToString("\n") { it.text().trim() }.ifBlank { el.text().trim() }
                        else -> el.text()
                    }
                    if (regex.isNotEmpty()) {
                        text = Rules.applyRegex(text, regex)
                    }
                    val hasImg = el.select("img").isNotEmpty() || text.contains("<img") || text.contains("<!--image-->")
                    val minLen = if (src.id == "esjzone" || src.id == "sfacg") 15 else 80
                    if (text.replace(WHITESPACE_SINGLE_REGEX, "").length >= minLen || hasImg) {
                        html = if (field == "html") text else "<p>" + text.replace("\n", "</p><p>") + "</p>"
                        break
                    }
                }
            }
        }
        val hasHtmlImages = html.contains("<img") || html.contains("<!--image-->")
        if (html.isBlank()) html = guessContent(doc)
        // 规则命中的东西太短，多半抓到的是导航/提示条，换成整页里最像正文的那块（有插图章节不覆盖）
        if (html.replace(WHITESPACE_SINGLE_REGEX, "").length < 180 && src.id != "esjzone" && src.id != "sfacg" && !hasHtmlImages) {
            val guess = guessContent(doc)
            if (guess.replace(WHITESPACE_SINGLE_REGEX, "").length > html.replace(WHITESPACE_SINGLE_REGEX, "").length) html = guess
        }
        // 有的站免费章节正常给正文，付费章节只给一段购买提示——这时别报"被拦截"，要报准
        val minLenCheck = if (src.id == "esjzone" || src.id == "sfacg") 15 else 120
        if (html.replace(WHITESPACE_SINGLE_REGEX, "").length < minLenCheck && !hasHtmlImages) {
            val page = doc.text()
            val isSfacgSfacgSoftError = src.id == "sfacg" && (page.contains("暂未开放") || page.contains("已下线") || page.contains("外链") || page.contains("公告"))
            val vipMark = listOf("VIP章节", "vip章节", "购买本章", "订阅本章", "本章需购买", "余额不足", "充值后阅读", "登录后阅读", "请支持作者", "VIP章节必须登录购买")
                .firstOrNull { page.contains(it) }
            if (isSfacgSfacgSoftError) {
                recordContentResult(src.id, ok = false, error = "SF 手机站未开放")
                return Result.failure(Exception("该章节在SF手机站暂未开放或已下线（如外链/公告），建议换下一章或选择目录"))
            }
            if (vipMark != null) {
                recordContentResult(src.id, ok = false, error = "VIP 章节")
                return Result.failure(Exception("这章是源站的付费/VIP 章节，得先在源站登录购买才能看，建议换个源搜同名书"))
            }
            if (isErrorPage(doc)) {
                recordContentResult(src.id, ok = false, error = "源站错误页")
                return Result.failure(Exception("源站返回「暂时无法访问」（该老书在手机站未开放或已下线），建议换个源搜同名书"))
            }
            // 如果正文区里有图片（插图画/彩页/人设），保留交给阅读器以插图卡片形式呈现
        }
        if (html.isBlank()) {
            if (isTakenDownPage(doc)) {
                recordContentResult(src.id, ok = false, error = "书籍已下架")
                return Result.failure(Exception("该书已下架（源站因版权或作者要求已停止提供在线阅读）"))
            }
            if (isErrorPage(doc)) {
                recordContentResult(src.id, ok = false, error = "源站错误页")
                return Result.failure(Exception("源站返回「暂时无法访问」（该老书在手机站未开放或已下线），建议换个源搜同名书"))
            }
            recordContentResult(src.id, ok = false, error = "正文未解析出内容")
            return Result.failure(Exception("正文未解析出内容（可能章节需要登录或该页结构改版）"))
        }

        // 分页拼接
        if (c != null && c.next.isNotBlank()) {
            var curDoc = doc
            var curUrl = chapter.url
            val seenPages = HashSet<String>().apply { add(curUrl) }
            var guard = 0
            while (guard++ < 8) {
                val nextEl = runCatching { curDoc.selectFirst(c.next) }.getOrNull() ?: break
                val href = nextEl.attr("href")
                if (href.isBlank()) break
                val nextUrl = Rules.absUrl(curUrl, href)
                if (!seenPages.add(nextUrl)) break
                if (!NEXT_PAGE_URL_REGEX.containsMatchIn(nextUrl)) break
                val r2 = Net.get(nextUrl, src.charset, base + "/", slow = isSlow, profile = src.requestProfile)
                if (!r2.ok) break
                val d2 = Rules.parse(r2.body)
                val more = if (c.body.isNotBlank()) {
                    Rules.extract(d2, c.body, nextUrl).ifBlank { Rules.autoContent(d2) }
                } else {
                    Rules.autoContent(d2)
                }
                if (more.isBlank()) break
                html += more
                curDoc = d2; curUrl = nextUrl
            }
        }

        val cleaned = Rules.stripAds(html)
        val text = Rules.htmlToParagraphs(cleaned, chapter.url)
        if (isTranscodeOrPiracyError(text)) {
            recordContentResult(src.id, ok = false, error = "源站转码失败或盗版占位")
            return Result.failure(Exception("源站转码失败或该章节未收录（返回转码失败/推荐占位），建议换源阅读"))
        }
        val title = doc.selectFirst("h1")?.text()?.trim().orEmpty().ifBlank { chapter.name }
        if (text.contains("请支持作者") || text.contains("VIP章节必须登录购买") || text.contains("购买后才可阅读")) {
            recordContentResult(src.id, ok = false, error = "VIP 章节")
            return Result.failure(Exception("这章是源站的付费/VIP 章节，得先在源站登录购买才能看，建议换个源搜同名书"))
        }
        val hasImages = text.contains("<!--image-->") || cleaned.contains("<img")
        val len = text.replace(WHITESPACE_SINGLE_REGEX, "").length
        // 一百字以下且没有插图的通常不是正文：要么被拦，要么抓到的是书页/推荐列表那几行字
        if (len < 120 && !hasImages) {
            if (isTakenDownPage(doc, text)) {
                recordContentResult(src.id, ok = false, error = "书籍已下架")
                return Result.failure(Exception("该书已下架（源站因版权或作者要求已停止提供在线阅读），建议换源搜索"))
            }
            if (isErrorPage(doc)) {
                recordContentResult(src.id, ok = false, error = "源站错误页")
                return Result.failure(Exception("源站返回「暂时无法访问」（该老书在手机站未开放或已下线），建议换个源搜同名书"))
            }
            if (len == 0) {
                recordContentResult(src.id, ok = false, error = "章节内容为空")
                return Result.failure(Exception("源站这一章是空的（有的站把同一章挂了两条，其中一条只有标题），翻到下一章吧"))
            }
            // 若显式规则已精确命中正文区域（如 SF 的 .Content_Frame、得奇/笔趣阁的正文 div），短文本多为作者上架感言/小节，正常展示，不阻断报错
            val ruleMatched = c != null && c.body.isNotBlank() && html.isNotBlank()
            if (!ruleMatched) {
                if (doc.select("a[href]").size >= 12) {
                    recordContentResult(src.id, ok = false, error = "抓到书籍页而非正文")
                    return Result.failure(Exception("抓到的这页是书籍页/目录页，不是正文，可能这站改版了"))
                }
                val err = "正文内容过短（仅 ${len} 字），可能触发源站拦截或防盗提示"
                recordContentResult(src.id, ok = false, error = err)
                return Result.failure(Exception(err))
            }
        }

        NovelContentCache.put(src.id, chapter.url, text)
        recordContentResult(src.id, ok = true)
        return Result.success(Content(title, text, cleaned))
    }

    // ─────────── 目录 / 正文的兜底识别 ───────────
    // 站点改版后规则选择器往往整套失效，这里用「候选清单 + 打分」硬认出目录和正文，
    // 只要页面结构别太离谱，就不用等发新版才能看。


    fun isTakenDownPage(doc: org.jsoup.nodes.Document, text: String = ""): Boolean = BookRepoTocUtils.isTakenDownPage(doc, text)
    private fun isErrorPage(doc: org.jsoup.nodes.Document): Boolean = BookRepoTocUtils.isErrorPage(doc)
    private fun shapeOf(url: String): String = BookRepoTocUtils.shapeOf(url)
    internal fun isPoisonedTocChapter(chapter: Chapter): Boolean = BookRepoTocUtils.isPoisonedTocChapter(chapter)
    internal fun hasPoisonedTocEntries(chapters: List<Chapter>): Boolean = BookRepoTocUtils.hasPoisonedTocEntries(chapters)
    fun tocLooksReal(bookUrl: String, chapters: List<Chapter>): Boolean = BookRepoTocUtils.tocLooksReal(bookUrl, chapters)
    private fun guessToc(doc: org.jsoup.nodes.Document, pageUrl: String): List<Chapter> = BookRepoTocUtils.guessToc(doc, pageUrl)
    private fun guessContent(doc: org.jsoup.nodes.Document): String = BookRepoTocUtils.guessContent(doc)

    fun health(src: Source): SourceResult {
        if (src.probeMode.equals("URL", ignoreCase = true) && src.probeUrl.isNotBlank()) {
            val t0 = System.currentTimeMillis()
            val base = resolveBase(src)
            val targetUrl = if (src.probeUrl.startsWith("http")) src.probeUrl else base + src.probeUrl
            val resp = Net.get(targetUrl, src.charset, base + "/", profile = src.requestProfile)
            val ms = System.currentTimeMillis() - t0
            val ok = resp.ok
            val st = classifyStatus(ok, resp.code, resp.error, if (ok) 1 else 0)
            return SourceResult(
                sourceId = src.id,
                sourceName = src.name,
                ok = ok,
                books = emptyList(),
                error = if (ok) "" else resp.error.ifBlank { "HTTP ${resp.code}" },
                ms = ms,
                status = st,
                httpCode = resp.code,
            )
        }
        val key = if (src.probeKeyword.isNotBlank()) src.probeKeyword else when {
            src.apiKind == "sfacg" -> "魔王"
            src.group.contains("轻小说") -> "魔王"
            else -> "凡人修仙传"
        }
        return searchSource(src, key)
    }

    /**
     * 分段体检：搜索 → 目录 → 正文，哪一步断了直接说哪一步断的。
     * 支持探针配置，不因未搜到固定书名而误杀源站。
     */
    fun healthDeep(src: Source): DeepHealthResult {
        val s = health(src)
        DevLog.d("SourceCheck", "[${src.id}/${src.name}] search ok=${s.ok} books=${s.books.size} ms=${s.ms} err=${s.error}")
        if (!s.ok) {
            return DeepHealthResult(false, "搜索/连接：${s.error.ifBlank { "异常" }}", s.status, s.httpCode)
        }
        if (s.books.isEmpty()) {
            if (src.probeMode.equals("URL", ignoreCase = true)) {
                return DeepHealthResult(true, "探针 URL 正常连通 · HTTP ${s.httpCode}", SourceStatus.NORMAL, s.httpCode)
            }
            val key = if (src.probeKeyword.isNotBlank()) src.probeKeyword else if (src.apiKind == "sfacg" || src.group.contains("轻小说")) "魔王" else "凡人修仙传"
            return DeepHealthResult(false, "搜索无匹配结果（HTTP ${if (s.httpCode > 0) s.httpCode else 200}，但未搜到「$key」，可能源站未收录该词）", SourceStatus.RULE_INVALID, s.httpCode)
        }
        // 顺延检测搜索结果前 5 本书，避免第一条命中单章同人/空壳书导致误判整个源站改版
        val candidates = s.books.take(5)
        var lastFailure: DeepHealthResult? = null
        for (book in candidates) {
            val tocRes = runCatching { getToc(src, book) }
            val toc = tocRes.getOrNull()
            if (toc == null) {
                val err = tocRes.exceptionOrNull()?.message ?: "目录获取失败"
                val st = classifyStatus(false, 0, err, 0)
                lastFailure = DeepHealthResult(false, "目录：$err", st)
                continue
            }
            val list = toc.getOrElse {
                val err = it.message ?: "目录解析失败"
                val st = classifyStatus(false, 0, err, 0)
                lastFailure = DeepHealthResult(false, "目录：$err", st)
                continue
            }
            if (list.chapters.size < 2) {
                lastFailure = DeepHealthResult(false, "目录：只认出 ${list.chapters.size} 章", SourceStatus.RULE_INVALID)
                continue
            }
            // 抽查正文：第1章、中间章节、1/4章节
            val probes = listOfNotNull(
                list.chapters.firstOrNull(),
                list.chapters.getOrNull(list.chapters.size / 2),
                list.chapters.getOrNull(list.chapters.size / 4),
            ).distinctBy { it.url }
            var lastErr = ""
            var tried = 0
            for (ch in probes) {
                tried++
                val res = runCatching { getChapter(src, ch) }
                val out = res.getOrNull()?.getOrNull()
                if (out == null) {
                    val e = res.getOrNull()?.exceptionOrNull() ?: res.exceptionOrNull()
                    lastErr = e?.message ?: "正文取不到"
                    continue
                }
                val n = out.text.count { !it.isWhitespace() }
                if (n >= 120) {
                    val where = if (tried == 1) "" else "（换到第 ${ch.index + 1} 章试的）"
                    return DeepHealthResult(true, "目录 ${list.chapters.size} 章 · 正文 $n 字$where", SourceStatus.NORMAL, 200)
                }
                lastErr = "正文内容过短（仅 $n 字）"
            }
            val finalStatus = classifyStatus(false, 0, lastErr, 0)
            lastFailure = DeepHealthResult(false, "目录 ${list.chapters.size} 章 · 正文：${lastErr.ifBlank { "抽了 $tried 章都取不到正文" }}", finalStatus)
        }
        return lastFailure ?: DeepHealthResult(false, "目录获取失败", SourceStatus.RULE_INVALID)
    }

    /** 并发多源搜索，边出结果边回调，支持底层任务取消与统一 Deadline */
    fun searchAll(
        sources: List<Source>,
        key: String,
        tag: Any? = null,
        onUpdate: (SourceResult) -> Unit,
    ) {
        val reported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val active = mutableListOf<Source>()
        for (src in sources) {
            val cooldownSec = if (src.id == "wenku8") 0L else remainingCooldownSec(src.id)
            if (cooldownSec > 0L) {
                reported.add(src.id)
                val skipRes = SourceResult(
                    src.id, src.name, false,
                    error = "冷却中（刚才连接失败，${cooldownSec}秒内跳过）",
                    status = SourceStatus.SITE_ERROR,
                )
                DevLog.d("Search", "[${src.id}/${src.name}] skipped: ${cooldownSec}s冷却中")
                onUpdate(skipRes)
            } else {
                active.add(src)
            }
        }
        if (active.isEmpty()) return
        val latch = java.util.concurrent.CountDownLatch(active.size)
        val nowStart = System.currentTimeMillis()
        val hasExtendedSource = com.storm.shijuan.data.source.SourcePackBridge.needsExtendedSearchWait(active)
        val defaultDeadlineMs = nowStart + 16_000L
        val globalWaitSec = if (hasExtendedSource) 22L else 14L
        val searchTag = tag ?: "searchAll_$nowStart"
        val futures = java.util.Collections.synchronizedList(ArrayList<java.util.concurrent.Future<*>>())
        activeSearchFutures[searchTag] = futures

        for (src in active) {
            val customTimeout = com.storm.shijuan.data.source.SourcePackBridge.searchTimeoutMs(src)
            val srcDeadline = if (customTimeout != null) nowStart + customTimeout else defaultDeadlineMs
            val future = searchPool.submit {
                val t0 = System.currentTimeMillis()
                val r = runCatching {
                    searchSource(src, key, deadlineMs = srcDeadline, tag = searchTag)
                }.getOrElse {
                    val err = Net.friendlyError(it)
                    val st = classifyStatus(false, 0, err, 0)
                    SourceResult(src.id, src.name, false, error = err, ms = System.currentTimeMillis() - t0, status = st)
                }
                if (!r.ok && !isBlacklisted(src.id) && shouldCooldownFailure(r.status, r.httpCode, r.error)) {
                    markFailed(src.id, 20_000L)
                }
                DevLog.d(
                    "Search",
                    "[${src.id}/${src.name}] ok=${r.ok} books=${r.books.size} ms=${r.ms} code=${r.httpCode} status=${r.status.label} err=${r.error}"
                )
                if (reported.add(src.id)) {
                    try { onUpdate(r) } finally { latch.countDown() }
                } else {
                    latch.countDown()
                }
            }
            futures.add(future)
        }
        try {
            latch.await(globalWaitSec, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            // interrupted
        } finally {
            // 超时后尚未完成的任务调用 cancel，并为未回报的源补发超时结果，避免 UI 显示「未触发」
            for (f in futures) {
                if (!f.isDone) {
                    runCatching { f.cancel(true) }
                }
            }
            for (src in active) {
                if (reported.add(src.id)) {
                    val timeoutRes = SourceResult(
                        src.id, src.name, false,
                        error = "搜索超时（超过 ${globalWaitSec}s 全局等待）",
                        ms = globalWaitSec * 1000L,
                        status = SourceStatus.SITE_ERROR,
                    )
                    DevLog.e("Search", "[${src.id}/${src.name}] 全局 ${globalWaitSec}s 超时取消")
                    runCatching { onUpdate(timeoutRes) }
                }
            }
            activeSearchFutures.remove(searchTag)
        }
    }
}
