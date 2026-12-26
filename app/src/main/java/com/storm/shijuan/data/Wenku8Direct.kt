package com.storm.shijuan.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 轻小说文库（Wenku8）官方整本直下与解包引擎：
 *  - 绕过源站网页端的 Cloudflare 5 秒盾与地区限制（如日本 IP / 机房 IP 拦截）
 *  - 支持主节点并发竞速（自定义反代 / 官方 node=1 / 内置加速节点）+ 自动取消慢节点 + 官方 node=2/3 容灾兜底
 *  - 本地磁盘长效持久化解包缓存（一次解包，全卷永久秒开）
 *  - 自动解包切分为独立章节并注入两级正文缓存（NovelContentCache）
 *  - 支持全卷目录生成与单章瞬时秒开
 */
object Wenku8Direct {

    private const val TAG = "Wenku8Direct"
    internal const val PRIMARY_TIMEOUT_SEC = 45L
    private const val PRIMARY_RACE_WAIT_MS = 48_000L
    private const val FALLBACK_TIMEOUT_SEC = 12L

    data class DownloadProgress(
        val aid: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
    )

    private val _downloadProgress = MutableStateFlow<DownloadProgress?>(null)
    val downloadProgress: StateFlow<DownloadProgress?> = _downloadProgress.asStateFlow()

    private var cacheDir: File? = null
    private var store: Store? = null

    private val raceThreadId = AtomicInteger(1)
    private val raceExecutor: ExecutorService = ThreadPoolExecutor(
        4,
        8,
        60L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        ThreadFactory { r ->
            Thread(r, "wenku8-race-${raceThreadId.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    ).apply {
        allowCoreThreadTimeOut(true)
    }

    internal data class UnpackedNovel(
        val url: String,
        val text: String,
        val pairs: List<Pair<Chapter, String>>,
        val elapsedMs: Long,
    )

    internal data class RaceOutcome(
        val winner: UnpackedNovel?,
        val lastError: String?,
    )

    fun init(context: Context, st: Store? = null) {
        cacheDir = context.cacheDir
        if (st != null) store = st
    }

    // 内存中保存 aid -> (章节名 -> 正文) 映射，确保即使 URL 形式不同也能按名称秒级匹配
    private val contentByNameMap = ConcurrentHashMap<String, String>()
    private val contentByUrlMap = ConcurrentHashMap<String, String>()
    private val contentByIndexMap = ConcurrentHashMap<String, String>()

    fun extractAid(url: String): Int? {
        val m = Regex("(?:/book/|/novel/\\d+/|id=|wenku8://)(\\d+)").find(url)
        return m?.groupValues?.get(1)?.toIntOrNull()
    }

    fun directUrl(aid: Int, node: Int = 1): String {
        return "https://dl.wenku8.com/down.php?type=utf8&node=$node&id=$aid"
    }

    internal fun buildPrimaryUrls(
        aid: Int,
        customProxy: String = store?.wenku8ProxyUrl().orEmpty(),
    ): List<String> {
        val urls = mutableListOf<String>()
        if (customProxy.isNotBlank()) {
            val proxyBase = customProxy.trim().trimEnd('/')
            if (proxyBase.contains("{id}")) {
                urls.add(proxyBase.replace("{id}", aid.toString()))
            } else if (proxyBase.contains("down.php")) {
                urls.add("$proxyBase?type=utf8&node=1&id=$aid")
            } else {
                urls.add("$proxyBase/down.php?type=utf8&node=1&id=$aid")
            }
        }
        urls.add(directUrl(aid, 1))
        urls.add("https://wenku8-proxy.us.ci/down.php?type=utf8&node=1&id=$aid")
        return urls.distinct()
    }

    internal fun validateAndParse(
        aid: Int,
        url: String,
        bytes: ByteArray?,
        elapsedMs: Long,
    ): Pair<UnpackedNovel?, String?> {
        if (bytes == null || bytes.size < 1000) {
            return null to "文库直连未返回有效数据(${bytes?.size ?: 0}B): $url"
        }
        val text = Exporter.decodeNovelBytes(bytes)
        if (text.length < 500 ||
            text.contains("<html", ignoreCase = true) ||
            text.contains("Just a moment", ignoreCase = true)
        ) {
            return null to "文库直连未返回合法小说文本(len=${text.length}): $url"
        }
        val pairs = parseTxt(aid, text)
        if (pairs.isEmpty()) {
            return null to "未能从文库文本中解析出章节列表: $url"
        }
        return UnpackedNovel(url = url, text = text, pairs = pairs, elapsedMs = elapsedMs) to null
    }

    internal fun raceCandidates(
        aid: Int,
        urls: List<String>,
        raceTimeoutMs: Long = PRIMARY_RACE_WAIT_MS,
        onCancelLosers: () -> Unit = {},
        fetcher: (url: String) -> ByteArray?,
    ): RaceOutcome {
        if (urls.isEmpty()) return RaceOutcome(null, "无可用下载节点")

        val claimed = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val winnerRef = AtomicReference<UnpackedNovel?>(null)
        val lastErrRef = AtomicReference<String?>(null)
        val remaining = AtomicInteger(urls.size)
        val doneLatch = CountDownLatch(1)

        fun cancelOnce() {
            if (cancelled.compareAndSet(false, true)) {
                runCatching { onCancelLosers() }
            }
        }

        val futures = urls.map { url ->
            raceExecutor.submit {
                val t0 = System.currentTimeMillis()
                try {
                    if (claimed.get()) return@submit
                    DevLog.d(TAG, "aid=$aid 节点尝试: $url")
                    val bytes = fetcher(url)
                    val elapsed = System.currentTimeMillis() - t0
                    if (claimed.get()) {
                        DevLog.d(TAG, "aid=$aid 节点已落后忽略: $url bytes=${bytes?.size ?: 0} (${elapsed}ms)")
                        return@submit
                    }
                    val (unpacked, errMsg) = validateAndParse(aid, url, bytes, elapsed)
                    if (unpacked != null) {
                        if (claimed.compareAndSet(false, true)) {
                            winnerRef.set(unpacked)
                            DevLog.d(
                                TAG,
                                "aid=$aid 并发竞速胜出: $url chapters=${unpacked.pairs.size} bytes=${bytes?.size ?: 0} (${elapsed}ms)"
                            )
                            cancelOnce()
                            doneLatch.countDown()
                        }
                    } else {
                        val msg = errMsg ?: "节点返回无效数据: $url"
                        lastErrRef.set(msg)
                        DevLog.e(TAG, "aid=$aid 节点失败: $msg (${elapsed}ms)")
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    val elapsed = System.currentTimeMillis() - t0
                    if (!claimed.get()) {
                        DevLog.d(TAG, "aid=$aid 节点已取消: $url (${elapsed}ms)")
                    }
                } catch (e: Throwable) {
                    val elapsed = System.currentTimeMillis() - t0
                    if (!claimed.get()) {
                        val msg = "节点异常(${e.javaClass.simpleName}: ${e.message}): $url"
                        lastErrRef.set(msg)
                        DevLog.e(TAG, "aid=$aid $msg (${elapsed}ms)", e)
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        doneLatch.countDown()
                    }
                }
            }
        }

        try {
            val finished = doneLatch.await(raceTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished && winnerRef.get() == null) {
                val msg = "文库主节点并发竞速超时(${raceTimeoutMs}ms)"
                lastErrRef.compareAndSet(null, msg)
                DevLog.e(TAG, "aid=$aid $msg")
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            lastErrRef.compareAndSet(null, "文库下载被中断")
            DevLog.e(TAG, "aid=$aid 并发竞速等待被中断")
        } finally {
            cancelOnce()
            for (f in futures) {
                if (!f.isDone) f.cancel(true)
            }
        }

        return RaceOutcome(winner = winnerRef.get(), lastError = lastErrRef.get())
    }

    private fun getLocalCacheFile(aid: Int): File {
        val baseDir = cacheDir ?: File(".")
        val dir = File(baseDir, "wenku8_books")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "wenku8_raw_$aid.txt")
    }

    private fun persistAndFinish(
        aid: Int,
        localFile: File,
        win: UnpackedNovel,
        totalElapsedMs: Long,
    ): Result<Toc> {
        runCatching {
            localFile.writeText(win.text, Charsets.UTF_8)
        }
        fillCache(aid, win.pairs)
        val chapters = win.pairs.map { it.first }
        DevLog.d(
            TAG,
            "aid=$aid 解包成功 winner=${win.url} chapters=${chapters.size} nodeMs=${win.elapsedMs}ms totalMs=${totalElapsedMs}ms"
        )
        runCatching { Log.i(TAG, "Successfully unpacked aid=$aid from ${win.url}, total chapters: ${chapters.size}") }
        return Result.success(Toc(chapters = chapters))
    }

    /**
     * 拉取文库官方全本并解包为目录（Toc）与正文缓存。
     * 策略：
     * 1. 优先读取磁盘长效持久化缓存（0ms 秒开）
     * 2. 主节点并发竞速（用户自定义代理 + 官方 node=1 + 内置 CF Pages 加速节点），任一胜出立即取消其余慢请求
     * 3. 主竞速全失败或超时后，顺序回退官方 node=2、node=3（单节点 12s 超时）
     * 4. 成功后写回磁盘持久化并注入两级正文缓存
     */
    fun fetchAndUnpack(aid: Int): Result<Toc> {
        val totalT0 = System.currentTimeMillis()
        val localFile = getLocalCacheFile(aid)
        if (localFile.exists() && localFile.length() > 1000) {
            val cachedResult = runCatching {
                val cachedText = localFile.readText(Charsets.UTF_8)
                if (cachedText.length > 500 && !cachedText.contains("<html", ignoreCase = true)) {
                    val pairs = parseTxt(aid, cachedText)
                    if (pairs.isNotEmpty()) {
                        fillCache(aid, pairs)
                        val chapters = pairs.map { it.first }
                        val elapsed = System.currentTimeMillis() - totalT0
                        DevLog.d(TAG, "aid=$aid 命中本地磁盘缓存 chapters=${chapters.size} (${elapsed}ms)")
                        runCatching { Log.i(TAG, "Loaded aid=$aid from local disk cache, total chapters: ${chapters.size}") }
                        Toc(chapters = chapters)
                    } else null
                } else null
            }.getOrNull()
            if (cachedResult != null) {
                return Result.success(cachedResult)
            }
        }

        // 主节点并发竞速（去重）：自定义代理 + directUrl(aid, 1) + 内置加速节点
        val primaryUrls = buildPrimaryUrls(aid)
        val raceTag = "wenku8_race_${aid}_${System.nanoTime()}"
        DevLog.d(TAG, "aid=$aid 启动主节点并发竞速 candidates=${primaryUrls.size} tag=$raceTag")

        val maxDownloaded = AtomicLong(0L)
        _downloadProgress.value = DownloadProgress(aid = aid, downloadedBytes = 0L, totalBytes = -1L)
        val reportProgress: (Long, Long) -> Unit = { downloaded, total ->
            var cur = maxDownloaded.get()
            while (downloaded > cur) {
                if (maxDownloaded.compareAndSet(cur, downloaded)) {
                    _downloadProgress.value = DownloadProgress(aid = aid, downloadedBytes = downloaded, totalBytes = total)
                    break
                }
                cur = maxDownloaded.get()
            }
        }

        try {
            val raceOutcome = raceCandidates(
                aid = aid,
                urls = primaryUrls,
                raceTimeoutMs = PRIMARY_RACE_WAIT_MS,
                onCancelLosers = { Net.cancelByTag(raceTag) },
                fetcher = { u ->
                    Net.getBytes(
                        url = u,
                        referer = "https://www.wenku8.net/",
                        timeoutSec = PRIMARY_TIMEOUT_SEC,
                        tag = raceTag,
                        onProgress = reportProgress,
                    )
                },
            )

            raceOutcome.winner?.let { win ->
                return persistAndFinish(aid, localFile, win, System.currentTimeMillis() - totalT0)
            }

            if (Thread.currentThread().isInterrupted) {
                return Result.failure(Exception(raceOutcome.lastError ?: "轻小说文库下载被中断"))
            }

            // 主竞速全失败/超时后，依次回退官方 node=2、node=3（12s 超时）
            val fallbackUrls = listOf(directUrl(aid, 2), directUrl(aid, 3)).filter { it !in primaryUrls }
            var lastErrorMsg = raceOutcome.lastError
            for (u in fallbackUrls) {
                if (Thread.currentThread().isInterrupted) break
                val t0 = System.currentTimeMillis()
                DevLog.d(TAG, "aid=$aid 兜底节点尝试: $u (timeout=${FALLBACK_TIMEOUT_SEC}s)")
                val bytes = Net.getBytes(
                    url = u,
                    referer = "https://www.wenku8.net/",
                    timeoutSec = FALLBACK_TIMEOUT_SEC,
                    onProgress = { downloaded, total ->
                        _downloadProgress.value = DownloadProgress(aid = aid, downloadedBytes = downloaded, totalBytes = total)
                    },
                )
                val elapsed = System.currentTimeMillis() - t0
                val (unpacked, errMsg) = validateAndParse(aid, u, bytes, elapsed)
                if (unpacked != null) {
                    DevLog.d(
                        TAG,
                        "aid=$aid 兜底节点成功: $u chapters=${unpacked.pairs.size} bytes=${bytes?.size ?: 0} (${elapsed}ms)"
                    )
                    return persistAndFinish(aid, localFile, unpacked, System.currentTimeMillis() - totalT0)
                } else {
                    lastErrorMsg = errMsg ?: "兜底节点失败: $u"
                    DevLog.e(TAG, "aid=$aid 兜底节点失败: $lastErrorMsg (${elapsed}ms)")
                }
            }

            val finalErr = lastErrorMsg ?: "轻小说文库所有下载节点均不可用"
            DevLog.e(TAG, "aid=$aid 所有下载节点均失败 (${System.currentTimeMillis() - totalT0}ms): $finalErr")
            return Result.failure(Exception(finalErr))
        } finally {
            if (_downloadProgress.value?.aid == aid) {
                _downloadProgress.value = null
            }
        }
    }

    private fun fillCache(aid: Int, pairs: List<Pair<Chapter, String>>) {
        for ((ch, content) in pairs) {
            contentByUrlMap[ch.url] = content
            val nameKey = "${aid}_${normalizeName(ch.name)}"
            contentByNameMap[nameKey] = content
            contentByIndexMap["${aid}_${ch.index}"] = content
            NovelContentCache.put("wenku8", ch.url, content)
        }
    }

    /**
     * 获取某一章的正文（优先查内存、次查 NovelContentCache，若未解包则触发整本直下）
     */
    fun getChapterContent(aid: Int, chapter: Chapter): String? {
        val nameKey = "${aid}_${normalizeName(chapter.name)}"
        val isIllustChapter = chapter.name.contains("插图") || chapter.name.contains("插画") ||
            chapter.name.contains("彩页") || chapter.name.contains("彩图")

        // 1. 按具体 URL 查询
        contentByUrlMap[chapter.url]?.let { if (it.isNotBlank()) return it }
        NovelContentCache.get("wenku8", chapter.url)?.let { if (it.isNotBlank()) return it }

        // 2. 按 aid + 章节名/索引查询
        contentByNameMap[nameKey]?.let { if (it.isNotBlank()) return it }
        contentByIndexMap["${aid}_${chapter.index}"]?.let { if (it.isNotBlank()) return it }

        // 3. 内存与缓存均未命中 → 触发整本拉取解包（优先走本地持久化磁盘）
        val unpackRes = fetchAndUnpack(aid)
        if (unpackRes.isSuccess) {
            contentByUrlMap[chapter.url]?.let { if (it.isNotBlank()) return it }
            contentByNameMap[nameKey]?.let { if (it.isNotBlank()) return it }
            // 按索引相近或匹配章节
            val found = unpackRes.getOrNull()?.chapters?.firstOrNull {
                normalizeName(it.name) == normalizeName(chapter.name) || it.name.contains(chapter.name) || chapter.name.contains(it.name)
            }
            if (found != null) {
                val matched = contentByUrlMap[found.url]
                if (!matched.isNullOrBlank()) {
                    NovelContentCache.put("wenku8", chapter.url, matched)
                    return matched
                }
            }
        }

        // 4. 若为插图章节（官方 TXT 中插图章节正文为空），自动从文库网页拉取该卷插图图片
        if (isIllustChapter) {
            val illust = fetchIllustrations(aid, chapter.name, chapter.volume)
            if (!illust.isNullOrBlank()) {
                contentByUrlMap[chapter.url] = illust
                contentByNameMap[nameKey] = illust
                NovelContentCache.put("wenku8", chapter.url, illust)
                return illust
            }
        }

        return null
    }

    /**
     * 智能在线抓取文库8对应卷或插图章节的插图大图
     */
    fun fetchIllustrations(aid: Int, chapterName: String, volumeName: String = ""): String? {
        val gid = aid / 1000
        val bases = listOf("https://www.wenku8.cc", "https://www.wenku8.net")
        val volKey = volumeName.trim().ifBlank {
            val m = Regex("(第[一二三四五六七八九十百千万\\d]+[卷部篇集])").find(chapterName)
            m?.groupValues?.get(1).orEmpty()
        }

        for (base in bases) {
            val tocUrl = "$base/novel/$gid/$aid/index.htm"
            val resp = Net.get(tocUrl, charset = "gbk", referer = "$base/book/$aid.htm", useCache = true)
            if (!resp.ok) continue
            val doc = Rules.parse(resp.body)
            var curVol = ""
            var targetHref = ""
            for (td in doc.select("td")) {
                if (td.hasClass("vcss")) {
                    curVol = td.text().trim()
                }
                val a = td.selectFirst("a") ?: continue
                val title = a.text().trim()
                val href = a.attr("href").trim()
                val isIllust = title.contains("插图") || title.contains("插画") || title.contains("彩")
                val volMatch = volKey.isBlank() || curVol.contains(volKey) || volKey.contains(curVol)
                if (isIllust && volMatch) {
                    targetHref = href
                    break
                }
            }
            // 若按卷没匹配到，退化为只要匹配到包含插图的章节即可
            if (targetHref.isBlank()) {
                for (a in doc.select("a[href]")) {
                    val title = a.text().trim()
                    if (title.contains("插图") || title.contains("插画") || title.contains("彩")) {
                        targetHref = a.attr("href").trim()
                        break
                    }
                }
            }
            if (targetHref.isNotBlank()) {
                val chUrl = Rules.absUrl("$base/novel/$gid/$aid/", targetHref)
                val chResp = Net.get(chUrl, charset = "gbk", referer = tocUrl, useCache = true)
                if (chResp.ok) {
                    val chDoc = Rules.parse(chResp.body)
                    val imgs = mutableListOf<String>()
                    for (img in chDoc.select("img")) {
                        val src = img.attr("src").ifBlank { img.attr("data-src") }.trim()
                        if (src.isNotBlank() && !src.startsWith("data:")) {
                            val full = Rules.absUrl(chUrl, src)
                            imgs.add(Rules.upgradeWenku8Image(full))
                        }
                    }
                    if (imgs.isNotEmpty()) {
                        val sb = StringBuilder()
                        sb.append(chapterName).append("\n\n")
                        for (u in imgs.distinct()) {
                            sb.append("<!--image-->").append(u).append("<!--image-->\n")
                        }
                        return sb.toString().trim()
                    }
                }
            }
        }
        return null
    }

    private fun normalizeName(name: String): String {
        return name.replace(Regex("[\\s\\t\\r\\n　]+"), "").trim()
    }

    fun parseTxt(aid: Int, text: String): List<Pair<Chapter, String>> {
        val lines = text.split("\r\n", "\n")
        val chapters = mutableListOf<Pair<Chapter, String>>()

        val chRegex = Regex(
            "^(?:" +
                "(?:第\\s*[一二三四五六七八九十百千万\\d]+\\s*[卷部篇集]\\s*)?第\\s*[一二三四五六七八九十百千万\\d]+\\s*[章节回话].*" +
                "|第\\s*[一二三四五六七八九十百千万\\d]+\\s*[卷部篇集].*" +
                "|序[曲章]?.*|尾声.*|终章.*|后记.*|插图.*|插画.*|番外.*|引子.*|幕间.*" +
                ")$"
        )
        val volRegex = Regex("^(第[一二三四五六七八九十百千万\\d]+[卷部篇集])")

        var curTitle = ""
        var curVol = ""
        val curLines = mutableListOf<String>()
        var chapterIndex = 0

        fun flush() {
            if (curTitle.isNotBlank()) {
                val chContent = curLines.joinToString("\n").trim()
                if (chContent.isBlank() && volRegex.matches(curTitle) && !curTitle.contains("章") && !curTitle.contains("话")) {
                    curLines.clear()
                    return
                }
                val chUrl = "wenku8://$aid/chapter_$chapterIndex"
                val chapter = Chapter(
                    name = curTitle,
                    url = chUrl,
                    index = chapterIndex,
                    volume = curVol
                )
                chapters.add(chapter to chContent)
                curLines.clear()
                chapterIndex++
            }
        }

        for (i in lines.indices) {
            val line = lines[i]
            val s = line.trim()
            // 过滤文库头部横幅和小说名
            if (i < 6 && (s.contains("WenKu8", ignoreCase = true) || (s.startsWith("<") && s.endsWith(">")))) {
                continue
            }
            if (s.isNotEmpty() && s.length <= 45 && chRegex.matches(s)) {
                flush()
                curTitle = s
                val m = volRegex.find(s)
                if (m != null) {
                    curVol = m.groupValues[1]
                }
            } else {
                if (curTitle.isNotBlank()) {
                    curLines.add(line)
                }
            }
        }
        flush()

        return chapters
    }
}
