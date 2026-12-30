package com.storm.shijuan.data.source.comic

import com.storm.shijuan.data.core.DevLog
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.source.novel.NovelAliasHelper
import com.storm.shijuan.data.source.novel.SourceHealthReporter
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit


object ComicRepo {

    val sources: List<ComicSource> get() = com.storm.shijuan.data.source.SourcePackBridge.builtinComicSources()

    val localSource: ComicSource = LocalComicSource()

    fun source(id: String): ComicSource = when (id) {
        "local" -> localSource
        else -> com.storm.shijuan.data.source.SourcePackBridge.extraComicSource(id)
            ?: sources.firstOrNull { it.id == id }
            ?: sources.firstOrNull()
            ?: localSource
    }

    fun byIdOrNull(id: String): ComicSource? = when (id) {
        "local" -> localSource
        else -> com.storm.shijuan.data.source.SourcePackBridge.extraComicSource(id)
            ?: sources.firstOrNull { it.id == id }
    }

    val pool = Executors.newFixedThreadPool(8)
    private val failedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun markFailed(sourceId: String, durationMs: Long = 20 * 1000L) {
        failedUntil[sourceId] = System.currentTimeMillis() + durationMs
    }

    fun isBlacklisted(sourceId: String): Boolean {
        val until = failedUntil[sourceId] ?: return false
        if (System.currentTimeMillis() > until) {
            failedUntil.remove(sourceId)
            return false
        }
        return true
    }

    /** 热门：按源并发取首页 */
    fun home(sourceId: String): List<Comic> = source(sourceId).home()

    /**
     * 多源搜索：每个源并发跑，返回每个源各自的结果和状态。
     * 支持别名自动扩充（如 "古见同学有社交障碍" 自动扩展并检索 "古见同学有交流障碍症" / "古见同学"），
     * 并按相关度智能排序，单个源超时/失败不影响其它源。
     */
    fun searchAll(
        keyword: String,
        ids: List<String> = emptyList(),
        onHit: ((ComicHit) -> Unit)? = null,
    ): List<ComicHit> {
        val targetIds = ids.ifEmpty { sources.map { it.id } }
        val extra = com.storm.shijuan.data.source.SourcePackBridge.extraComicSource("jm")
        val allSourcesMap = (if (extra != null) sources + extra else sources).associateBy { it.id }
        val picked = targetIds.mapNotNull { allSourcesMap[it] }.filter { !isBlacklisted(it.id) }
        if (picked.isEmpty()) return emptyList()
        val deadline = System.currentTimeMillis() + 6000L
        val candidates = NovelAliasHelper.expandQueries(keyword)

        val results = java.util.Collections.synchronizedList(ArrayList<ComicHit>())
        val jobs = picked.map { src ->
            val t0 = System.currentTimeMillis()
            pool.submit(Callable {
                val hit = runCatching {
                    var list = src.search(keyword)
                    // 仅当原词搜空且有别名时才轻量尝试 1 个别名，绝不串行多轮拖慢整体速度
                    if (list.isEmpty() && candidates.size > 1) {
                        val alt = candidates[1]
                        val more = runCatching { src.search(alt) }.getOrDefault(emptyList())
                        if (more.isNotEmpty()) {
                            list = more
                        }
                    }
                    list.sortedByDescending { NovelAliasHelper.matchScore(it.name, it.author, keyword) }
                }.fold(
                    onSuccess = { ComicHit(src.id, src.name, it, true, System.currentTimeMillis() - t0) },
                    onFailure = {
                        val msg = it.message ?: "失败"
                        if (msg.contains("502") || msg.contains("504") || msg.contains("拒绝")) {
                            markFailed(src.id, 20_000L)
                        }
                        ComicHit(
                            src.id, src.name, emptyList(), false,
                            System.currentTimeMillis() - t0,
                            msg,
                        )
                    },
                )
                results.add(hit)
                SourceHealthReporter.record(
                    sourceId = hit.sourceId,
                    stage = "search",
                    ok = hit.ok,
                    latencyMs = hit.ms,
                    errorMsg = hit.error,
                )
                DevLog.d("ComicSearch", "[${hit.sourceId}/${hit.sourceName}] ok=${hit.ok} count=${hit.list.size} ms=${hit.ms} err=${hit.error}")
                onHit?.invoke(hit)
                hit
            })
        }
        for (i in jobs.indices) {
            val f = jobs[i]
            val remainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            runCatching {
                f.get(remainingMs, TimeUnit.MILLISECONDS)
            }.onFailure {
                f.cancel(true)
            }
        }
        jobs.forEach { if (!it.isDone) runCatching { it.cancel(true) } }
        return results.toList().sortedByDescending { it.list.size }
    }

    /** 把多个源的结果交替合并去重（避免单一源霸屏），并根据搜索词相关度智能置顶 */
    private val COMIC_NORM_REGEX = Regex("[\\s·:：\\-—_()（）\\[\\]]")
    private val CHAP_NUM_DI_REGEX = Regex("""第\s*(\d+(?:\.\d+)?)\s*[话回章节卷]""")
    private val CHAP_NUM_UNIT_REGEX = Regex("""(\d+(?:\.\d+)?)\s*[话回章节卷]""")
    private val CHAP_NUM_PURE_REGEX = Regex("""^\s*(\d+(?:\.\d+)?)\s*$""")

    fun merge(hits: List<ComicHit>, keyword: String = ""): List<Comic> {
        val out = ArrayList<Comic>()
        val seen = HashSet<String>()
        val priorityOrder = sources.mapIndexed { idx, s -> s.id to idx }.toMap()
        val orderedHits = hits.sortedBy { priorityOrder[it.sourceId] ?: 99 }
        val maxLen = orderedHits.maxOfOrNull { it.list.size } ?: 0
        for (i in 0 until maxLen) {
            for (h in orderedHits) {
                val c = h.list.getOrNull(i) ?: continue
                val normName = c.name.replace(COMIC_NORM_REGEX, "").lowercase()
                val normAuthor = c.author.replace(COMIC_NORM_REGEX, "").lowercase()
                val key = if (normAuthor.isNotBlank()) "$normName|$normAuthor" else normName
                if (normName.isBlank() || !seen.add(key)) continue
                out.add(c)
            }
        }
        if (keyword.isNotBlank()) {
            return out.sortedByDescending { NovelAliasHelper.matchScore(it.name, it.author, keyword) }
        }
        return out
    }

    fun detail(comic: Comic): Comic = source(comic.sourceId).detail(comic)

    /**
     * 获取详情与章节目录；当原漫画源因版权隐藏/下架返回 0 话时，自动跨源检索同名作品并无缝切换目录。
     * 返回 Triple(最终 Comic, 章节列表, 是否已自动换源)。
     */
    fun detailAndChaptersWithFallback(comic: Comic): Triple<Comic, List<ComicChapter>, Boolean> {
        val primaryDetail = runCatching { detail(comic) }.getOrDefault(comic)
        val primaryChaptersRes = runCatching { chapters(comic) }
        val primaryChapters = primaryChaptersRes.getOrNull().orEmpty()
        if (primaryChapters.isNotEmpty()) {
            return Triple(primaryDetail, primaryChapters, false)
        }
        if (comic.sourceId in listOf("jm", "local") || comic.name.isBlank()) {
            throw primaryChaptersRes.exceptionOrNull()
                ?: IllegalStateException("该漫画在源站已下架或暂无章节，请切换其他漫画源")
        }
        val priorityOrder = sources.mapIndexed { idx, s -> s.id to idx }.toMap()
        val otherIds = sources.map { it.id }.filter { it != comic.sourceId }
        val hits = runCatching { searchAll(comic.name, otherIds) }.getOrDefault(emptyList())
        val candidates = hits
            .filter { it.ok }
            .flatMap { it.list }
            .map { cand -> cand to NovelAliasHelper.matchScore(cand.name, cand.author, comic.name) }
            .filter { it.second >= 1.5 }
            .sortedWith(
                compareByDescending<Pair<Comic, Double>> { it.second }
                    .thenBy { priorityOrder[it.first.sourceId] ?: 99 }
            )
            .map { it.first }
            .take(4)

        for (cand in candidates) {
            val altChapters = runCatching { chapters(cand) }.getOrNull().orEmpty()
            if (altChapters.isNotEmpty()) {
                val altDetail = runCatching { detail(cand) }.getOrDefault(cand)
                DevLog.d("ComicToc", "[${comic.name}] 原源 ${comic.sourceId} 0话，已自动换源至 ${cand.sourceId} (${altChapters.size}话)")
                return Triple(altDetail, altChapters, true)
            }
        }
        throw primaryChaptersRes.exceptionOrNull()
            ?: IllegalStateException("该漫画在源站已下架或暂无章节，请切换其他漫画源")
    }

    fun chapters(comic: Comic): List<ComicChapter> {
        val t0 = System.currentTimeMillis()
        val raw = try {
            source(comic.sourceId).chapters(comic)
        } catch (t: Throwable) {
            val friendly = Net.friendlyError(t)
            val msg = if (friendly.isNotBlank() && friendly != t.message) friendly else (t.message.orEmpty().ifBlank { "获取漫画章节失败，请尝试切换漫画源" })
            SourceHealthReporter.record(comic.sourceId, "toc", false, System.currentTimeMillis() - t0, errorMsg = msg)
            DevLog.e("ComicToc", "[${comic.sourceId}/${comic.name}] 获取章节失败: $msg", t)
            throw IllegalStateException(msg, t)
        }
        val normalized = normalizeChapters(raw)
        SourceHealthReporter.record(
            comic.sourceId,
            "toc",
            normalized.isNotEmpty(),
            System.currentTimeMillis() - t0,
            errorMsg = if (normalized.isEmpty()) "漫画目录为空" else "",
        )
        DevLog.d("ComicToc", "[${comic.sourceId}/${comic.name}] 获取章节成功: ${normalized.size}话")
        return normalized.mapIndexed { i, ch -> ch.copy(index = i) }
    }

    /**
     * 智能章节目录归一化：
     * 1. 链接排重
     * 2. 智能检测是否整体倒序（若源站以最新话排在首位，智能纠偏为从第 1 话至最新话的正序排列）
     */
    fun normalizeChapters(raw: List<ComicChapter>): List<ComicChapter> {
        if (raw.size <= 1) return raw
        val distinct = raw.distinctBy { it.url }
        if (distinct.size <= 1) return distinct

        val shouldReverse = if (distinct.size <= 5) {
            val firstNum = distinct.firstNotNullOfOrNull { extractChapterNumber(it.name) }
            val lastNum = distinct.asReversed().firstNotNullOfOrNull { extractChapterNumber(it.name) }
            firstNum != null && lastNum != null && firstNum > lastNum
        } else {
            val headNums = distinct.take(5).mapNotNull { extractChapterNumber(it.name) }
            val tailNums = distinct.takeLast(5).mapNotNull { extractChapterNumber(it.name) }
            if (headNums.isNotEmpty() && tailNums.isNotEmpty()) {
                val headAvg = headNums.average()
                val tailAvg = tailNums.average()
                headAvg > tailAvg && (headAvg - tailAvg) >= 2.0
            } else {
                false
            }
        }

        return if (shouldReverse) distinct.reversed() else distinct
    }

    private fun extractChapterNumber(name: String): Double? {
        CHAP_NUM_DI_REGEX.find(name)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return it }
        CHAP_NUM_UNIT_REGEX.find(name)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return it }
        val m3 = CHAP_NUM_PURE_REGEX.find(name)?.groupValues?.get(1)?.toDoubleOrNull()
        if (m3 != null) {
            if (m3 in 1900.0..2100.0) return null
            return m3
        }
        return null
    }

    /** 这一话的图地址列表：留几话在内存里，来回翻话不用重新请求 */
    private val pagesCache = object : LinkedHashMap<String, ComicPages>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ComicPages>?): Boolean = size > 8
    }

    private val prefetchPool = Executors.newFixedThreadPool(2)

    fun pages(comic: Comic, chapter: ComicChapter): ComicPages {
        val key = comic.sourceId + "|" + comic.url + "|" + chapter.url
        synchronized(pagesCache) { pagesCache[key] }?.let { return it }
        val t0 = System.currentTimeMillis()
        var lastErr: Throwable? = null
        for (attempt in 1..2) {
            try {
                val got = source(comic.sourceId).pages(comic, chapter)
                if (got.images.isNotEmpty()) {
                    synchronized(pagesCache) { pagesCache[key] = got }
                    SourceHealthReporter.record(comic.sourceId, "content", true, System.currentTimeMillis() - t0)
                    return got
                }
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < 2) {
                    try { Thread.sleep(300L) } catch (_: InterruptedException) {}
                }
            }
        }
        val msg = lastErr?.let {
            val f = Net.friendlyError(it)
            if (f.isNotBlank() && f != it.message) f else it.message
        }?.ifBlank { null } ?: "漫画章节加载失败，请检查网络或切换漫画源"
        SourceHealthReporter.record(comic.sourceId, "content", false, System.currentTimeMillis() - t0, errorMsg = msg)
        throw IllegalStateException(msg, lastErr)
    }

    /** 后台把下一话的图地址先拿回来，翻页时就少等一次往返 */
    fun prefetchPages(comic: Comic, chapter: ComicChapter?) {
        chapter ?: return
        val key = comic.sourceId + "|" + comic.url + "|" + chapter.url
        synchronized(pagesCache) { if (pagesCache.containsKey(key)) return }
        runCatching { prefetchPool.execute { runCatching { pages(comic, chapter) } } }
    }

    fun imageHeaders(comic: Comic? = null): Map<String, String> =
        if (comic == null) sources.first().headers() else source(comic.sourceId).headers()
}
