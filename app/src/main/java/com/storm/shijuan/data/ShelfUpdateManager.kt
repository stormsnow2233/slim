package com.storm.shijuan.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.storm.shijuan.MainActivity
import com.storm.shijuan.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** 章节指纹：用于检测章节数量未变但最新章被替换/修订的情况 */
data class ChapterFingerprint(
    val chapterUrl: String,
    val chapterTitle: String,
    val index: Int,
) {
    val isValid: Boolean
        get() = index >= 0 && (chapterUrl.isNotBlank() || chapterTitle.isNotBlank())

    /** 同一位置的最新章 URL 或标题发生变化时判定为章节修订/替换 */
    fun hasContentChangeFrom(previous: ChapterFingerprint?): Boolean {
        if (previous == null || !isValid || !previous.isValid) return false
        if (index != previous.index) return false
        val urlChanged = chapterUrl.isNotBlank() && previous.chapterUrl.isNotBlank() &&
            chapterUrl.trim() != previous.chapterUrl.trim()
        val titleChanged = chapterTitle.isNotBlank() && previous.chapterTitle.isNotBlank() &&
            chapterTitle.trim() != previous.chapterTitle.trim()
        return urlChanged || titleChanged
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("chapterUrl", chapterUrl)
        put("chapterTitle", chapterTitle)
        put("index", index)
    }

    companion object {
        fun fromJson(o: JSONObject?): ChapterFingerprint? {
            if (o == null) return null
            val url = o.optString("chapterUrl").trim()
            val title = o.optString("chapterTitle").trim()
            val idx = o.optInt("index", -1)
            if (idx < 0 || (url.isBlank() && title.isBlank())) return null
            return ChapterFingerprint(chapterUrl = url, chapterTitle = title, index = idx)
        }
    }
}

/** 单本书架作品的新章节更新追踪状态 */
data class ShelfUpdateRecord(
    val key: String,              // "novel|<sourceId>|<url>" or "comic|<sourceId>|<url>"
    val isComic: Boolean,
    val sourceId: String,
    val url: String,
    val name: String,
    val baselineCount: Int,       // 已读或已确认的基线章节数
    val latestCount: Int,         // 最新探测到的总章节数
    val latestChapterName: String = "",
    val lastCheckedAt: Long = 0L,
    val lastUpdatedAt: Long = 0L,
    val notifiedCount: Int = 0,   // 已发送过通知时的 latestCount（防重复轰炸）
    val latestFingerprint: ChapterFingerprint? = null,
    val hasRevision: Boolean = false,
) {
    /** 未看的新更新章节数 */
    val unreadCount: Int
        get() = (latestCount - baselineCount).coerceAtLeast(0)

    /** 是否有未看新章或最新章修订 */
    val hasAnyUpdate: Boolean
        get() = unreadCount > 0 || hasRevision

    /** 书架封面展示文案：更新了X章 / 更新了X话 / 最新章已更新 */
    fun badgeText(): String {
        val n = unreadCount
        if (n > 0) return "更新了${n}${if (isComic) "话" else "章"}"
        if (hasRevision) return if (isComic) "最新话已更新" else "最新章已更新"
        return ""
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("isComic", isComic)
        put("sourceId", sourceId)
        put("url", url)
        put("name", name)
        put("baselineCount", baselineCount)
        put("latestCount", latestCount)
        put("latestChapterName", latestChapterName)
        put("lastCheckedAt", lastCheckedAt)
        put("lastUpdatedAt", lastUpdatedAt)
        put("notifiedCount", notifiedCount)
        latestFingerprint?.let { put("latestFingerprint", it.toJson()) }
        put("hasRevision", hasRevision)
    }

    companion object {
        fun keyOf(url: String, sourceId: String, isComic: Boolean): String =
            "${if (isComic) "comic" else "novel"}|${sourceId.trim()}|${url.trim()}"

        fun fromJson(o: JSONObject): ShelfUpdateRecord? {
            val url = o.optString("url").trim()
            if (url.isBlank()) return null
            val isComic = o.optBoolean("isComic", false)
            val sourceId = o.optString("sourceId").trim()
            val key = o.optString("key").trim().ifBlank { keyOf(url, sourceId, isComic) }
            return ShelfUpdateRecord(
                key = key,
                isComic = isComic,
                sourceId = sourceId,
                url = url,
                name = o.optString("name").trim(),
                baselineCount = o.optInt("baselineCount", 0).coerceAtLeast(0),
                latestCount = o.optInt("latestCount", 0).coerceAtLeast(0),
                latestChapterName = o.optString("latestChapterName").trim(),
                lastCheckedAt = o.optLong("lastCheckedAt", 0L),
                lastUpdatedAt = o.optLong("lastUpdatedAt", 0L),
                notifiedCount = o.optInt("notifiedCount", 0).coerceAtLeast(0),
                latestFingerprint = ChapterFingerprint.fromJson(o.optJSONObject("latestFingerprint")),
                hasRevision = o.optBoolean("hasRevision", false),
            )
        }

        fun mapToJson(map: Map<String, ShelfUpdateRecord>): String {
            val arr = JSONArray()
            map.values.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun mapFromJson(raw: String?): LinkedHashMap<String, ShelfUpdateRecord> {
            val out = LinkedHashMap<String, ShelfUpdateRecord>()
            if (raw.isNullOrBlank()) return out
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val rec = arr.optJSONObject(i)?.let { fromJson(it) } ?: continue
                    out[rec.key] = rec
                }
            }
            return out
        }
    }
}

/** 书架更新计算纯逻辑（无 Android 依赖，便于单元测试） */
object ShelfUpdateLogic {

    /**
     * 拉取到远端最新目录章节数与最新章指纹后，计算更新记录以及是否应触发系统通知。
     * - 章节数增长：更新未看数并按需触发系统通知
     * - 章节数未变但最新章 URL 或标题变化：更新内部指纹并点亮书架修订角标，不弹系统通知（避免误打扰）
     */
    fun onRemoteChaptersChecked(
        existing: ShelfUpdateRecord?,
        isComic: Boolean,
        sourceId: String,
        url: String,
        name: String,
        knownLocalCount: Int,
        currentReadCount: Int,
        remoteCount: Int,
        latestChapterName: String,
        nowMs: Long,
        allowNotify: Boolean = true,
        latestFingerprint: ChapterFingerprint? = null,
    ): Pair<ShelfUpdateRecord?, Boolean> {
        if (remoteCount <= 0) return existing to false
        val key = ShelfUpdateRecord.keyOf(url, sourceId, isComic)

        if (existing == null) {
            val initBase = maxOf(knownLocalCount, currentReadCount)
            if (initBase <= 0) {
                // 首次建立基线，不误报整本为未看更新
                val rec = ShelfUpdateRecord(
                    key = key,
                    isComic = isComic,
                    sourceId = sourceId,
                    url = url,
                    name = name,
                    baselineCount = remoteCount,
                    latestCount = remoteCount,
                    latestChapterName = latestChapterName,
                    lastCheckedAt = nowMs,
                    lastUpdatedAt = 0L,
                    notifiedCount = remoteCount,
                    latestFingerprint = latestFingerprint,
                    hasRevision = false,
                )
                return rec to false
            }
            val unread = (remoteCount - initBase).coerceAtLeast(0)
            val shouldNotify = allowNotify && unread > 0
            val rec = ShelfUpdateRecord(
                key = key,
                isComic = isComic,
                sourceId = sourceId,
                url = url,
                name = name,
                baselineCount = if (unread > 0) initBase else maxOf(initBase, remoteCount),
                latestCount = maxOf(initBase, remoteCount),
                latestChapterName = latestChapterName,
                lastCheckedAt = nowMs,
                lastUpdatedAt = if (unread > 0) nowMs else 0L,
                notifiedCount = if (shouldNotify) remoteCount else initBase,
                latestFingerprint = latestFingerprint,
                hasRevision = false,
            )
            return rec to shouldNotify
        }

        val effectiveBase = maxOf(existing.baselineCount, currentReadCount)
        val newLatest = maxOf(existing.latestCount, remoteCount, effectiveBase)
        val hasGrowth = newLatest > existing.latestCount
        val unreadNow = (newLatest - effectiveBase).coerceAtLeast(0)
        val hasRevisionChange = !hasGrowth &&
            remoteCount == existing.latestCount &&
            latestFingerprint != null &&
            latestFingerprint.hasContentChangeFrom(existing.latestFingerprint)
        val nextRevision = when {
            hasGrowth -> false
            hasRevisionChange -> true
            else -> existing.hasRevision
        }
        val nextFingerprint = when {
            hasGrowth || hasRevisionChange -> latestFingerprint ?: existing.latestFingerprint
            existing.latestFingerprint == null -> latestFingerprint
            else -> existing.latestFingerprint
        }
        // 仅在新增章节时触发系统通知；最新章修订仅更新内部指纹与书架标记，不弹通知
        val shouldNotify = allowNotify && unreadNow > 0 && newLatest > existing.notifiedCount
        val rec = existing.copy(
            name = name.ifBlank { existing.name },
            baselineCount = effectiveBase,
            latestCount = newLatest,
            latestChapterName = if (hasGrowth || hasRevisionChange || existing.latestChapterName.isBlank()) {
                latestChapterName.ifBlank { existing.latestChapterName }
            } else {
                existing.latestChapterName
            },
            lastCheckedAt = nowMs,
            lastUpdatedAt = if ((hasGrowth && unreadNow > 0) || hasRevisionChange) nowMs else existing.lastUpdatedAt,
            notifiedCount = if (shouldNotify) newLatest else maxOf(existing.notifiedCount, effectiveBase),
            latestFingerprint = nextFingerprint,
            hasRevision = nextRevision,
        )
        return rec to shouldNotify
    }

    /** 用户阅读到某章时推进基线：每看一章未看更新数减 1，读到最新章自动清零恢复原边框 */
    fun onChapterRead(
        existing: ShelfUpdateRecord?,
        isComic: Boolean,
        sourceId: String,
        url: String,
        name: String,
        chapterIndex: Int,
        totalChapters: Int,
    ): ShelfUpdateRecord? {
        val readCount = (chapterIndex + 1).coerceAtLeast(1)
        val reachedEnd = totalChapters > 0 && chapterIndex >= totalChapters - 1
        if (existing == null) {
            if (totalChapters <= 0) return null
            val base = maxOf(totalChapters, readCount)
            return ShelfUpdateRecord(
                key = ShelfUpdateRecord.keyOf(url, sourceId, isComic),
                isComic = isComic,
                sourceId = sourceId,
                url = url,
                name = name,
                baselineCount = base,
                latestCount = base,
                notifiedCount = base,
                hasRevision = false,
            )
        }
        val newBase = if (reachedEnd) {
            maxOf(existing.baselineCount, existing.latestCount, totalChapters, readCount)
        } else {
            maxOf(existing.baselineCount, readCount)
        }
        val newLatest = maxOf(existing.latestCount, totalChapters, newBase)
        return existing.copy(
            name = name.ifBlank { existing.name },
            baselineCount = newBase,
            latestCount = newLatest,
            notifiedCount = maxOf(existing.notifiedCount, newBase),
            hasRevision = if (reachedEnd) false else existing.hasRevision,
        )
    }

    /** 手动标记「已读完」时清零当前未看更新（恢复金边），后续再出新章会重新切绿边提醒 */
    fun onMarkedFinished(
        existing: ShelfUpdateRecord?,
        isComic: Boolean,
        sourceId: String,
        url: String,
        name: String,
        knownTotalChapters: Int,
    ): ShelfUpdateRecord? {
        val base = maxOf(existing?.baselineCount ?: 0, existing?.latestCount ?: 0, knownTotalChapters)
        if (base <= 0) return existing
        val key = existing?.key ?: ShelfUpdateRecord.keyOf(url, sourceId, isComic)
        return (existing ?: ShelfUpdateRecord(
            key = key,
            isComic = isComic,
            sourceId = sourceId,
            url = url,
            name = name,
            baselineCount = base,
            latestCount = base,
            notifiedCount = base,
        )).copy(
            name = name.ifBlank { existing?.name.orEmpty() },
            baselineCount = base,
            latestCount = maxOf(existing?.latestCount ?: 0, base),
            notifiedCount = maxOf(existing?.notifiedCount ?: 0, base),
            hasRevision = false,
        )
    }

    /** 手动忽略/标为已看更新 */
    fun markSeen(existing: ShelfUpdateRecord): ShelfUpdateRecord {
        val base = maxOf(existing.baselineCount, existing.latestCount)
        return existing.copy(
            baselineCount = base,
            latestCount = base,
            notifiedCount = maxOf(existing.notifiedCount, base),
            hasRevision = false,
        )
    }
}

/** 单次检测发现的新更新条目（供发系统通知使用） */
data class ShelfUpdateHit(
    val record: ShelfUpdateRecord,
    val book: Book? = null,
    val comic: Comic? = null,
)

/** 一次书架追更检查汇总结果 */
data class ShelfUpdateCheckResult(
    val checkedCount: Int,
    val newlyNotified: List<ShelfUpdateHit>,
    val totalUnreadBooks: Int,
    val skipped: Boolean = false,
)

/**
 * 书架追更检测与系统消息通知调度器：
 * - 并发限流检查书架上的在线小说与在线漫画目录（跳过本地导入 / 外部链接 / JM）
 * - 检测到未看新章节后更新本地目录缓存，驱动封面金边/无边框切换为绿色边框并显示「更新了X章/话」
 * - 通过 Android 通知栏发送追更消息，点击直达对应作品详情页（或书架）
 * - 支持手动下拉/按钮刷新、应用启动静默巡检与 JobScheduler 后台定时检查
 */
object ShelfUpdateManager {
    private const val CHANNEL_ID = "shijuan_shelf_updates"
    private const val NOTIFICATION_ID_SUMMARY = 7300
    private const val JOB_ID_PERIODIC = 7301
    private const val AUTO_CHECK_COOLDOWN_MS = 30 * 60 * 1000L  // 30 分钟
    private const val PERIODIC_JOB_INTERVAL_MS = 2 * 60 * 60 * 1000L // 2 小时后台检查一次
    private const val PER_BOOK_TIMEOUT_MS = 15_000L

    private val checkMutex = Mutex()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 供 ShelfScreen 观察的检查中状态 */
    var isChecking by mutableStateOf(false)
        private set

    /** 刚加入书架或详情页已加载最新目录时记录基线（避免新入架整本误报） */
    fun recordBaseline(
        store: Store,
        isComic: Boolean,
        sourceId: String,
        url: String,
        name: String,
        totalChapters: Int,
        latestChapterName: String = "",
    ) {
        if (url.isBlank() || totalChapters <= 0) return
        val key = ShelfUpdateRecord.keyOf(url, sourceId, isComic)
        val existing = store.shelfUpdateRecordOf(key)
        if (existing != null) return
        val rec = ShelfUpdateRecord(
            key = key,
            isComic = isComic,
            sourceId = sourceId,
            url = url,
            name = name,
            baselineCount = totalChapters,
            latestCount = totalChapters,
            latestChapterName = latestChapterName,
            lastCheckedAt = System.currentTimeMillis(),
            notifiedCount = totalChapters,
        )
        store.putShelfUpdateRecord(rec)
    }

    /** 详情页拉取到最新在线目录时同步更新在架作品的更新状态（静默不发重复通知） */
    fun onDetailChaptersLoaded(
        store: Store,
        isComic: Boolean,
        sourceId: String,
        url: String,
        name: String,
        knownLocalCount: Int,
        currentReadCount: Int,
        remoteCount: Int,
        latestChapterName: String,
    ) {
        if (url.isBlank() || remoteCount <= 0) return
        val key = ShelfUpdateRecord.keyOf(url, sourceId, isComic)
        val existing = store.shelfUpdateRecordOf(key)
        val (updated, _) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = existing,
            isComic = isComic,
            sourceId = sourceId,
            url = url,
            name = name,
            knownLocalCount = knownLocalCount,
            currentReadCount = currentReadCount,
            remoteCount = remoteCount,
            latestChapterName = latestChapterName,
            nowMs = System.currentTimeMillis(),
            allowNotify = false,
        )
        if (updated != null) {
            store.putShelfUpdateRecord(updated)
        }
    }

    /** 后台静默启动巡检（受 30 分钟冷却与开关控制） */
    fun autoCheckOnLaunch(ctx: Context, store: Store, onFinished: ((ShelfUpdateCheckResult) -> Unit)? = null) {
        if (!store.isShelfUpdateCheckEnabled()) return
        if (!Offline.isOnline(ctx)) return
        val now = System.currentTimeMillis()
        if (now - store.lastShelfUpdateCheckAt() < AUTO_CHECK_COOLDOWN_MS) return
        val appCtx = ctx.applicationContext
        bgScope.launch {
            val res = checkAll(appCtx, store, manual = false)
            onFinished?.invoke(res)
        }
    }

    /**
     * 检查书架上全部在线小说与漫画是否有新章节更新。
     * @param manual true 为用户主动下拉/点击检查（跳过冷却限制）；false 为自动/后台定时检查
     */
    suspend fun checkAll(
        ctx: Context,
        store: Store,
        manual: Boolean = false,
    ): ShelfUpdateCheckResult = checkMutex.withLock {
        if (!Offline.isOnline(ctx)) {
            return@withLock ShelfUpdateCheckResult(0, emptyList(), store.unreadShelfUpdateCount(), skipped = true)
        }
        if (!manual) {
            if (!store.isShelfUpdateCheckEnabled()) {
                return@withLock ShelfUpdateCheckResult(0, emptyList(), store.unreadShelfUpdateCount(), skipped = true)
            }
            if (System.currentTimeMillis() - store.lastShelfUpdateCheckAt() < AUTO_CHECK_COOLDOWN_MS) {
                return@withLock ShelfUpdateCheckResult(0, emptyList(), store.unreadShelfUpdateCount(), skipped = true)
            }
        }

        val novels = store.shelf().filter { !it.book.isLocalOrImported && !it.book.external && it.book.url.isNotBlank() }
        val comics = store.comicShelf().filter {
            it.sourceId != "local" && it.sourceId != "jm" && !it.url.startsWith("local://") && it.url.isNotBlank()
        }
        if (novels.isEmpty() && comics.isEmpty()) {
            store.setLastShelfUpdateCheckAt(System.currentTimeMillis())
            return@withLock ShelfUpdateCheckResult(0, emptyList(), 0, skipped = false)
        }

        isChecking = true
        try {
            // 仅在单本目录拉取作用域内绕过内存缓存，不再全局清空 Net.clearPageCache()，避免干扰正在阅读的章节缓存
            val comicRecMap = store.comicRecords().associateBy { it.comic.url }
            val existingMap = store.shelfUpdateRecords()
            val semaphore = Semaphore(3)
            val now = System.currentTimeMillis()

            val novelResults = coroutineScope {
                novels.map { item ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            checkSingleNovel(store, item, existingMap, now)
                        }
                    }
                }.awaitAll()
            }

            val comicResults = coroutineScope {
                comics.map { comic ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            checkSingleComic(comic, comicRecMap[comic.url], existingMap, now)
                        }
                    }
                }.awaitAll()
            }

            val updatedRecords = LinkedHashMap(existingMap)
            val newlyNotified = ArrayList<ShelfUpdateHit>()
            var checkedCount = 0
            val novelTotalUpdates = HashMap<Pair<String, String>, Int>()

            for ((rec, notifyHit, remoteTotal) in novelResults) {
                if (rec != null) {
                    checkedCount++
                    updatedRecords[rec.key] = rec
                    if (remoteTotal > 0) {
                        novelTotalUpdates[rec.url to rec.sourceId] = remoteTotal
                    }
                }
                if (notifyHit != null) newlyNotified.add(notifyHit)
            }
            for ((rec, notifyHit) in comicResults) {
                if (rec != null) {
                    checkedCount++
                    updatedRecords[rec.key] = rec
                }
                if (notifyHit != null) newlyNotified.add(notifyHit)
            }

            // 同步更新小说书架条目上的总章节数，避免百分比倒挂
            if (novelTotalUpdates.isNotEmpty()) {
                val curShelf = store.shelf()
                var shelfDirty = false
                val patched = curShelf.map { s ->
                    val rt = novelTotalUpdates[s.book.url to s.book.sourceId]
                    if (rt != null && rt > s.totalChapters) {
                        shelfDirty = true
                        s.copy(totalChapters = rt)
                    } else s
                }
                if (shelfDirty) store.saveShelf(patched)
            }

            store.saveShelfUpdateRecords(updatedRecords)
            store.setLastShelfUpdateCheckAt(System.currentTimeMillis())

            if (newlyNotified.isNotEmpty() && store.isShelfUpdateNotifyEnabled()) {
                sendUpdateNotification(ctx, newlyNotified)
            }

            val totalUnreadBooks = updatedRecords.values.count { it.hasAnyUpdate }
            ShelfUpdateCheckResult(
                checkedCount = checkedCount,
                newlyNotified = newlyNotified,
                totalUnreadBooks = totalUnreadBooks,
                skipped = false,
            )
        } finally {
            isChecking = false
        }
    }

    private suspend fun checkSingleNovel(
        store: Store,
        item: ShelfItem,
        existingMap: Map<String, ShelfUpdateRecord>,
        now: Long,
    ): Triple<ShelfUpdateRecord?, ShelfUpdateHit?, Int> {
        val book = item.book
        val src = Sources.byId(book.sourceId) ?: return Triple(null, null, 0)
        val cachedToc = runCatching { store.loadToc(book.url) }.getOrDefault(emptyList())
        val knownLocalCount = maxOf(item.totalChapters, cachedToc.size)
        val readCount = if (item.lastReadAt > 0L || item.chapterIndex > 0 || item.progress > 0f) {
            item.chapterIndex + 1
        } else 0

        val tocRes = withTimeoutOrNull(PER_BOOK_TIMEOUT_MS) {
            runCatching {
                Net.evictPageCacheForUrl(book.url)
                Net.withForceRefresh { BookRepo.getToc(src, book) }
            }.getOrNull()
        }
        val chapters = tocRes?.getOrNull()?.chapters.orEmpty()
        if (chapters.isEmpty()) return Triple(null, null, 0)

        // 把最新目录顺手写入缓存，用户点进去立即可读新章节
        if (chapters.size >= cachedToc.size) {
            runCatching { store.saveToc(book.url, chapters) }
        }
        val lastCh = chapters.lastOrNull()
        val fingerprint = lastCh?.let {
            ChapterFingerprint(
                chapterUrl = it.url,
                chapterTitle = it.name,
                index = chapters.lastIndex,
            )
        }
        val key = ShelfUpdateRecord.keyOf(book.url, book.sourceId, isComic = false)
        val (updated, shouldNotify) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = existingMap[key],
            isComic = false,
            sourceId = book.sourceId,
            url = book.url,
            name = book.name,
            knownLocalCount = knownLocalCount,
            currentReadCount = readCount,
            remoteCount = chapters.size,
            latestChapterName = lastCh?.name.orEmpty(),
            nowMs = now,
            allowNotify = true,
            latestFingerprint = fingerprint,
        )
        val hit = if (shouldNotify && updated != null) ShelfUpdateHit(updated, book = book) else null
        return Triple(updated, hit, chapters.size)
    }

    private suspend fun checkSingleComic(
        comic: Comic,
        record: ComicRecord?,
        existingMap: Map<String, ShelfUpdateRecord>,
        now: Long,
    ): Pair<ShelfUpdateRecord?, ShelfUpdateHit?> {
        val localChs = runCatching { ComicDownloader.localChapters(comic) }.getOrDefault(emptyList())
        val knownLocalCount = localChs.size
        val readCount = if (record != null) record.chapterIndex + 1 else 0

        val chapters = withTimeoutOrNull(PER_BOOK_TIMEOUT_MS) {
            runCatching {
                Net.evictPageCacheForUrl(comic.url)
                Net.withForceRefresh { ComicRepo.chapters(comic) }
            }.getOrDefault(emptyList())
        }.orEmpty()
        if (chapters.isEmpty()) return null to null

        if (chapters.size >= localChs.size) {
            runCatching { ComicDownloader.saveChapters(comic, chapters) }
        }
        val lastCh = chapters.lastOrNull()
        val fingerprint = lastCh?.let {
            ChapterFingerprint(
                chapterUrl = it.url,
                chapterTitle = it.name,
                index = chapters.lastIndex,
            )
        }
        val key = ShelfUpdateRecord.keyOf(comic.url, comic.sourceId, isComic = true)
        val (updated, shouldNotify) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = existingMap[key],
            isComic = true,
            sourceId = comic.sourceId,
            url = comic.url,
            name = comic.name,
            knownLocalCount = knownLocalCount,
            currentReadCount = readCount,
            remoteCount = chapters.size,
            latestChapterName = lastCh?.name.orEmpty(),
            nowMs = now,
            allowNotify = true,
            latestFingerprint = fingerprint,
        )
        val hit = if (shouldNotify && updated != null) ShelfUpdateHit(updated, comic = comic) else null
        return updated to hit
    }

    /** 发送书架追更系统消息通知 */
    fun sendUpdateNotification(ctx: Context, hits: List<ShelfUpdateHit>) {
        if (hits.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannel(nm)

            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            if (hits.size == 1) {
                val hit = hits[0]
                val rec = hit.record
                val deepLink = when {
                    hit.book != null -> ShijuanDeepLink.buildBookLink(hit.book)
                    hit.comic != null -> ShijuanDeepLink.buildComicLink(hit.comic)
                    else -> null
                }
                val intent = if (!deepLink.isNullOrBlank()) {
                    Intent(Intent.ACTION_VIEW, Uri.parse(deepLink), ctx, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                } else {
                    Intent(ctx, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                }
                val notifId = (rec.key.hashCode() and 0x7FFFFFFF) % 10000 + 7400
                val pi = PendingIntent.getActivity(ctx, notifId, intent, piFlags)
                val title = "《${rec.name}》${rec.badgeText()}"
                val text = if (rec.latestChapterName.isNotBlank()) {
                    "最新：${rec.latestChapterName}"
                } else {
                    "书架作品有未看新章节，点击立即阅读"
                }
                val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification_update)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .build()
                nm.notify(notifId, n)
            } else {
                val intent = Intent(ctx, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                val pi = PendingIntent.getActivity(ctx, NOTIFICATION_ID_SUMMARY, intent, piFlags)
                val title = "书架有 ${hits.size} 本作品更新"
                val preview = hits.take(3).joinToString("、") { "《${it.record.name}》${it.record.badgeText()}" } +
                    if (hits.size > 3) " 等" else ""
                val inbox = NotificationCompat.InboxStyle()
                    .setBigContentTitle(title)
                    .setSummaryText("点击打开书架查看")
                for (h in hits.take(6)) {
                    val line = buildString {
                        append("《").append(h.record.name).append("》 ").append(h.record.badgeText())
                        if (h.record.latestChapterName.isNotBlank()) {
                            append(" · ").append(h.record.latestChapterName.take(18))
                        }
                    }
                    inbox.addLine(line)
                }
                val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification_update)
                    .setContentTitle(title)
                    .setContentText(preview)
                    .setStyle(inbox)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .build()
                nm.notify(NOTIFICATION_ID_SUMMARY, n)
            }
        }.onFailure {
            DevLog.d("ShelfUpdate", "发送追更通知失败: ${it.message}")
        }
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "书架追更提醒",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "书架小说或漫画更新未看新章节时推送通知"
                    setShowBadge(true)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    /** 调度或取消后台定期书架追更检查任务（使用系统 JobScheduler，零额外依赖） */
    fun syncPeriodicSchedule(ctx: Context, enabled: Boolean) {
        runCatching {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (!enabled) {
                js.cancel(JOB_ID_PERIODIC)
                return
            }
            if (js.getPendingJob(JOB_ID_PERIODIC) != null) return
            val info = JobInfo.Builder(
                JOB_ID_PERIODIC,
                ComponentName(ctx.applicationContext, ShelfUpdateJobService::class.java),
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(PERIODIC_JOB_INTERVAL_MS)
                .build()
            js.schedule(info)
        }
    }
}

/** 后台定期检查书架更新并在发现未看新章节时发系统通知 */
class ShelfUpdateJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        runningJob = serviceScope.launch {
            try {
                val appCtx = applicationContext
                val store = Store(appCtx)
                DevLog.init(appCtx, store.isDevModeEnabled)
                Offline.init(appCtx)
                CustomSources.init(appCtx, store)
                BookRepo.init(store)
                ComicDownloader.init(appCtx, store)
                ShelfUpdateManager.checkAll(appCtx, store, manual = false)
            } catch (e: Exception) {
                DevLog.d("ShelfUpdate", "后台巡检异常: ${e.message}")
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        return false
    }
}
