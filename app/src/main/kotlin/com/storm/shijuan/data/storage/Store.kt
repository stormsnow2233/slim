package com.storm.shijuan.data.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.storm.shijuan.data.core.DevLog
import com.storm.shijuan.data.model.*
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.network.OfficialVlessProxyServer
import com.storm.shijuan.data.notes.ObsidianSyncConfig
import com.storm.shijuan.data.notes.ReadingNotesStore
import com.storm.shijuan.data.source.comic.Comic
import com.storm.shijuan.data.source.comic.ComicDownloader
import com.storm.shijuan.data.source.comic.ComicHit
import com.storm.shijuan.data.source.comic.ComicRepo
import com.storm.shijuan.data.source.novel.*
import com.storm.shijuan.data.sync.CloudSyncConfig
import com.storm.shijuan.data.sync.DeletedEntry
import com.storm.shijuan.data.sync.ObsidianVaultSync
import com.storm.shijuan.data.sync.TombstoneStore
import com.storm.shijuan.data.tts.MobeiModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** 本地存储：书架、进度、设置、搜索历史、书源开关 */
class Store private constructor(
    private val contextOrNull: Context?,
    private val sp: SharedPreferences,
    filesDir: File,
    runAndroidInit: Boolean,
) {

    constructor(context: Context) : this(
        contextOrNull = context,
        sp = context.getSharedPreferences("shijuan", Context.MODE_PRIVATE),
        filesDir = context.filesDir,
        runAndroidInit = true,
    )

    internal constructor(sp: SharedPreferences, filesDir: File) : this(
        contextOrNull = null,
        sp = sp,
        filesDir = filesDir,
        runAndroidInit = false,
    )

    val context: Context
        get() = contextOrNull ?: throw IllegalStateException("Store created without Android Context")

    /** 本机稳定同步设备标识（用于墓碑来源追踪） */
    fun syncDeviceId(): String {
        val existing = sp.getString("sync_device_id_v1", null)
        if (!existing.isNullOrBlank()) return existing
        val created = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        sp.edit().putString("sync_device_id_v1", created).apply()
        return created
    }

    /** 双向同步删除墓碑存储（笔记、小说书架、漫画书架统一记录，防离线设备合并复活） */
    val tombstoneStore: TombstoneStore = TombstoneStore(
        file = File(filesDir, "sync_tombstones_v1.json"),
        deviceIdProvider = { syncDeviceId() },
    )

    /** 结构化阅读笔记库（划线、批注、标签、人物，独立原子 JSON 落盘） */
    val notesStore: ReadingNotesStore = ReadingNotesStore(
        notesFile = File(filesDir, "reading_notes_v1.json"),
        tagsFile = File(filesDir, "reading_note_tags_v1.json"),
        tombstoneStore = tombstoneStore,
    )

    /** 全局书架/阅读记忆版本号：任何变更自动自增，驱动 UI 毫秒级响应 */
    var shelfTick by mutableIntStateOf(0)
        private set
    /** 漫画记忆的版本号：改动后让界面自动刷新 */
    var comicTick by mutableIntStateOf(0)
        private set
    /** 阅读笔记版本号：新增/编辑/删除批注与标签时自动刷新界面 */
    var notesTick by mutableIntStateOf(0)
        private set
    /** Obsidian 同步配置与状态版本号 */
    var obsidianTick by mutableIntStateOf(0)
        private set

    init {
        if (runAndroidInit && contextOrNull != null) {
            val ctx = contextOrNull
            NovelContentCache.init(ctx)
            com.storm.shijuan.data.source.SourcePackBridge.init(ctx, this)
            applyEffectiveProxy()
            notesStore.onBookNotesChanged = { bookUrl ->
                notifyNotesChanged()
                ObsidianVaultSync.scheduleAutoSync(ctx, this, bookUrl)
            }
            CoroutineScope(Dispatchers.IO).launch {
                cleanupLegacyProgressKeys()
                migrateLegacyHighlightsIfNeeded()
            }
        } else {
            notesStore.onBookNotesChanged = { _ ->
                notifyNotesChanged()
            }
        }
    }

    fun notifyShelfChanged() {
        shelfTick++
        comicTick++
    }

    fun notifyNotesChanged() {
        notesTick++
    }

    // ── 书架 ──
    fun shelf(): List<ShelfItem> = ShelfItem.listFrom(sp.getString("shelf", null))

    fun saveShelf(items: List<ShelfItem>) {
        sp.edit().putString("shelf", ShelfItem.listToJson(items)).apply()
        notifyShelfChanged()
    }

    fun inShelf(book: Book): Boolean =
        shelf().any { it.book.url == book.url && it.book.sourceId == book.sourceId }

    fun addToShelf(book: Book): List<ShelfItem> {
        val list = shelf().toMutableList()
        if (list.none { it.book.url == book.url && it.book.sourceId == book.sourceId }) {
            val now = System.currentTimeMillis()
            list.add(0, ShelfItem(book = book, addedAt = now))
            tombstoneStore.markRestored(DeletedEntry.TYPE_NOVEL, DeletedEntry.novelEntityId(book.sourceId, book.url), restoredAt = now)
            saveShelf(list)
        }
        return list
    }

    fun removeFromShelf(bookUrl: String, sourceId: String): List<ShelfItem> {
        val list = shelf().filterNot { it.book.url == bookUrl && it.book.sourceId == sourceId }
        tombstoneStore.recordDeletion(DeletedEntry.TYPE_NOVEL, DeletedEntry.novelEntityId(sourceId, bookUrl))
        saveShelf(list)
        return list
    }

    fun updateProgress(
        book: Book, chapterIndex: Int, chapterName: String,
        progress: Float, pageIndex: Int = 0, total: Int,
    ): List<ShelfItem> {
        // 不管在不在书架，先把阅读记忆存下来
        putRecord(book, chapterIndex, chapterName, progress, pageIndex, total)
        saveBookPage(book.url, chapterIndex, pageIndex)
        val list = shelf().toMutableList()
        val idx = list.indexOfFirst { it.book.url == book.url && it.book.sourceId == book.sourceId }
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                chapterIndex = chapterIndex,
                chapterName = chapterName,
                progress = progress,
                pageIndex = pageIndex,
                lastReadAt = System.currentTimeMillis(),
                totalChapters = if (total > 0) total else list[idx].totalChapters,
                book = if (list[idx].book.cover.isBlank() && book.cover.isNotBlank()) book else list[idx].book,
            )
            saveShelf(list)
        }
        return list
    }

    // ── 阅读记忆（小说） ──
    fun records(): List<ReadingRecord> = ReadingRecord.listFrom(sp.getString("records", null))

    fun recordOf(book: Book): ReadingRecord? =
        records().firstOrNull { it.book.url == book.url && it.book.sourceId == book.sourceId }

    fun putRecord(
        book: Book, chapterIndex: Int, chapterName: String,
        progress: Float, pageIndex: Int = 0, total: Int,
    ) {
        val list = records().toMutableList()
        val idx = list.indexOfFirst { it.book.url == book.url && it.book.sourceId == book.sourceId }
        val old = if (idx >= 0) list[idx] else null
        val rec = ReadingRecord(
            book = if (old != null && old.book.cover.isNotBlank()) old.book else book,
            chapterIndex = chapterIndex,
            chapterName = chapterName,
            progress = progress,
            pageIndex = pageIndex,
            total = if (total > 0) total else old?.total ?: 0,
            lastReadAt = System.currentTimeMillis(),
        )
        if (idx >= 0) list[idx] = rec else list.add(0, rec)
        val sorted = list.sortedByDescending { it.lastReadAt }.take(60)
        sp.edit().putString("records", ReadingRecord.listToJson(sorted)).apply()
        notifyShelfChanged()
    }

    data class BookProgress(
        val chapterIndex: Int = 0,
        val page: Int = 0,
        val scrollY: Int = 0,
    )

    private val progressCache = ConcurrentHashMap<String, BookProgress>()
    private val chapterProgressCache = ConcurrentHashMap<String, LinkedHashMap<Int, Pair<Int, Int>>>()
    private val comicChapterPageCache = ConcurrentHashMap<String, LinkedHashMap<Int, Int>>()

    private fun parseChapterHistory(historyPart: String): LinkedHashMap<Int, Pair<Int, Int>> {
        val map = LinkedHashMap<Int, Pair<Int, Int>>()
        if (historyPart.isBlank()) return map
        for (entry in historyPart.split(';')) {
            val kv = entry.split(':')
            if (kv.size >= 3) {
                val ch = kv[0].toIntOrNull() ?: continue
                val p = kv[1].toIntOrNull() ?: 0
                val s = kv[2].toIntOrNull() ?: 0
                map[ch] = p to s
            }
        }
        return map
    }

    private fun serializeChapterHistory(map: LinkedHashMap<Int, Pair<Int, Int>>): String {
        if (map.isEmpty()) return ""
        return map.entries.joinToString(";") { (ch, ps) -> "$ch:${ps.first}:${ps.second}" }
    }

    private fun updateChapterHistory(bookUrl: String, chapterIndex: Int, page: Int?, scrollY: Int?) {
        val map = chapterProgressCache.getOrPut(bookUrl) { LinkedHashMap() }
        val prev = map.remove(chapterIndex) ?: (0 to 0)
        map[chapterIndex] = (page ?: prev.first) to (scrollY ?: prev.second)
        while (map.size > 20) {
            val eldestKey = map.keys.firstOrNull() ?: break
            map.remove(eldestKey)
        }
    }

    /**
     * 基于 SHA-256 生成每本书专属的唯一 SP 键，彻底避免 hashCode() 碰撞导致两本书同章进度串书
     */
    private fun bookProgressKey(bookUrl: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(bookUrl.toByteArray(Charsets.UTF_8))
        return "bp_" + bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * 读取整本小说的阅读进度（每本书只存一条，只记录当前章的页码与滚动偏移）
     */
    @Synchronized
    fun loadBookProgress(bookUrl: String): BookProgress {
        if (bookUrl.isBlank()) return BookProgress()
        progressCache[bookUrl]?.let { return it }

        val raw = sp.getString(bookProgressKey(bookUrl), null)
        if (!raw.isNullOrBlank()) {
            val mainPart = raw.substringBefore('|')
            val historyPart = raw.substringAfter('|', "")
            if (historyPart.isNotBlank() && !chapterProgressCache.containsKey(bookUrl)) {
                chapterProgressCache[bookUrl] = parseChapterHistory(historyPart)
            }
            val parts = mainPart.split(',')
            if (parts.size >= 3) {
                val ch = parts[0].toIntOrNull() ?: 0
                val p = parts[1].toIntOrNull() ?: 0
                val s = parts[2].toIntOrNull() ?: 0
                val prog = BookProgress(ch, p, s)
                progressCache[bookUrl] = prog
                return prog
            }
        }

        // 兼容老版本：若尚无每本书一条的 bp_ 记录，尝试从 reading records / shelf / 旧 SP 键迁移
        val legacyRec = records().firstOrNull { it.book.url == bookUrl }
            ?: shelf().firstOrNull { it.book.url == bookUrl }?.let {
                ReadingRecord(it.book, it.chapterIndex, it.chapterName, it.progress, it.pageIndex)
            }
        val ch = legacyRec?.chapterIndex ?: 0
        val p = sp.getInt("p_${bookUrl.hashCode()}_$ch", legacyRec?.pageIndex ?: 0)
        val s = sp.getInt("s_${bookUrl.hashCode()}_$ch", 0)
        val migrated = BookProgress(ch, p, s)
        if (legacyRec != null || p > 0 || s > 0) {
            saveBookProgress(bookUrl, migrated)
        } else {
            progressCache[bookUrl] = migrated
        }
        return migrated
    }

    /**
     * 持久化当前书进度（每本书只保留一条记录，只存当前章）
     */
    @Synchronized
    fun saveBookProgress(bookUrl: String, progress: BookProgress) {
        if (bookUrl.isBlank()) return
        progressCache[bookUrl] = progress
        updateChapterHistory(bookUrl, progress.chapterIndex, progress.page, progress.scrollY)
        val historyStr = serializeChapterHistory(chapterProgressCache[bookUrl] ?: LinkedHashMap())
        val encoded = if (historyStr.isNotEmpty()) {
            "${progress.chapterIndex},${progress.page},${progress.scrollY}|$historyStr"
        } else {
            "${progress.chapterIndex},${progress.page},${progress.scrollY}"
        }
        sp.edit().putString(bookProgressKey(bookUrl), encoded).apply()
    }

    @Synchronized
    fun saveBookPage(bookUrl: String, chapterIndex: Int, page: Int) {
        val cur = loadBookProgress(bookUrl)
        val existingScroll = if (cur.chapterIndex == chapterIndex) {
            cur.scrollY
        } else {
            chapterProgressCache[bookUrl]?.get(chapterIndex)?.second ?: 0
        }
        val updated = BookProgress(chapterIndex = chapterIndex, page = page, scrollY = existingScroll)
        saveBookProgress(bookUrl, updated)
    }

    @Synchronized
    fun loadBookPage(bookUrl: String, chapterIndex: Int): Int {
        val prog = loadBookProgress(bookUrl)
        if (prog.chapterIndex == chapterIndex) return prog.page
        return chapterProgressCache[bookUrl]?.get(chapterIndex)?.first ?: 0
    }

    @Synchronized
    fun saveBookScroll(bookUrl: String, chapterIndex: Int, scrollY: Int) {
        val cur = loadBookProgress(bookUrl)
        val existingPage = if (cur.chapterIndex == chapterIndex) {
            cur.page
        } else {
            chapterProgressCache[bookUrl]?.get(chapterIndex)?.first ?: 0
        }
        val updated = BookProgress(chapterIndex = chapterIndex, page = existingPage, scrollY = scrollY)
        saveBookProgress(bookUrl, updated)
    }

    @Synchronized
    fun loadBookScroll(bookUrl: String, chapterIndex: Int): Int {
        val prog = loadBookProgress(bookUrl)
        if (prog.chapterIndex == chapterIndex) return prog.scrollY
        return chapterProgressCache[bookUrl]?.get(chapterIndex)?.second ?: 0
    }

    // ── 阅读器正文划线（按书 URL 聚合保存各章划线句段） ──

    private fun bookHighlightKey(bookUrl: String): String {
        val md = java.security.MessageDigest.getInstance("MD5")
        val bytes = md.digest(bookUrl.toByteArray(Charsets.UTF_8))
        return "hl_" + bytes.joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun loadChapterHighlights(bookUrl: String, chapterIndex: Int): List<String> {
        if (bookUrl.isBlank()) return emptyList()
        val raw = sp.getString(bookHighlightKey(bookUrl), null) ?: return emptyList()
        return runCatching {
            val root = org.json.JSONObject(raw)
            val arr = root.optJSONArray(chapterIndex.toString()) ?: return@runCatching emptyList()
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveChapterHighlights(bookUrl: String, chapterIndex: Int, highlights: List<String>) {
        if (bookUrl.isBlank()) return
        val key = bookHighlightKey(bookUrl)
        val root = runCatching {
            sp.getString(key, null)?.let { org.json.JSONObject(it) } ?: org.json.JSONObject()
        }.getOrDefault(org.json.JSONObject())
        val cleaned = highlights.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(200)
        if (cleaned.isEmpty()) {
            root.remove(chapterIndex.toString())
        } else {
            val arr = JSONArray()
            cleaned.forEach { arr.put(it) }
            root.put(chapterIndex.toString(), arr)
        }
        if (root.length() == 0) {
            sp.edit().remove(key).apply()
        } else {
            sp.edit().putString(key, root.toString()).apply()
        }
    }

    /** 读取指定书籍全部章节的正文划线（用于备份与云同步） */
    @Synchronized
    fun loadAllBookHighlights(bookUrl: String): Map<Int, List<String>> {
        if (bookUrl.isBlank()) return emptyMap()
        val raw = sp.getString(bookHighlightKey(bookUrl), null) ?: return emptyMap()
        return runCatching {
            val root = org.json.JSONObject(raw)
            val out = LinkedHashMap<Int, List<String>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val chIdx = k.toIntOrNull() ?: continue
                val arr = root.optJSONArray(k) ?: continue
                val list = (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
                if (list.isNotEmpty()) out[chIdx] = list
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** 批量写入指定书籍全部章节的划线（用于备份与云同步恢复） */
    @Synchronized
    fun saveBookHighlightsMap(bookUrl: String, map: Map<Int, List<String>>) {
        if (bookUrl.isBlank()) return
        val key = bookHighlightKey(bookUrl)
        val root = org.json.JSONObject()
        for ((chIdx, quotes) in map) {
            val cleaned = quotes.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(200)
            if (cleaned.isNotEmpty()) {
                val arr = JSONArray()
                cleaned.forEach { arr.put(it) }
                root.put(chIdx.toString(), arr)
            }
        }
        if (root.length() == 0) {
            sp.edit().remove(key).apply()
        } else {
            sp.edit().putString(key, root.toString()).apply()
        }
    }

    /** 切换某段文字的划线状态，返回更新后的本章划线列表 */
    @Synchronized
    fun toggleChapterHighlight(bookUrl: String, chapterIndex: Int, quote: String): Pair<Boolean, List<String>> {
        val normalized = quote.trim()
        if (bookUrl.isBlank() || normalized.isBlank()) {
            return false to loadChapterHighlights(bookUrl, chapterIndex)
        }
        val current = loadChapterHighlights(bookUrl, chapterIndex).toMutableList()
        val existingIdx = current.indexOfFirst { it == normalized || it.contains(normalized) || normalized.contains(it) }
        val added = if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            false
        } else {
            current.add(normalized)
            true
        }
        saveChapterHighlights(bookUrl, chapterIndex, current)
        return added to current
    }

    /** 是否已完成旧版 SharedPreferences 划线向结构化笔记库的一次性迁移 */
    fun isLegacyHighlightsMigrated(): Boolean = sp.getBoolean("notes_legacy_migrated_v1", false)

    internal fun markLegacyHighlightsMigrated() {
        if (!isLegacyHighlightsMigrated()) {
            sp.edit().putBoolean("notes_legacy_migrated_v1", true).apply()
        }
    }

    /** 清理旧版 SharedPreferences 划线键（保留 keepUrls 对应的键；传空集表示全部清理） */
    @Synchronized
    fun clearLegacyHighlightKeys(keepUrls: Set<String> = emptySet()) {
        val keepKeys = keepUrls.asSequence()
            .filter { it.isNotBlank() }
            .map { bookHighlightKey(it) }
            .toHashSet()
        val staleKeys = sp.all.keys.filter { it.startsWith("hl_") && it !in keepKeys }
        if (staleKeys.isNotEmpty()) {
            val editor = sp.edit()
            for (k in staleKeys) editor.remove(k)
            editor.apply()
        }
    }

    /** 一次性无损迁移旧版 SharedPreferences 划线到结构化 ReadingNotesStore */
    @Synchronized
    fun migrateLegacyHighlightsIfNeeded() {
        if (isLegacyHighlightsMigrated()) return
        runCatching {
            val knownBooks = LinkedHashMap<String, Book>()
            for (b in cachedNovelBooks()) {
                if (b.url.isNotBlank()) knownBooks[b.url] = b
            }
            for (f in finishedBooks()) {
                if (!f.isComic && f.url.isNotBlank() && f.url !in knownBooks) {
                    knownBooks[f.url] = Book(
                        name = f.name,
                        author = f.author,
                        cover = f.cover,
                        url = f.url,
                        sourceId = f.sourceId,
                    )
                }
            }
            val legacy = LinkedHashMap<String, Map<Int, List<String>>>()
            for (url in knownBooks.keys) {
                val m = loadAllBookHighlights(url)
                if (m.isNotEmpty()) legacy[url] = m
            }
            if (legacy.isNotEmpty()) {
                val imported = notesStore.importLegacyHighlights(
                    legacyByBook = legacy,
                    bookLookup = { url -> knownBooks[url] },
                    chapterTitleLookup = { url, chIdx ->
                        loadToc(url).getOrNull(chIdx)?.name.orEmpty()
                    },
                )
                if (imported > 0) notifyNotesChanged()
                val editor = sp.edit()
                for (url in legacy.keys) {
                    editor.remove(bookHighlightKey(url))
                }
                editor.apply()
            }
            sp.edit().putBoolean("notes_legacy_migrated_v1", true).apply()
        }
    }

    /** 按 bookUrl 快速反查本地已知的书籍元数据 */
    fun findBookByUrl(bookUrl: String): Book? {
        if (bookUrl.isBlank()) return null
        sp.getString("bm_${bookUrl.hashCode()}", null)?.let { raw ->
            runCatching { Book.from(JSONObject(raw)) }.getOrNull()
                ?.takeIf { it.url == bookUrl }
                ?.let { return it }
        }
        shelf().firstOrNull { it.book.url == bookUrl }?.book?.let { return it }
        records().firstOrNull { it.book.url == bookUrl }?.book?.let { return it }
        return null
    }

    // ── Obsidian 知识库本地同步配置 ──

    fun obsidianConfig(): ObsidianSyncConfig =
        ObsidianSyncConfig.fromJson(sp.getString("obsidian_sync_config_v1", null))

    fun saveObsidianConfig(cfg: ObsidianSyncConfig) {
        sp.edit().putString("obsidian_sync_config_v1", cfg.toJson().toString()).apply()
        obsidianTick++
    }

    /** 清理旧版本遗留的每章一个键的 p_*_* 与 s_*_* 孤儿键，给 SharedPreferences 彻底瘦身 */
    private fun cleanupLegacyProgressKeys() {
        runCatching {
            val books = (shelf().map { it.book } + records().map { it.book }).distinctBy { it.url }
            for (b in books) {
                if (b.url.isNotBlank() && !sp.contains(bookProgressKey(b.url))) {
                    loadBookProgress(b.url)
                }
            }
            // 不删除旧版 p_*/s_* 键：升级时可能还有未出现在当前书架/记录中的旧书，
            // 保留它们可避免版本迁移误删阅读历史；新键会优先读取，旧键仅作兼容回退。
            runCatching { java.io.File(context.cacheDir, "tts_cache").deleteRecursively() }
            if (sp.contains("tts_voice_id")) {
                sp.edit().remove("tts_voice_id").apply()
            }
        }
    }

    fun removeRecord(book: Book) {
        val list = records().filterNot { it.book.url == book.url && it.book.sourceId == book.sourceId }
        sp.edit().putString("records", ReadingRecord.listToJson(list)).apply()
        notifyShelfChanged()
    }

    // ── 漫画书架 ──
    private val comicStorage by lazy { StoreComicStorage(sp, tombstoneStore, comicChapterPageCache, ::notifyShelfChanged) }
    fun comicShelf(): List<Comic> = comicStorage.comicShelf()
    fun saveComicShelf(items: List<Comic>) = comicStorage.saveComicShelf(items)
    fun inComicShelf(comic: Comic): Boolean = comicStorage.inComicShelf(comic)
    fun addComicToShelf(comic: Comic): List<Comic> = comicStorage.addComicToShelf(comic)
    fun removeComicFromShelf(comic: Comic): List<Comic> = comicStorage.removeComicFromShelf(comic)
    fun cachedComicHits(): List<ComicHit> = comicStorage.cachedComicHits()
    fun saveComicHits(hits: List<ComicHit>) = comicStorage.saveComicHits(hits)
    fun comicMode(): String = comicStorage.comicMode()
    fun setComicMode(mode: String) = comicStorage.setComicMode(mode)
    fun comicZoom(): Boolean = comicStorage.comicZoom()
    fun setComicZoom(on: Boolean) = comicStorage.setComicZoom(on)
    fun loadDownloadTasks(): String? = comicStorage.loadDownloadTasks()
    fun saveDownloadTasks(json: String) = comicStorage.saveDownloadTasks(json)
    fun loadNovelDownloadTasks(): String? = comicStorage.loadNovelDownloadTasks()
    fun saveNovelDownloadTasks(json: String) = comicStorage.saveNovelDownloadTasks(json)
    fun comicRecords(): List<ComicRecord> = comicStorage.comicRecords()
    fun comicRecordOf(comic: Comic): ComicRecord? = comicStorage.comicRecordOf(comic)
    fun saveComicChapterPage(comicUrl: String, chapterIndex: Int, pageIndex: Int) = comicStorage.saveComicChapterPage(comicUrl, chapterIndex, pageIndex)
    fun loadComicChapterPage(comicUrl: String, chapterIndex: Int): Int = comicStorage.loadComicChapterPage(comicUrl, chapterIndex)
    fun putComicRecord(comic: Comic, chapterIndex: Int, chapterName: String, pageIndex: Int = 0) = comicStorage.putComicRecord(comic, chapterIndex, chapterName, pageIndex)
    fun updateComicMetadata(updated: Comic) = comicStorage.updateComicMetadata(updated)


    // ── 章节目录缓存（避免每次进详情都重新抓） ──
    // 注意：key 带版本号。老版本解析规则有问题时存进来的「假目录」（比如把书页上的
    // 推荐书单当章节）会一直命中缓存，改规则也修不好，只能换 key 让它自然失效。
    private val cacheStorage by lazy { StoreCacheStorage(sp, progressCache, ::shelf, ::records, ::bookProgressKey) }
    fun saveToc(bookUrl: String, chapters: List<Chapter>) = cacheStorage.saveToc(bookUrl, chapters)
    fun rememberBook(book: Book) = cacheStorage.rememberBook(book)
    fun linkExternalImport(externalUrl: String, imported: Book) = cacheStorage.linkExternalImport(externalUrl, imported)
    fun importedForExternal(externalUrl: String): Book? = cacheStorage.importedForExternal(externalUrl)
    fun cachedNovelBooks(): List<Book> = cacheStorage.cachedNovelBooks()
    fun novelCacheEntry(book: Book): NovelCacheEntry = cacheStorage.novelCacheEntry(book)
    fun deleteNovelCache(book: Book) = cacheStorage.deleteNovelCache(book)
    fun clearNovelCaches() = cacheStorage.clearNovelCaches()
    fun loadToc(bookUrl: String): List<Chapter> = cacheStorage.loadToc(bookUrl)
    internal fun tocSane(bookUrl: String, chapters: List<Chapter>): Boolean = cacheStorage.tocSane(bookUrl, chapters)
    fun saveContent(url: String, text: String, sourceId: String = "") = cacheStorage.saveContent(url, text, sourceId)
    fun loadContent(url: String, sourceId: String = ""): String? = cacheStorage.loadContent(url, sourceId)
    fun cachedChaptersOf(book: Book): Int = cacheStorage.cachedChaptersOf(book)


    // ── 搜索历史 ──
    fun history(): MutableList<String> {
        val s = sp.getString("history", null) ?: return mutableListOf()
        return runCatching {
            val a = JSONArray(s)
            (0 until a.length()).map { a.getString(it) }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    fun pushHistory(key: String) {
        if (key.isBlank()) return
        val h = history()
        h.remove(key)
        h.add(0, key)
        while (h.size > 20) h.removeAt(h.size - 1)
        sp.edit().putString("history", JSONArray(h).toString()).apply()
    }

    fun clearHistory() = sp.edit().remove("history").apply()

    // ── 书源开关 ──
    // key 升级到 v6：清理不可用备用源（书趣阁/飞卢），全量启用轻小说文库本地索引、SF轻小说、轻小说百科、ESJ Zone、笔趣书阁、速读谷与17K
    fun enabledSources(): Set<String> {
        val s = sp.getString("enabled_sources_v6", null) ?: return Sources.defaultEnabled
        return runCatching {
            val a = JSONArray(s)
            val set = (0 until a.length()).map { a.getString(it) }
                .filter { id -> Sources.all.any { it.id == id } }
                .toMutableSet()
            var changed = false
            if (!sp.getBoolean("fanqie_default_enabled_v1", false)) {
                set.addAll(com.storm.shijuan.data.source.SourcePackBridge.defaultEnabledNovelSourceIds())
                changed = true
            }
            if (!sp.getBoolean("esjzone_default_disabled_v1", false)) {
                set.remove("esjzone")
                changed = true
            }
            if (!sp.getBoolean("qqreading_default_disabled_v1", false)) {
                set.removeAll(com.storm.shijuan.data.source.SourcePackBridge.defaultDisabledNovelSourceIds())
                changed = true
            }
            if (changed) {
                sp.edit()
                    .putString("enabled_sources_v6", JSONArray(set.toList()).toString())
                    .putBoolean("fanqie_default_enabled_v1", true)
                    .putBoolean("esjzone_default_disabled_v1", true)
                    .putBoolean("qqreading_default_disabled_v1", true)
                    .apply()
            }
            set.toSet()
        }.getOrDefault(Sources.defaultEnabled)
    }

    fun setSourceEnabled(id: String, on: Boolean): Set<String> {
        val cur = enabledSources().toMutableSet()
        if (on) cur.add(id) else cur.remove(id)
        sp.edit().putString("enabled_sources_v6", JSONArray(cur.toList()).toString()).apply()
        return cur
    }

    // ── 网络代理 ──
    fun officialProxyEnabled(): Boolean = false

    fun setOfficialProxyEnabled(enabled: Boolean) {
        sp.edit().putBoolean("official_proxy_enabled", false).apply()
        applyEffectiveProxy()
    }

    fun vpnSplitEnabled(): Boolean = false

    fun setVpnSplitEnabled(enabled: Boolean) {
        sp.edit().putBoolean("vpn_split_enabled", false).apply()
        applyEffectiveProxy()
    }

    fun isVpnActive(): Boolean = false

    fun applyEffectiveProxy() {
        // 清理老旧官方代理状态
        if (sp.getBoolean("official_proxy_enabled", false)) {
            sp.edit().putBoolean("official_proxy_enabled", false).apply()
        }
        runCatching { OfficialVlessProxyServer.stop() }
        Net.setOfficialProxyActive(false)

        val custom = proxy()
        if (custom.enabled && custom.usable) {
            Net.setProxy(custom)
        } else {
            Net.setProxy(Net.ProxyCfg(enabled = false))
        }
        Net.setCloudflarePreferredEnabled(cfPreferredIpEnabled())
    }

    fun proxy(): Net.ProxyCfg = Net.ProxyCfg(
        enabled = sp.getBoolean("proxy_on", false),
        socks = sp.getBoolean("proxy_socks", false),
        host = sp.getString("proxy_host", "") ?: "",
        port = sp.getInt("proxy_port", 0),
        user = sp.getString("proxy_user", "") ?: "",
        pass = sp.getString("proxy_pass", "") ?: "",
    )

    fun saveProxy(cfg: Net.ProxyCfg) {
        sp.edit()
            .putBoolean("proxy_on", cfg.enabled)
            .putBoolean("proxy_socks", cfg.socks)
            .putString("proxy_host", cfg.host.trim())
            .putInt("proxy_port", cfg.port)
            .putString("proxy_user", cfg.user)
            .putString("proxy_pass", cfg.pass)
            .apply()
        if (cfg.enabled) {
            // 二选一互斥：开启自己填代理时，关闭官方代理
            sp.edit().putBoolean("official_proxy_enabled", false).apply()
        }
        applyEffectiveProxy()
    }

    // ── 阅读设置 ──
    fun readerPrefs(): ReaderPrefs = ReaderPrefs(
        fontSize = sp.getFloat("font_size", 19f),
        lineHeight = sp.getFloat("line_height", 1.75f),
        themeIndex = sp.getInt("theme", 0),
        pageMode = sp.getInt("page_mode", 1),
        indent = sp.getBoolean("indent", true),
        convertSimplified = sp.getBoolean("convert_simplified", false),
        fontId = sp.getString("reader_font_id", "") ?: "",
        marginH = sp.getFloat("reader_margin_h", 14f).coerceIn(4f, 32f),
    )

    // ── 软件更新设置 ──
    fun autoCheckUpdate(): Boolean = sp.getBoolean("auto_check_update", true)

    fun setAutoCheckUpdate(on: Boolean) {
        sp.edit().putBoolean("auto_check_update", on).apply()
    }

    fun ignoredUpdateVersion(): String = sp.getString("ignored_update_version", "") ?: ""

    fun setIgnoredUpdateVersion(version: String) {
        sp.edit().putString("ignored_update_version", version.trim()).apply()
    }

    fun saveReaderPrefs(p: ReaderPrefs) {
        sp.edit()
            .putFloat("font_size", p.fontSize)
            .putFloat("line_height", p.lineHeight)
            .putInt("theme", p.themeIndex)
            .putInt("page_mode", p.pageMode)
            .putBoolean("indent", p.indent)
            .putBoolean("convert_simplified", p.convertSimplified)
            .putString("reader_font_id", p.fontId)
            .putFloat("reader_margin_h", p.marginH.coerceIn(4f, 32f))
            .apply()
    }

    // ── 站点 Cookie 凭据持久化（Keystore 加密，失败拒绝写明文，支持旧版明文平滑读取） ──
    fun saveHostCookies(host: String, cookieHeader: String): Boolean {
        val clean = host.removePrefix("http://").removePrefix("https://").substringBefore('/')
        if (cookieHeader.isEmpty()) {
            sp.edit().remove("cookie_$clean").apply()
            return true
        }
        val encrypted = SecureStore.encryptResult(cookieHeader).getOrElse { err ->
            DevLog.e("SecureStore", "Cookie 加密失败，拒绝明文落盘 ($clean)", err)
            return false
        }
        sp.edit().putString("cookie_$clean", encrypted).apply()
        return true
    }

    fun loadHostCookies(host: String): String? {
        val clean = host.removePrefix("http://").removePrefix("https://").substringBefore('/')
        val raw = sp.getString("cookie_$clean", null) ?: return null
        val decrypted = SecureStore.decrypt(raw)
        if (!raw.startsWith(SecureStore.PREFIX) && decrypted.isNotBlank()) {
            SecureStore.encryptResult(decrypted).onSuccess { enc ->
                sp.edit().putString("cookie_$clean", enc).apply()
            }
        }
        return decrypted.ifBlank { null }
    }

    fun allSavedCookies(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for ((k, v) in sp.all) {
            if (k.startsWith("cookie_") && v is String) {
                val host = k.removePrefix("cookie_")
                val decrypted = SecureStore.decrypt(v)
                if (decrypted.isNotBlank()) {
                    out[host] = decrypted
                }
            }
        }
        return out
    }

    // ── ActiveBases 镜像持久化（24h TTL） ──
    fun saveActiveBase(sourceId: String, base: String, timestamp: Long = System.currentTimeMillis()) {
        sp.edit().putString("active_base_$sourceId", "$base|$timestamp").apply()
    }

    fun loadActiveBases(): Map<String, Pair<String, Long>> {
        val out = HashMap<String, Pair<String, Long>>()
        val now = System.currentTimeMillis()
        val ttl = 24L * 3600 * 1000L
        for ((k, v) in sp.all) {
            if (k.startsWith("active_base_") && v is String) {
                val sid = k.removePrefix("active_base_")
                val parts = v.split("|")
                if (parts.size == 2) {
                    val base = parts[0]
                    val ts = parts[1].toLongOrNull() ?: 0L
                    if (now - ts <= ttl) {
                        out[sid] = base to ts
                    }
                }
            }
        }
        return out
    }

    // ── 书源健康指标持久化 ──
    fun saveSourceMetrics(json: String) {
        sp.edit().putString("source_health_metrics_v2", json).apply()
    }

    fun loadSourceMetrics(): String? = sp.getString("source_health_metrics_v2", null)

    // ── JM 入口启用控制（彩蛋解锁） ──
    fun isJmEnabled(): Boolean = sp.getBoolean("jm_enabled", false)

    fun setJmEnabled(enabled: Boolean) {
        sp.edit().putBoolean("jm_enabled", enabled).apply()
    }

    // ── 轻小说文库自定义反代 / Worker / CDN ──
    fun wenku8ProxyUrl(): String {
        val value = sp.getString("wenku8_proxy_url", null)?.trim().orEmpty()
        return if (value.isBlank() || value.contains("wenku8-proxy.storm-snow.workers.dev") || value.contains("wenku8-proxy.pages.dev")) "https://wenku8-proxy.us.ci" else value
    }

    fun setWenku8ProxyUrl(url: String) {
        sp.edit().putString("wenku8_proxy_url", url.trim()).apply()
    }

    // ── JMcomic 自定义反代 / 镜像源 / 直连模式 ──
    companion object {
        const val DEFAULT_JM_MIRROR = "https://jm-proxy.us.ci"
    }

    fun jmProxyUrl(): String {
        val value = sp.getString("jm_proxy_url", null)?.trim().orEmpty()
        return if (value.isBlank() || value.contains("jm-proxy.storm-snow.workers.dev") || value.contains("jm-proxy.pages.dev")) DEFAULT_JM_MIRROR else value
    }

    fun setJmProxyUrl(url: String) {
        sp.edit().putString("jm_proxy_url", url.trim()).apply()
    }

    fun isJmDirectEnabled(): Boolean = sp.getBoolean("jm_direct_mode", false)

    fun setJmDirectEnabled(direct: Boolean) {
        sp.edit().putBoolean("jm_direct_mode", direct).apply()
    }

    // ── ESJ Zone 自定义反代 / Pages / Worker ──
    fun esjProxyUrl(): String {
        val value = sp.getString("esj_proxy_url", null)?.trim().orEmpty()
        return if (value.isBlank() || value.contains("esj-proxy.pages.dev")) "https://esj-proxy.us.ci" else value
    }

    fun setEsjProxyUrl(url: String) {
        sp.edit().putString("esj_proxy_url", url.trim()).apply()
    }

    // ── 实验性：公告通知铃铛 ──
    var isNoticeEnabled by mutableStateOf(sp.getBoolean("exp_notice_enabled", false))
        private set

    fun saveNoticeEnabled(enabled: Boolean) {
        isNoticeEnabled = enabled
        sp.edit().putBoolean("exp_notice_enabled", enabled).apply()
    }

    // ── 匿名书源健康度上报（仅在官方构建注入上报地址时生效） ──
    var isHealthReportEnabled by mutableStateOf(sp.getBoolean("health_report_enabled", true))
        private set

    fun saveHealthReportEnabled(enabled: Boolean) {
        isHealthReportEnabled = enabled
        sp.edit().putBoolean("health_report_enabled", enabled).apply()
        SourceHealthReporter.setEnabled(enabled)
    }

    fun noticeUrl(): String {
        val value = sp.getString("notice_api_url", null)?.trim().orEmpty()
        return if (value.isBlank() || value.contains("workers.dev")) "https://shijuan-notice.pages.dev/api/notices" else value
    }

    fun readNoticeId(): String = sp.getString("read_notice_id", "").orEmpty()

    fun setReadNoticeId(id: String) {
        sp.edit().putString("read_notice_id", id).apply()
    }

    // ── 实验性：Material 3 Expressive 动效与形态（仅经典 MD 主题下展示） ──
    var isM3ExpressiveEnabled by mutableStateOf(sp.getBoolean("exp_m3_expressive", false))
        private set

    fun saveM3ExpressiveEnabled(enabled: Boolean) {
        isM3ExpressiveEnabled = enabled
        sp.edit().putBoolean("exp_m3_expressive", enabled).apply()
    }

    // ── 主题风格与深色模式偏好 ──
    var currentThemeStyle by mutableIntStateOf(sp.getInt("app_theme_style", 0))
        private set
    var currentThemeMode by mutableIntStateOf(sp.getInt("app_theme_mode", 0))
        private set

    fun appThemeStyle(): Int = currentThemeStyle
    fun setAppThemeStyle(style: Int) {
        currentThemeStyle = style
        sp.edit().putInt("app_theme_style", style).apply()
    }

    fun appThemeMode(): Int = currentThemeMode
    fun setAppThemeMode(mode: Int) {
        currentThemeMode = mode
        sp.edit().putInt("app_theme_mode", mode).apply()
    }

    // ── 漠北本地 TTS 语气风格预设（calm / natural / expressive） ──
    fun ttsToneStyle(): String = sp.getString("tts_tone_style", "natural").orEmpty().ifBlank { "natural" }
    fun setTtsToneStyle(style: String) {
        sp.edit().putString("tts_tone_style", style).apply()
    }

    // ── 调色盘自定义种子颜色 ──
    var customThemeSeedColor: Int? by mutableStateOf(
        if (sp.contains("custom_theme_seed_color")) sp.getInt("custom_theme_seed_color", 0) else null
    )
        private set

    fun saveCustomThemeSeedColor(color: Int?) {
        customThemeSeedColor = color
        if (color != null) {
            sp.edit().putInt("custom_theme_seed_color", color).apply()
        } else {
            sp.edit().remove("custom_theme_seed_color").apply()
        }
    }

    // ── 全局自定义字体（应用于全应用 UI 与默认阅读器正文） ──
    var globalFontId: String by mutableStateOf(sp.getString("global_font_id", "") ?: "")
        private set

    fun saveGlobalFontId(fontId: String) {
        globalFontId = fontId
        sp.edit().putString("global_font_id", fontId).apply()
    }

    // ── 已读完书籍/漫画记录（带可自定义读完日期，驱动封面金边与阅读时间线） ──
    var finishedTick by mutableIntStateOf(0)
        private set

    private val finishedPrefs by lazy { StoreFinishedPrefs(sp) { finishedTick++ } }
    fun finishedBooks(): List<FinishedBookRecord> = finishedPrefs.finishedBooks()
    fun finishedKeys(): Set<String> = finishedPrefs.finishedKeys()
    fun finishedRecordOf(url: String, isComic: Boolean): FinishedBookRecord? = finishedPrefs.finishedRecordOf(url, isComic)
    private fun saveFinishedList(list: List<FinishedBookRecord>) = finishedPrefs.saveFinishedList(list)
    fun markBookFinished(book: Book, finishedDate: String = ReadingStatsStore.todayKey()) = finishedPrefs.markBookFinished(book, finishedDate)
    fun markComicFinished(comic: Comic, finishedDate: String = ReadingStatsStore.todayKey()) = finishedPrefs.markComicFinished(comic, finishedDate)
    fun updateFinishedDate(key: String, finishedDate: String) = finishedPrefs.updateFinishedDate(key, finishedDate)
    fun unmarkFinished(url: String, isComic: Boolean) = finishedPrefs.unmarkFinished(url, isComic)
    fun unmarkFinishedByKey(key: String) = finishedPrefs.unmarkFinishedByKey(key)


    // ── Cloudflare 优选 IP（默认开启，改善国内直连 CF 托管书源与反代节点的连通率） ──
    fun cfPreferredIpEnabled(): Boolean = sp.getBoolean("cf_preferred_ip_enabled", false)

    fun setCfPreferredIpEnabled(enabled: Boolean) {
        sp.edit().putBoolean("cf_preferred_ip_enabled", enabled).apply()
        Net.setCloudflarePreferredEnabled(enabled)
    }

    // ── 看板娘「SLIM酱」开关（默认开启，墨水屏模式下自动隐藏） ──
    var isMascotEnabled: Boolean by mutableStateOf(
        sp.getBoolean("mascot_slim_enabled", true)
    )
        private set

    fun saveMascotEnabled(enabled: Boolean) {
        isMascotEnabled = enabled
        sp.edit().putBoolean("mascot_slim_enabled", enabled).apply()
    }

    /** 记录应用冷启动累计次数（仅首次创建时递增），用于每第 10、20、30… 次启动触发 SLIM酱迎宾彩蛋 */
    fun incrementAndGetAppLaunchCount(): Int {
        val next = sp.getInt("mascot_app_launch_count", 0) + 1
        sp.edit().putInt("mascot_app_launch_count", next).apply()
        return next
    }

    fun getAppLaunchCount(): Int = sp.getInt("mascot_app_launch_count", 0)

    // ── 2027 新年庆典状态（一次性祝福弹窗 + 老用户限定全局背景） ──
    var newYearBgTick by mutableIntStateOf(0)
        private set

    fun newYear2027GreetingShown(): Boolean =
        sp.getBoolean("new_year_2027_greeting_shown", false)

    fun markNewYear2027GreetingShown() {
        sp.edit().putBoolean("new_year_2027_greeting_shown", true).apply()
    }

    fun newYear2027BgEnabled(): Boolean =
        sp.getBoolean("new_year_2027_bg_enabled", false)

    fun setNewYear2027BgEnabled(enabled: Boolean) {
        sp.edit().putBoolean("new_year_2027_bg_enabled", enabled).apply()
        newYearBgTick++
    }

    // ── 实验性功能：电子书模式（Kindle 墨水屏） ──
    var isEinkModeEnabled: Boolean by mutableStateOf(
        sp.getBoolean("eink_mode_enabled", false)
    )
        private set

    fun saveEinkModeEnabled(enabled: Boolean) {
        isEinkModeEnabled = enabled
        sp.edit().putBoolean("eink_mode_enabled", enabled).apply()
    }

    /** "oled" 或 "lcd" */
    var einkScreenType: String by mutableStateOf(
        sp.getString("eink_screen_type", "oled") ?: "oled"
    )
        private set

    fun saveEinkScreenType(type: String) {
        val norm = if (type == "lcd") "lcd" else "oled"
        einkScreenType = norm
        sp.edit().putString("eink_screen_type", norm).apply()
    }

    /** LCD 模式下是否使用黑色背景（false = 白色背景，true = 黑色背景） */
    var einkLcdDark: Boolean by mutableStateOf(
        sp.getBoolean("eink_lcd_dark", false)
    )
        private set

    fun saveEinkLcdDark(dark: Boolean) {
        einkLcdDark = dark
        sp.edit().putBoolean("eink_lcd_dark", dark).apply()
    }

    val isEinkDarkBackground: Boolean
        get() = isEinkModeEnabled && (einkScreenType == "oled" || einkLcdDark)

    // ── 实验性功能：开发者模式（完整日志 + 搜索诊断） ──
    var isDevModeEnabled: Boolean by mutableStateOf(
        sp.getBoolean("dev_mode_experimental_enabled", false)
    )
        private set

    fun saveDevModeEnabled(enabled: Boolean) {
        isDevModeEnabled = enabled
        DevLog.enabled = enabled
        sp.edit().putBoolean("dev_mode_experimental_enabled", enabled).apply()
        if (enabled) DevLog.d("DevMode", "开发者模式已开启，日志文件：${DevLog.logFilePath()}")
    }

    fun ttsSpeed(): Float = sp.getFloat("tts_speed", 1.0f).coerceIn(0.5f, 2.5f)
    fun setTtsSpeed(speed: Float) {
        sp.edit().putFloat("tts_speed", speed.coerceIn(0.5f, 2.5f)).apply()
    }

    fun ttsEngineMode(): String {
        val saved = sp.getString("tts_engine_mode", null)
        return when (saved) {
            "local_onnx", "system" -> saved
            else -> if (MobeiModelManager.isModelReady(context)) "local_onnx" else "system"
        }
    }

    fun setTtsEngineMode(mode: String) {
        val normalized = if (mode == "local_onnx") "local_onnx" else "system"
        sp.edit().putString("tts_engine_mode", normalized).apply()
    }

    fun ttsLocalSpeakerSid(): Int = sp.getInt("tts_local_speaker_sid", -1)
    fun setTtsLocalSpeakerSid(sid: Int) {
        sp.edit().putInt("tts_local_speaker_sid", sid).apply()
    }

    fun saveTtsProgress(chapterKey: String, segmentIndex: Int) {
        if (chapterKey.isBlank()) return
        sp.edit().putInt("tts_seg_${chapterKey.hashCode()}", segmentIndex.coerceAtLeast(0)).apply()
    }

    fun loadTtsProgress(chapterKey: String): Int {
        if (chapterKey.isBlank()) return 0
        return sp.getInt("tts_seg_${chapterKey.hashCode()}", 0).coerceAtLeast(0)
    }

    /** 批量写入小说阅读记忆（用于备份恢复与云同步合并） */
    fun saveRecords(items: List<ReadingRecord>) {
        val sorted = items.sortedByDescending { it.lastReadAt }.take(60)
        sp.edit().putString("records", ReadingRecord.listToJson(sorted)).apply()
        notifyShelfChanged()
    }

    /** 批量写入漫画阅读记忆（用于备份恢复与云同步合并） */
    fun saveComicRecords(items: List<ComicRecord>) {
        val sorted = items.filter { it.comic.sourceId != "jm" }
            .sortedByDescending { it.lastReadAt }
            .take(60)
        sp.edit().putString("comic_records", ComicRecord.listToJson(sorted)).apply()
        notifyShelfChanged()
    }

    /** 批量写入已读完记录（用于备份恢复与云同步合并） */
    fun saveFinishedBooks(items: List<FinishedBookRecord>) {
        saveFinishedList(items)
    }

    // ── 云同步配置（同步码与 WebDAV 密码经 SecureStore 加密保存） ──
    private val cloudSyncPrefs by lazy { StoreCloudSyncPrefs(sp) }
    fun cloudSyncConfig(): CloudSyncConfig = cloudSyncPrefs.cloudSyncConfig()
    fun saveCloudSyncConfig(cfg: CloudSyncConfig): Boolean = cloudSyncPrefs.saveCloudSyncConfig(cfg)


    /** 清除离线缓存；保留书架、阅读进度、搜索历史和应用设置。 */
    fun clearAll() {
        clearNovelCaches()
        runCatching { ComicDownloader.clearAll() }
        // 只清临时缓存，不触碰 files/imported 等书架数据目录。
        runCatching { context.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }
    }
}
