package com.storm.shijuan.data

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.parser.Parser
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal object Fanqie {
    const val ID = "fanqie"
    private const val BASE = "https://fanqienovel.com"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val DESKTOP_HEADERS = mapOf(
        "User-Agent" to DESKTOP_UA,
        "Accept" to "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9",
    )

    val source = Source(
        id = ID,
        name = "番茄小说",
        group = "正版",
        base = BASE,
        note = "免费网文书源；目录与正文免签直连并内置字体解密表，搜索通过端内后台 WebView 获取书目。",
        status = "verified",
        enabledByDefault = true,
        probeKeyword = "十日终焉",
    )

    @Volatile
    private var appContext: android.content.Context? = null
    private val warmedUp = AtomicBoolean(false)
    private val searchLock = Any()
    private val challengeLock = Any()
    @Volatile
    private var lastChallengeAt = 0L

    fun init(context: android.content.Context) {
        appContext = context.applicationContext
        FanqieMobile.init(context)
        invalidateStaleContentCache(context)
    }

    /**
     * 移动端网关上线后，网页端时期留下的试读/截断正文缓存一次性作废，
     * 避免旧缓存（24h TTL 内）继续返回 200 字试读。
     */
    private fun invalidateStaleContentCache(context: android.content.Context) {
        runCatching {
            val sp = context.applicationContext
                .getSharedPreferences("fanqie_source", android.content.Context.MODE_PRIVATE)
            if (sp.getInt("content_cache_schema", 0) < 2) {
                NovelContentCache.removeSource(ID)
                sp.edit().putInt("content_cache_schema", 2).apply()
            }
        }
    }
    private val bookPageRegex = Regex("""(?:https?://[^/]+)?/page/(\d+)""")
    private val itemUrlRegex = Regex("""/reader/(\d+)""")
    private val HTML_XML_REGEX = Regex("(?is)<\\?xml.*?\\?>")
    private val HTML_DOCTYPE_REGEX = Regex("(?is)<!DOCTYPE.*?>")
    private val HTML_HEAD_REGEX = Regex("(?is)<head[^>]*>.*?</head>")
    private val HTML_SCRIPT_STYLE_REGEX = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
    private val HTML_BR_REGEX = Regex("(?is)<br\\s*/?>")
    private val HTML_P_END_REGEX = Regex("(?is)</p\\s*>")
    private val HTML_P_START_REGEX = Regex("(?is)<p[^>]*>")
    private val HTML_IMG_REGEX = Regex("(?is)<img[^>]*src=\"([^\"]*)\"[^>]*>")
    private val HTML_TAG_REGEX = Regex("(?s)<[^>]+>")
    private val HTML_SPACE_REGEX = Regex("[ \\t\\u3000]+")
    private val DETAIL_TITLE_REGEX = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)

    private val detailThreadIdx = AtomicInteger(1)
    private val detailPool: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            4, 4, 30L, TimeUnit.SECONDS,
            LinkedBlockingQueue(64),
            { r -> Thread(r, "fanqie-detail-${detailThreadIdx.getAndIncrement()}").apply { isDaemon = true } },
            ThreadPoolExecutor.CallerRunsPolicy(),
        ).apply { allowCoreThreadTimeOut(true) }
    }

    private val FONT_MAP: Map<Int, Char> = hashMapOf(
        0xe3e8 to 'D',
        0xe3e9 to '在',
        0xe3ea to '主',
        0xe3eb to '特',
        0xe3ec to '家',
        0xe3ed to '军',
        0xe3ee to '然',
        0xe3ef to '表',
        0xe3f0 to '场',
        0xe3f1 to '4',
        0xe3f2 to '要',
        0xe3f3 to '只',
        0xe3f4 to 'v',
        0xe3f5 to '和',
        0xe3f7 to '6',
        0xe3f8 to '别',
        0xe3f9 to '还',
        0xe3fa to 'g',
        0xe3fb to '现',
        0xe3fc to '儿',
        0xe3fd to '岁',
        0xe400 to '此',
        0xe401 to '象',
        0xe402 to '月',
        0xe403 to '3',
        0xe404 to '出',
        0xe405 to '战',
        0xe406 to '工',
        0xe407 to '相',
        0xe408 to 'о',
        0xe409 to '男',
        0xe40a to '直',
        0xe40b to '失',
        0xe40c to '世',
        0xe40d to 'F',
        0xe40e to '都',
        0xe40f to '平',
        0xe410 to '文',
        0xe411 to '什',
        0xe412 to 'V',
        0xe413 to 'О',
        0xe414 to '将',
        0xe415 to '真',
        0xe416 to 'T',
        0xe417 to '那',
        0xe418 to '当',
        0xe41a to '会',
        0xe41b to '立',
        0xe41c to '些',
        0xe41d to 'u',
        0xe41e to '是',
        0xe41f to '十',
        0xe420 to '张',
        0xe421 to '学',
        0xe422 to '气',
        0xe423 to '大',
        0xe424 to '爱',
        0xe425 to '两',
        0xe426 to '命',
        0xe427 to '全',
        0xe428 to '后',
        0xe429 to '东',
        0xe42a to '性',
        0xe42b to '通',
        0xe42c to '被',
        0xe42d to '1',
        0xe42e to '它',
        0xe42f to '乐',
        0xe430 to '接',
        0xe431 to '而',
        0xe432 to '感',
        0xe433 to '车',
        0xe434 to '山',
        0xe435 to '公',
        0xe436 to '了',
        0xe437 to '常',
        0xe438 to '以',
        0xe439 to '何',
        0xe43a to '可',
        0xe43b to '话',
        0xe43c to '先',
        0xe43d to 'p',
        0xe43e to 'i',
        0xe43f to '叫',
        0xe440 to '轻',
        0xe441 to 'М',
        0xe442 to '士',
        0xe443 to 'w',
        0xe444 to '着',
        0xe445 to '变',
        0xe446 to '尔',
        0xe447 to '快',
        0xe448 to 'l',
        0xe449 to '个',
        0xe44a to '说',
        0xe44b to '少',
        0xe44c to '色',
        0xe44d to '里',
        0xe44e to '安',
        0xe44f to '花',
        0xe450 to '远',
        0xe451 to '7',
        0xe452 to '难',
        0xe453 to '师',
        0xe454 to '放',
        0xe455 to 't',
        0xe456 to '报',
        0xe457 to '认',
        0xe458 to '面',
        0xe459 to '道',
        0xe45a to 'S',
        0xe45c to '克',
        0xe45d to '地',
        0xe45e to '度',
        0xe45f to 'I',
        0xe460 to '好',
        0xe461 to '机',
        0xe462 to 'U',
        0xe463 to '民',
        0xe464 to '写',
        0xe465 to '把',
        0xe466 to '万',
        0xe467 to '同',
        0xe468 to '水',
        0xe469 to '新',
        0xe46a to '没',
        0xe46b to '书',
        0xe46c to '电',
        0xe46d to '吃',
        0xe46e to '像',
        0xe46f to '斯',
        0xe470 to '5',
        0xe471 to '为',
        0xe472 to 'у',
        0xe473 to '白',
        0xe474 to '几',
        0xe475 to '日',
        0xe476 to '教',
        0xe477 to '看',
        0xe478 to '但',
        0xe479 to '第',
        0xe47a to '加',
        0xe47b to '候',
        0xe47c to '作',
        0xe47d to '上',
        0xe47e to '拉',
        0xe47f to '住',
        0xe480 to '有',
        0xe481 to '法',
        0xe482 to 'r',
        0xe483 to '事',
        0xe484 to '应',
        0xe485 to '位',
        0xe486 to '利',
        0xe487 to '你',
        0xe488 to '声',
        0xe489 to '身',
        0xe48a to '国',
        0xe48b to '问',
        0xe48c to '马',
        0xe48d to '女',
        0xe48e to '他',
        0xe48f to 'Y',
        0xe490 to '比',
        0xe491 to '父',
        0xe492 to 'x',
        0xe493 to 'A',
        0xe494 to 'H',
        0xe495 to 'N',
        0xe496 to 's',
        0xe497 to 'Х',
        0xe498 to '边',
        0xe499 to '美',
        0xe49a to '对',
        0xe49b to '所',
        0xe49c to '金',
        0xe49d to '活',
        0xe49e to '回',
        0xe49f to '意',
        0xe4a0 to '到',
        0xe4a1 to 'z',
        0xe4a2 to '从',
        0xe4a3 to 'j',
        0xe4a4 to '知',
        0xe4a5 to '又',
        0xe4a6 to '内',
        0xe4a7 to '因',
        0xe4a8 to '点',
        0xe4a9 to 'Q',
        0xe4aa to '三',
        0xe4ab to '定',
        0xe4ac to '8',
        0xe4ad to 'R',
        0xe4ae to 'b',
        0xe4af to '正',
        0xe4b0 to '或',
        0xe4b1 to '夫',
        0xe4b2 to '向',
        0xe4b3 to '德',
        0xe4b4 to '听',
        0xe4b5 to '更',
        0xe4b7 to '得',
        0xe4b8 to '告',
        0xe4b9 to '并',
        0xe4ba to '本',
        0xe4bb to 'q',
        0xe4bc to '过',
        0xe4bd to '记',
        0xe4be to 'L',
        0xe4bf to '让',
        0xe4c0 to '打',
        0xe4c1 to 'f',
        0xe4c2 to '人',
        0xe4c3 to '就',
        0xe4c4 to '者',
        0xe4c5 to '去',
        0xe4c6 to '原',
        0xe4c7 to '满',
        0xe4c8 to '体',
        0xe4c9 to '做',
        0xe4ca to '经',
        0xe4cb to 'K',
        0xe4cc to '走',
        0xe4cd to '如',
        0xe4ce to '孩',
        0xe4cf to 'с',
        0xe4d0 to 'G',
        0xe4d1 to '给',
        0xe4d2 to '使',
        0xe4d3 to '物',
        0xe4d5 to '最',
        0xe4d6 to '笑',
        0xe4d7 to '部',
        0xe4d9 to '员',
        0xe4da to '等',
        0xe4db to '受',
        0xe4dc to 'k',
        0xe4dd to '行',
        0xe4de to '一',
        0xe4df to '条',
        0xe4e0 to '果',
        0xe4e1 to '动',
        0xe4e2 to '光',
        0xe4e3 to '门',
        0xe4e4 to '头',
        0xe4e5 to '见',
        0xe4e6 to '往',
        0xe4e7 to '自',
        0xe4e8 to '解',
        0xe4e9 to '成',
        0xe4ea to '处',
        0xe4eb to '天',
        0xe4ec to '能',
        0xe4ed to '于',
        0xe4ee to '名',
        0xe4ef to '其',
        0xe4f0 to '发',
        0xe4f1 to '总',
        0xe4f2 to '母',
        0xe4f3 to '的',
        0xe4f4 to '死',
        0xe4f5 to '手',
        0xe4f6 to '入',
        0xe4f7 to '路',
        0xe4f8 to '进',
        0xe4f9 to '心',
        0xe4fa to '来',
        0xe4fb to 'h',
        0xe4fc to '时',
        0xe4fd to '力',
        0xe4fe to '多',
        0xe4ff to '开',
        0xe500 to '已',
        0xe501 to '许',
        0xe502 to 'd',
        0xe503 to '至',
        0xe504 to '由',
        0xe505 to '很',
        0xe506 to '界',
        0xe507 to 'n',
        0xe508 to '小',
        0xe509 to '与',
        0xe50a to 'Z',
        0xe50b to '想',
        0xe50c to '代',
        0xe50d to '么',
        0xe50e to '分',
        0xe50f to '生',
        0xe510 to '口',
        0xe511 to '再',
        0xe512 to '妈',
        0xe513 to '望',
        0xe514 to '次',
        0xe515 to '西',
        0xe516 to '风',
        0xe517 to '种',
        0xe518 to '带',
        0xe519 to 'J',
        0xe51b to '实',
        0xe51c to '情',
        0xe51d to '才',
        0xe51e to '这',
        0xe520 to 'Ε',
        0xe521 to '我',
        0xe522 to '神',
        0xe523 to '格',
        0xe524 to '长',
        0xe525 to '觉',
        0xe526 to '间',
        0xe527 to '年',
        0xe528 to '眼',
        0xe529 to '无',
        0xe52a to '不',
        0xe52b to '亲',
        0xe52c to '关',
        0xe52d to '结',
        0xe52e to '0',
        0xe52f to '友',
        0xe530 to '信',
        0xe531 to '下',
        0xe532 to '却',
        0xe533 to '重',
        0xe534 to '己',
        0xe535 to '老',
        0xe536 to '2',
        0xe537 to '音',
        0xe538 to '字',
        0xe539 to 'm',
        0xe53a to '呢',
        0xe53b to '明',
        0xe53c to '之',
        0xe53d to '前',
        0xe53e to '高',
        0xe53f to 'Ρ',
        0xe540 to 'B',
        0xe541 to '目',
        0xe542 to '太',
        0xe543 to 'е',
        0xe544 to '9',
        0xe545 to '起',
        0xe546 to '稜',
        0xe547 to '她',
        0xe548 to '也',
        0xe549 to 'W',
        0xe54a to '用',
        0xe54b to '方',
        0xe54c to '子',
        0xe54d to '英',
        0xe54e to '每',
        0xe54f to '理',
        0xe550 to '便',
        0xe551 to '四',
        0xe552 to '数',
        0xe553 to '期',
        0xe554 to '中',
        0xe555 to 'C',
        0xe556 to '外',
        0xe557 to '样',
        0xe558 to 'а',
        0xe559 to '海',
        0xe55a to '们',
        0xe55b to '任',
    )

    fun decode(text: String): String {
        if (text.isEmpty()) return text
        var hasPua = false
        for (i in text.indices) {
            val code = text[i].code
            if (code in 0xE000..0xF8FF) {
                hasPua = true
                break
            }
        }
        if (!hasPua) return text
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val ch = text[i]
            sb.append(FONT_MAP[ch.code] ?: ch)
        }
        return sb.toString()
    }

    internal fun bookIdFromUrl(url: String): String? =
        bookPageRegex.find(url)?.groupValues?.getOrNull(1)

    internal fun extractInitialState(html: String): JSONObject? {
        val marker = "window.__INITIAL_STATE__"
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        val eq = html.indexOf('=', idx + marker.length)
        if (eq < 0) return null
        var start = eq + 1
        while (start < html.length && html[start].isWhitespace()) start++
        if (start >= html.length || html[start] != '{') return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until html.length) {
            val c = html[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching {
                                JSONObject(html.substring(start, i + 1))
                            }.getOrNull()
                        }
                    }
                }
            }
        }
        return null
    }

    internal fun htmlToText(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw
        s = s.replace(HTML_XML_REGEX, "")
        s = s.replace(HTML_DOCTYPE_REGEX, "")
        s = s.replace(HTML_HEAD_REGEX, "")
        s = s.replace(HTML_SCRIPT_STYLE_REGEX, "")
        s = s.replace(HTML_BR_REGEX, "\n")
        s = s.replace(HTML_P_END_REGEX, "\n")
        s = s.replace(HTML_P_START_REGEX, "\n")
        s = s.replace(HTML_IMG_REGEX) { m ->
            val src = m.groupValues.getOrNull(1).orEmpty()
            if (src.contains("{{") || !src.startsWith("http")) "\n[插图]\n"
            else "\n<!--image-->" + src.replace("&amp;", "&") + "<!--image-->\n"
        }
        s = s.replace(HTML_TAG_REGEX, "")
        s = Parser.unescapeEntities(s, false)
        s = s.replace('\r', '\n')
        s = s.replace(HTML_SPACE_REGEX, " ")
        val out = ArrayList<String>()
        var blank = 0
        for (rawLine in s.split('\n')) {
            val ln = rawLine.trim()
            if (ln.isNotEmpty()) {
                out.add(ln)
                blank = 0
            } else {
                blank++
                if (blank == 1) out.add("")
            }
        }
        return out.joinToString("\n").trim()
    }

    fun detail(book: Book, tag: Any? = null): Book {
        val bid = bookIdFromUrl(book.url) ?: return book
        val resp = Net.get(
            url = "$BASE/page/$bid",
            referer = "$BASE/",
            headers = DESKTOP_HEADERS,
            useCache = true,
            tag = tag,
        )
        if (!resp.ok) return book
        return parseDetailHtml(book, resp.body)
    }

    internal fun parseDetailHtml(book: Book, html: String): Book {
        val state = extractInitialState(html)
        val pageObj = state?.optJSONObject("page")
        val info = if (pageObj != null && pageObj.optString("bookName").isNotBlank()) {
            pageObj
        } else {
            pageObj?.optJSONObject("bookInfo") ?: JSONObject()
        }
        var name = decode(info.optString("bookName").ifBlank { info.optString("book_name") })
        if (name.isBlank()) {
            name = DETAIL_TITLE_REGEX
                .find(html)?.groupValues?.getOrNull(1)?.substringBefore('_')?.trim().orEmpty()
                .let { decode(it) }
        }
        val author = decode(info.optString("author").ifBlank { info.optString("authorName") })
        val intro = decode(info.optString("abstract").ifBlank { info.optString("bookAbstract") })
        val kind = decode(info.optString("category"))
        val latest = decode(info.optString("lastChapterTitle"))
        val words = info.optLong("wordNumber", 0L)
        val wordCount = if (words >= 10_000L) "${words / 10_000L}万字" else if (words > 0L) "${words}字" else ""
        var cover = info.optString("thumbUrl").ifBlank { info.optString("audio_thumb_uri") }.trim()
        if (cover.startsWith("http://")) cover = "https://" + cover.removePrefix("http://")

        return book.copy(
            name = name.ifBlank { book.name },
            author = author.ifBlank { book.author },
            intro = intro.ifBlank { book.intro },
            kind = kind.ifBlank { book.kind },
            latest = latest.ifBlank { book.latest },
            wordCount = wordCount.ifBlank { book.wordCount },
            cover = cover.ifBlank { book.cover },
        )
    }

    fun toc(book: Book, tag: Any? = null): Result<Toc> = runCatching {
        val bid = requireNotNull(bookIdFromUrl(book.url)) { "番茄小说书籍链接无效" }
        val resp = Net.get(
            url = "$BASE/api/reader/directory/detail?bookId=$bid",
            referer = book.url,
            headers = DESKTOP_HEADERS,
            useCache = true,
            tag = tag,
        )
        check(resp.ok) { resp.error.ifBlank { "番茄目录请求失败 (HTTP ${resp.code})" } }
        parseTocJson(resp.body)
    }

    internal fun parseTocJson(jsonBody: String): Toc {
        val root = JSONObject(jsonBody)
        val data = root.optJSONObject("data") ?: JSONObject()
        val volumes = data.optJSONArray("chapterListWithVolume") ?: JSONArray()
        val chapters = ArrayList<Chapter>()
        for (vi in 0 until volumes.length()) {
            val volArr = volumes.optJSONArray(vi) ?: continue
            for (ci in 0 until volArr.length()) {
                val c = volArr.optJSONObject(ci) ?: continue
                val itemId = c.optString("itemId").trim()
                if (itemId.isBlank()) continue
                val title = decode(c.optString("title")).ifBlank { "第${chapters.size + 1}章" }
                val volume = decode(c.optString("volume_name")).trim()
                chapters.add(
                    Chapter(
                        name = title,
                        url = "$BASE/reader/$itemId",
                        index = chapters.size,
                        volume = volume,
                    )
                )
            }
        }
        check(chapters.isNotEmpty()) { "番茄小说未返回章节目录" }
        return Toc(chapters = chapters)
    }

    fun chapter(chapter: Chapter, html: String): Result<Content> = runCatching {
        parseChapterHtml(chapter, html).getOrThrow()
    }

    fun fetchChapter(chapter: Chapter, tag: Any? = null): Result<Content> = runCatching {
        // 1) 移动端网关优先：网页版从 ~101 章起只剩「扫码下载 APP」门页或截断试读，
        //    App 网关（匿名设备）对免费章节整本放行，正文解密后是干净明文、无字体混淆。
        val itemId = itemUrlRegex.find(chapter.url)?.groupValues?.getOrNull(1)
        if (itemId != null) {
            try {
                val content = FanqieMobile.fetchChapter(itemId, chapter.name, tag)
                if (content.text.isNotBlank()) {
                    DevLog.d("Fanqie", "移动端网关命中 ${chapter.name} len=${content.text.length}")
                    return@runCatching content
                }
                DevLog.d("Fanqie", "移动端网关返回空正文，回退网页版 ${chapter.name}")
            } catch (e: FanqieMobile.ApiException) {
                if (e.apiCode == "101009") {
                    error("本章为番茄付费/VIP 章节，匿名设备无法获取，请点击下方「换个源看这本」继续阅读")
                }
                DevLog.d("Fanqie", "移动端网关失败(${e.apiCode}) ${e.message}，回退网页版")
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                DevLog.d("Fanqie", "移动端网关异常 ${e.javaClass.simpleName}: ${e.message}，回退网页版")
            }
        }

        // 2) 网页版兜底（原有逻辑）
        var resp = Net.get(
            url = chapter.url,
            referer = "$BASE/",
            headers = DESKTOP_HEADERS,
            useCache = false,
            tag = tag,
        )
        // 并发或无会话时番茄可能返回约 6KB 的 HTTP 200 JS 质询页（不含 __INITIAL_STATE__）
        if (resp.ok && extractInitialState(resp.body) == null) {
            DevLog.d("Fanqie", "正文缺失 __INITIAL_STATE__ len=${resp.body.length} head=${resp.body.take(220).replace('\n', ' ')}")
            val ctx = appContext
            if (ctx != null) {
                solveChallengeInWebView(ctx, chapter.url)
            } else {
                runCatching { Thread.sleep(1500L) }
            }
            resp = Net.get(
                url = chapter.url,
                referer = "$BASE/",
                headers = DESKTOP_HEADERS,
                useCache = false,
                tag = tag,
            )
        }
        check(resp.ok) { resp.error.ifBlank { "番茄正文请求失败 (HTTP ${resp.code})" } }
        parseChapterHtml(chapter, resp.body).getOrThrow()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun solveChallengeInWebView(context: android.content.Context, targetUrl: String) {
        synchronized(challengeLock) {
            val now = System.currentTimeMillis()
            if (now - lastChallengeAt < 12_000L) {
                // 刚刷新过 Cookie，直接同步后短暂退避即可
                val existing = runCatching { CookieManager.getInstance().getCookie(BASE) }.getOrNull().orEmpty()
                if (existing.isNotBlank()) Net.syncCookies("fanqienovel.com", existing)
                runCatching { Thread.sleep(400L) }
                return
            }
            lastChallengeAt = now
            val mainHandler = Handler(Looper.getMainLooper())
            val doneLatch = CountDownLatch(1)
            val webViewRef = AtomicReference<WebView?>(null)
            val finished = AtomicBoolean(false)

            mainHandler.post {
                val wv = WebView(context)
                webViewRef.set(wv)
                val s = wv.settings
                s.javaScriptEnabled = true
                s.domStorageEnabled = true
                s.loadsImagesAutomatically = false
                s.userAgentString = DESKTOP_UA
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

                val poll = object : Runnable {
                    var tries = 0
                    override fun run() {
                        if (finished.get()) return
                        tries++
                        wv.evaluateJavascript(
                            "(function(){return window.__INITIAL_STATE__?'OK':'WAIT';})();"
                        ) { raw ->
                            if (finished.get()) return@evaluateJavascript
                            if (raw != null && raw.contains("OK")) {
                                val ck = CookieManager.getInstance().getCookie(BASE).orEmpty()
                                if (ck.isNotBlank()) Net.syncCookies("fanqienovel.com", ck)
                                CookieManager.getInstance().flush()
                                DevLog.d("Fanqie", "WebView 质询通过，已同步 Cookie len=${ck.length}")
                                if (finished.compareAndSet(false, true)) doneLatch.countDown()
                            } else if (tries < 20) {
                                mainHandler.postDelayed(this, 300L)
                            } else if (finished.compareAndSet(false, true)) {
                                val ck = CookieManager.getInstance().getCookie(BASE).orEmpty()
                                if (ck.isNotBlank()) Net.syncCookies("fanqienovel.com", ck)
                                doneLatch.countDown()
                            }
                        }
                    }
                }
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!finished.get()) mainHandler.postDelayed(poll, 350L)
                    }
                }
                wv.loadUrl(targetUrl)
            }
            doneLatch.await(8_000L, TimeUnit.MILLISECONDS)
            finished.set(true)
            mainHandler.post {
                runCatching {
                    webViewRef.get()?.apply {
                        stopLoading()
                        destroy()
                    }
                }
            }
        }
    }

    internal fun parseChapterHtml(chapter: Chapter, html: String): Result<Content> = runCatching {
        val state = extractInitialState(html)
            ?: error("番茄正文页面结构变更，未找到 __INITIAL_STATE__")
        val cd = state.optJSONObject("reader")?.optJSONObject("chapterData")
            ?: error("未获取到章节数据（可能是付费/VIP 章节）")
        val raw = cd.optString("content")
        val decoded = decode(htmlToText(raw))
        val isLocked = cd.optBoolean("isChapterLock", false)
        val expectedWords = cd.optString("chapterWordNumber").toIntOrNull() ?: 0
        if (isLocked || (expectedWords >= 600 && decoded.length < expectedWords / 3)) {
            error("番茄网页版仅开放前 19 章完整试读，本章受网页端锁章限制，请点击下方「换个源看这本」继续阅读")
        }
        check(decoded.isNotBlank()) { "本章内容为空（可能是番茄付费/VIP 章节）" }
        val title = decode(cd.optString("title")).ifBlank { chapter.name }
        Content(title = title, text = decoded, html = raw)
    }

    private data class SearchHitItem(
        val id: String,
        val name: String = "",
        val author: String = "",
        val cover: String = "",
        val intro: String = "",
        val kind: String = "",
        val latest: String = "",
        val wordCount: String = "",
    )

    fun search(
        key: String,
        store: Store?,
        deadlineMs: Long = 0L,
        tag: Any? = null,
    ): SourceResult {
        val t0 = System.currentTimeMillis()
        val ctx = store?.context?.applicationContext
            ?: return SourceResult(
                ID, source.name, false,
                error = "番茄搜索需要 Android WebView 环境",
                ms = System.currentTimeMillis() - t0,
                status = SourceStatus.RULE_INVALID,
            )

        val budget = if (deadlineMs > 0L) (deadlineMs - System.currentTimeMillis()).coerceAtLeast(8_000L) else 20_000L
        val hits = synchronized(searchLock) {
            if (Thread.currentThread().isInterrupted) return SourceResult(
                ID, source.name, false, error = "搜索已取消", ms = System.currentTimeMillis() - t0, status = SourceStatus.SITE_ERROR,
            )
            runCatching { searchHitsWithWebView(ctx, key, budget.coerceAtMost(15_000L)) }
                .onFailure { DevLog.e("Fanqie", "WebView 搜索异常: ${it.message}", it) }
                .getOrDefault(emptyList())
        }

        if (hits.isEmpty()) {
            val elapsed = System.currentTimeMillis() - t0
            val msg = "番茄搜索未返回书目（可能风控限流或超时）"
            DevLog.d("Fanqie", "搜索 '$key' 无结果 (${elapsed}ms)")
            return SourceResult(ID, source.name, false, emptyList(), msg, elapsed, SourceStatus.RULE_INVALID, 200)
        }

        val limited = hits.take(10)
        val books = Array<Book?>(limited.size) { null }
        val pendingIndices = ArrayList<Int>(limited.size)
        for (i in limited.indices) {
            val h = limited[i]
            val stub = Book(
                name = h.name,
                author = h.author,
                cover = h.cover,
                intro = h.intro,
                latest = h.latest,
                url = "$BASE/page/${h.id}",
                sourceId = ID,
                sourceName = source.name,
                kind = h.kind,
                wordCount = h.wordCount,
            )
            if (stub.name.isNotBlank() && stub.author.isNotBlank()) {
                books[i] = stub
            } else {
                books[i] = stub.takeIf { it.name.isNotBlank() }
                pendingIndices.add(i)
            }
        }

        if (pendingIndices.isNotEmpty() && !Thread.currentThread().isInterrupted) {
            val latch = CountDownLatch(pendingIndices.size)
            val futures = ArrayList<java.util.concurrent.Future<*>>(pendingIndices.size)
            for (idx in pendingIndices) {
                val h = limited[idx]
                futures.add(
                    detailPool.submit {
                        try {
                            if (Thread.currentThread().isInterrupted) return@submit
                            val stub = Book(
                                name = h.name,
                                author = h.author,
                                cover = h.cover,
                                intro = h.intro,
                                latest = h.latest,
                                url = "$BASE/page/${h.id}",
                                sourceId = ID,
                                sourceName = source.name,
                                kind = h.kind,
                                wordCount = h.wordCount,
                            )
                            val filled = detail(stub, tag = tag)
                            if (filled.name.isNotBlank()) {
                                books[idx] = filled
                            }
                        } catch (_: Throwable) {
                        } finally {
                            latch.countDown()
                        }
                    }
                )
            }
            val waitLeft = if (deadlineMs > 0L) (deadlineMs - System.currentTimeMillis()).coerceIn(2_000L, 10_000L) else 8_000L
            try {
                latch.await(waitLeft, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                futures.forEach { if (!it.isDone) runCatching { it.cancel(true) } }
            }
        }

        val resultList = books.filterNotNull()
        val elapsed = System.currentTimeMillis() - t0
        DevLog.d("Fanqie", "搜索 '$key' 命中 ${resultList.size}/${limited.size} 本 (${elapsed}ms, 补拉详情 ${pendingIndices.size} 本)")
        return if (resultList.isNotEmpty()) {
            SourceResult(ID, source.name, true, resultList, "", elapsed, SourceStatus.NORMAL, 200)
        } else {
            SourceResult(ID, source.name, false, emptyList(), "番茄详情拉取失败", elapsed, SourceStatus.SITE_ERROR, 0)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun searchHitsWithWebView(
        context: android.content.Context,
        key: String,
        timeoutMs: Long,
    ): List<SearchHitItem> {
        val mainHandler = Handler(Looper.getMainLooper())
        val resultRef = AtomicReference<List<SearchHitItem>>(emptyList())
        val doneLatch = CountDownLatch(1)
        val webViewRef = AtomicReference<WebView?>(null)
        val finished = AtomicBoolean(false)

        val needWarmup = !warmedUp.get()
        val searchUrl = "$BASE/search/${URLEncoder.encode(key, "UTF-8")}"

        mainHandler.post {
            if (finished.get()) return@post
            val wv = WebView(context)
            webViewRef.set(wv)
            val s = wv.settings
            s.javaScriptEnabled = true
            s.domStorageEnabled = true
            // 仅抽取书目 JSON/DOM，禁图提速并省流量
            s.loadsImagesAutomatically = false
            s.blockNetworkImage = true
            s.userAgentString = DESKTOP_UA
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

            val searchStarted = AtomicBoolean(false)
            val pollRunnable = object : Runnable {
                var attempts = 0
                override fun run() {
                    if (finished.get()) return
                    attempts++
                    wv.evaluateJavascript(
                        """
                        (function() {
                            var out = [];
                            var seen = {};
                            if (window.__fqBooks && window.__fqBooks.length) {
                                for (var j = 0; j < window.__fqBooks.length; j++) {
                                    var b = window.__fqBooks[j];
                                    var id = String(b && b.id || '');
                                    if (id && !seen[id]) {
                                        seen[id] = true;
                                        out.push(b);
                                    }
                                }
                            }
                            var links = document.querySelectorAll('a[href*="/page/"]');
                            for (var i = 0; i < links.length; i++) {
                                var href = links[i].getAttribute('href') || '';
                                var m = href.match(/\/page\/(\d+)/);
                                if (m && !seen[m[1]]) {
                                    seen[m[1]] = true;
                                    out.push({ id: m[1] });
                                }
                            }
                            return JSON.stringify(out);
                        })();
                        """.trimIndent()
                    ) { raw ->
                        if (finished.get()) return@evaluateJavascript
                        val parsed = parseJsSearchItems(raw)
                        if (parsed.isNotEmpty()) {
                            resultRef.set(parsed)
                            if (finished.compareAndSet(false, true)) {
                                val ck = CookieManager.getInstance().getCookie(BASE).orEmpty()
                                if (ck.isNotBlank()) Net.syncCookies("fanqienovel.com", ck)
                                CookieManager.getInstance().flush()
                                doneLatch.countDown()
                            }
                        } else if (attempts < 28) {
                            mainHandler.postDelayed(this, 300L)
                        } else if (finished.compareAndSet(false, true)) {
                            doneLatch.countDown()
                        }
                    }
                }
            }

            wv.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    // 注入 XHR/fetch 拦截，直接捕获 search_book 接口返回的完整书目元数据，减少二次 detail() 请求
                    view?.evaluateJavascript(
                        """
                        (function() {
                            if (window.__fqHooked) return;
                            window.__fqHooked = true;
                            window.__fqBooks = [];
                            function collectJson(txt) {
                                try {
                                    var j = JSON.parse(txt);
                                    var d = j && j.data || {};
                                    var list = d.search_book_data_list || d.book_data_list || [];
                                    for (var i = 0; i < list.length; i++) {
                                        var it = list[i] || {};
                                        var id = String(it.book_id || it.bookId || '');
                                        if (!id) continue;
                                        window.__fqBooks.push({
                                            id: id,
                                            name: String(it.book_name || it.bookName || ''),
                                            author: String(it.author || it.author_name || it.authorName || ''),
                                            cover: String(it.thumb_url || it.thumbUrl || it.audio_thumb_uri || ''),
                                            intro: String(it.book_abstract_v2 || it.abstract || it.bookAbstract || ''),
                                            kind: String(it.category || it.sub_info || ''),
                                            latest: String(it.last_chapter_title || it.lastChapterTitle || ''),
                                            words: Number(it.word_count || it.word_number || it.wordNumber || 0)
                                        });
                                    }
                                } catch (e) {}
                            }
                            var origFetch = window.fetch;
                            if (origFetch) {
                                window.fetch = function() {
                                    var url = String(arguments[0] || '');
                                    return origFetch.apply(this, arguments).then(function(resp) {
                                        if (url.indexOf('search_book') >= 0) {
                                            resp.clone().text().then(collectJson).catch(function(){});
                                        }
                                        return resp;
                                    });
                                };
                            }
                            var origOpen = XMLHttpRequest.prototype.open;
                            XMLHttpRequest.prototype.open = function(m, url) {
                                this.__fqUrl = String(url || '');
                                return origOpen.apply(this, arguments);
                            };
                            var origSend = XMLHttpRequest.prototype.send;
                            XMLHttpRequest.prototype.send = function() {
                                var xhr = this;
                                if (xhr.__fqUrl && xhr.__fqUrl.indexOf('search_book') >= 0) {
                                    xhr.addEventListener('load', function() { collectJson(xhr.responseText); });
                                }
                                return origSend.apply(this, arguments);
                            };
                        })();
                        """.trimIndent(),
                        null
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (finished.get()) return
                    if (!searchStarted.get() && url != null && !url.contains("/search/")) {
                        // 首页预热完成，等安全 SDK 初始化 ~2.2s 后再跳转搜索页
                        mainHandler.postDelayed({
                            if (!finished.get() && searchStarted.compareAndSet(false, true)) {
                                warmedUp.set(true)
                                wv.loadUrl(searchUrl)
                            }
                        }, 2200L)
                    } else if (url != null && url.contains("/search/")) {
                        searchStarted.set(true)
                        mainHandler.postDelayed(pollRunnable, 400L)
                    }
                }
            }

            if (needWarmup) {
                wv.loadUrl("$BASE/")
            } else {
                searchStarted.set(true)
                wv.loadUrl(searchUrl)
            }
        }

        try {
            doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            finished.set(true)
            mainHandler.post {
                runCatching {
                    webViewRef.getAndSet(null)?.apply {
                        stopLoading()
                        destroy()
                    }
                }
            }
        }
        return resultRef.get()
    }

    private fun parseJsSearchItems(raw: String?): List<SearchHitItem> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        val unquoted = if (raw.startsWith("\"") && raw.endsWith("\"")) {
            runCatching { JSONObject("{\"a\":$raw}").optString("a") }.getOrDefault(raw)
        } else raw
        val arr = runCatching { JSONArray(unquoted) }.getOrNull() ?: return emptyList()
        val out = ArrayList<SearchHitItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o != null) {
                val id = o.optString("id").trim()
                if (id.isBlank()) continue
                val words = o.optLong("words", 0L)
                val wordCount = if (words >= 10_000L) "${words / 10_000L}万字" else if (words > 0L) "${words}字" else ""
                var cover = o.optString("cover").trim()
                if (cover.startsWith("http://")) cover = "https://" + cover.removePrefix("http://")
                out.add(
                    SearchHitItem(
                        id = id,
                        name = decode(o.optString("name")),
                        author = decode(o.optString("author")),
                        cover = cover,
                        intro = decode(o.optString("intro")),
                        kind = decode(o.optString("kind")),
                        latest = decode(o.optString("latest")),
                        wordCount = wordCount,
                    )
                )
            } else {
                val id = arr.optString(i).trim()
                if (id.isNotBlank()) out.add(SearchHitItem(id = id))
            }
        }
        return out
    }
}
