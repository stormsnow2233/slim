package com.storm.shijuan.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** 划线与批注的 5 种预设语义色 */
enum class NoteHighlightColor(
    val id: String,
    val label: String,
    val lightBgArgb: Int,
    val darkBgArgb: Int,
    val accentArgb: Int,
) {
    AMBER(
        id = "amber",
        label = "琥珀黄",
        lightBgArgb = 0x44E8A838,
        darkBgArgb = 0x4CD4A84F,
        accentArgb = 0xFFD98A1A.toInt(),
    ),
    BLUE(
        id = "blue",
        label = "天空蓝",
        lightBgArgb = 0x3D4F8EF7,
        darkBgArgb = 0x4C5C96F8,
        accentArgb = 0xFF3B82F6.toInt(),
    ),
    GREEN(
        id = "green",
        label = "森系绿",
        lightBgArgb = 0x3D34A853,
        darkBgArgb = 0x4C46B868,
        accentArgb = 0xFF16A34A.toInt(),
    ),
    PINK(
        id = "pink",
        label = "珊瑚粉",
        lightBgArgb = 0x3DE85D75,
        darkBgArgb = 0x4CEF6E85,
        accentArgb = 0xFFE11D48.toInt(),
    ),
    PURPLE(
        id = "purple",
        label = "淡紫",
        lightBgArgb = 0x3D9B6EF3,
        darkBgArgb = 0x4CAE85FA,
        accentArgb = 0xFF9333EA.toInt(),
    );

    fun bgArgb(isDarkPaper: Boolean, isEink: Boolean): Int {
        if (isEink) return if (isDarkPaper) 0x3DFFFFFF else 0x26000000
        return if (isDarkPaper) darkBgArgb else lightBgArgb
    }

    companion object {
        fun fromId(id: String?): NoteHighlightColor =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: AMBER
    }
}

/** 标签体系工具：普通标签全局复用，「人物/」分类按书归属 */
object NoteTags {
    const val CHARACTER_PREFIX = "人物/"
    val DEFAULT_GENERAL_TAGS = listOf("金句", "伏笔", "世界观", "名场面", "吐槽")

    fun normalize(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("#")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isBlank()) return ""
        if (cleaned.startsWith(CHARACTER_PREFIX)) {
            val name = cleaned.removePrefix(CHARACTER_PREFIX).trim()
            return if (name.isBlank()) "" else "$CHARACTER_PREFIX$name"
        }
        return cleaned
    }

    fun isCharacterTag(tag: String): Boolean {
        val norm = normalize(tag)
        return norm.startsWith(CHARACTER_PREFIX) && norm.length > CHARACTER_PREFIX.length
    }

    fun characterNameOf(tag: String): String? {
        val norm = normalize(tag)
        return if (norm.startsWith(CHARACTER_PREFIX) && norm.length > CHARACTER_PREFIX.length) {
            norm.removePrefix(CHARACTER_PREFIX)
        } else {
            null
        }
    }

    fun makeCharacterTag(characterName: String): String {
        val cleanName = characterName.trim()
            .removePrefix("#")
            .removePrefix(CHARACTER_PREFIX)
            .replace(Regex("[\\[\\]#/\\\\]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleanName.isBlank()) "" else "$CHARACTER_PREFIX$cleanName"
    }

    fun normalizeList(tags: Collection<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in tags) {
            val n = normalize(raw)
            if (n.isNotBlank()) out.add(n)
        }
        return out.toList()
    }
}

/** 单条句子划线 / 批注记录 */
data class BookNoteEntry(
    val id: String = newId(),
    val bookUrl: String,
    val bookTitle: String = "",
    val bookAuthor: String = "",
    val sourceId: String = "",
    val bookCover: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val quote: String,
    /** 章内段落下标或字符位置提示（用于同章内按原文顺序排列，-1 表示未知） */
    val paraOffset: Int = -1,
    val charOffset: Int = -1,
    val annotation: String = "",
    val color: NoteHighlightColor = NoteHighlightColor.AMBER,
    val tags: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
) {
    val hasAnnotation: Boolean get() = annotation.isNotBlank()

    val characterNames: List<String>
        get() = tags.mapNotNull { NoteTags.characterNameOf(it) }.distinct()

    val generalTags: List<String>
        get() = tags.filterNot { NoteTags.isCharacterTag(it) }.distinct()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("bookUrl", bookUrl)
        put("bookTitle", bookTitle)
        put("bookAuthor", bookAuthor)
        put("sourceId", sourceId)
        put("bookCover", bookCover)
        put("chapterIndex", chapterIndex)
        put("chapterTitle", chapterTitle)
        put("quote", quote)
        put("paraOffset", paraOffset)
        put("charOffset", charOffset)
        put("annotation", annotation)
        put("color", color.id)
        put("tags", JSONArray().apply { tags.forEach { put(it) } })
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

        fun fromJson(o: JSONObject): BookNoteEntry? {
            val bookUrl = o.optString("bookUrl").trim()
            val quote = o.optString("quote").trim()
            if (bookUrl.isBlank() || quote.isBlank()) return null
            val tagArr = o.optJSONArray("tags")
            val parsedTags = if (tagArr != null) {
                (0 until tagArr.length()).mapNotNull { i ->
                    tagArr.optString(i).takeIf { it.isNotBlank() }
                }
            } else {
                emptyList()
            }
            val created = o.optLong("createdAt", 0L).let { if (it > 0L) it else System.currentTimeMillis() }
            val updated = o.optLong("updatedAt", created).let { if (it > 0L) it else created }
            return BookNoteEntry(
                id = o.optString("id").ifBlank { newId() },
                bookUrl = bookUrl,
                bookTitle = o.optString("bookTitle"),
                bookAuthor = o.optString("bookAuthor"),
                sourceId = o.optString("sourceId"),
                bookCover = o.optString("bookCover"),
                chapterIndex = o.optInt("chapterIndex", 0).coerceAtLeast(0),
                chapterTitle = o.optString("chapterTitle"),
                quote = quote,
                paraOffset = o.optInt("paraOffset", -1),
                charOffset = o.optInt("charOffset", -1),
                annotation = o.optString("annotation"),
                color = NoteHighlightColor.fromId(o.optString("color")),
                tags = NoteTags.normalizeList(parsedTags),
                createdAt = created,
                updatedAt = updated,
            )
        }
    }
}

/** 单书笔记概览卡片数据 */
data class BookNoteSummary(
    val bookUrl: String,
    val bookTitle: String,
    val bookAuthor: String,
    val sourceId: String,
    val bookCover: String,
    val totalCount: Int,
    val annotationCount: Int,
    val characters: List<String>,
    val generalTags: List<String>,
    val lastUpdatedAt: Long,
)

/** 笔记搜索与多维筛选条件 */
data class NoteSearchQuery(
    val keyword: String = "",
    val bookUrl: String? = null,
    val character: String? = null,
    val tag: String? = null,
    val chapterIndex: Int? = null,
    val chapterKeyword: String = "",
    val color: NoteHighlightColor? = null,
    val onlyWithAnnotation: Boolean = false,
) {
    val isEmpty: Boolean
        get() = keyword.isBlank() &&
            bookUrl.isNullOrBlank() &&
            character.isNullOrBlank() &&
            tag.isNullOrBlank() &&
            chapterIndex == null &&
            chapterKeyword.isBlank() &&
            color == null &&
            !onlyWithAnnotation
}

/** Obsidian Vault 本地同步配置 */
data class ObsidianSyncConfig(
    val treeUri: String = "",
    val treeLabel: String = "",
    val subDir: String = "SLIM",
    val autoSync: Boolean = true,
    val lastSyncAt: Long = 0L,
    val lastSyncOk: Boolean = false,
    val lastSyncMessage: String = "",
) {
    val isConfigured: Boolean get() = treeUri.isNotBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        put("treeUri", treeUri)
        put("treeLabel", treeLabel)
        put("subDir", subDir)
        put("autoSync", autoSync)
        put("lastSyncAt", lastSyncAt)
        put("lastSyncOk", lastSyncOk)
        put("lastSyncMessage", lastSyncMessage)
    }

    companion object {
        fun fromJson(raw: String?): ObsidianSyncConfig {
            if (raw.isNullOrBlank()) return ObsidianSyncConfig()
            return runCatching {
                val o = JSONObject(raw)
                ObsidianSyncConfig(
                    treeUri = o.optString("treeUri"),
                    treeLabel = o.optString("treeLabel"),
                    subDir = o.optString("subDir", "SLIM"),
                    autoSync = o.optBoolean("autoSync", true),
                    lastSyncAt = o.optLong("lastSyncAt", 0L),
                    lastSyncOk = o.optBoolean("lastSyncOk", false),
                    lastSyncMessage = o.optString("lastSyncMessage"),
                )
            }.getOrDefault(ObsidianSyncConfig())
        }
    }
}

/** 笔记查询、排序、聚合与双向合并引擎（纯 JVM 可测） */
object NoteQueryEngine {

    fun computeBookId(bookUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(bookUrl.trim().toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { "%02x".format(it) }
        return "slim-$hex"
    }

    fun filter(entries: List<BookNoteEntry>, query: NoteSearchQuery): List<BookNoteEntry> {
        val kw = query.keyword.trim()
        val chKw = query.chapterKeyword.trim()
        val charFilter = query.character?.trim()?.removePrefix(NoteTags.CHARACTER_PREFIX)?.takeIf { it.isNotBlank() }
        val tagFilter = query.tag?.let { NoteTags.normalize(it) }?.takeIf { it.isNotBlank() }

        return entries.filter { e ->
            if (!query.bookUrl.isNullOrBlank() && e.bookUrl != query.bookUrl) return@filter false
            if (query.onlyWithAnnotation && !e.hasAnnotation) return@filter false
            if (query.color != null && e.color != query.color) return@filter false
            if (query.chapterIndex != null && e.chapterIndex != query.chapterIndex) return@filter false
            if (charFilter != null) {
                val matchedChar = e.characterNames.any { it.equals(charFilter, ignoreCase = true) || it.contains(charFilter, ignoreCase = true) }
                if (!matchedChar) return@filter false
            }
            if (tagFilter != null) {
                if (e.tags.none { it.equals(tagFilter, ignoreCase = true) }) return@filter false
            }
            if (chKw.isNotBlank()) {
                val chLabel = e.chapterTitle.ifBlank { "第${e.chapterIndex + 1}章" }
                val hitChapter = chLabel.contains(chKw, ignoreCase = true) ||
                    (e.chapterIndex + 1).toString() == chKw
                if (!hitChapter) return@filter false
            }
            if (kw.isNotBlank()) {
                val hit = e.quote.contains(kw, ignoreCase = true) ||
                    e.annotation.contains(kw, ignoreCase = true) ||
                    e.chapterTitle.contains(kw, ignoreCase = true) ||
                    e.bookTitle.contains(kw, ignoreCase = true) ||
                    e.bookAuthor.contains(kw, ignoreCase = true) ||
                    e.tags.any { it.contains(kw, ignoreCase = true) }
                if (!hit) return@filter false
            }
            true
        }
    }

    /** 按章节正序 + 章内原文顺序排列 */
    fun sortForBook(entries: List<BookNoteEntry>): List<BookNoteEntry> = entries.sortedWith(
        compareBy<BookNoteEntry>(
            { it.chapterIndex },
            { if (it.paraOffset >= 0) it.paraOffset else Int.MAX_VALUE },
            { if (it.charOffset >= 0) it.charOffset else Int.MAX_VALUE },
            { it.createdAt },
            { it.id },
        )
    )

    /** 按最近更新时间倒序排列 */
    fun sortByRecent(entries: List<BookNoteEntry>): List<BookNoteEntry> = entries.sortedWith(
        compareByDescending<BookNoteEntry> { it.updatedAt }
            .thenByDescending { it.createdAt }
            .thenBy { it.id }
    )

    /** 按书籍汇总每本书的独立笔记概况 */
    fun summarizeByBook(entries: List<BookNoteEntry>): List<BookNoteSummary> {
        if (entries.isEmpty()) return emptyList()
        return entries.groupBy { it.bookUrl }.map { (url, list) ->
            val latest = list.maxByOrNull { it.updatedAt } ?: list.first()
            val title = list.firstNotNullOfOrNull { it.bookTitle.takeIf(String::isNotBlank) } ?: url
            val author = list.firstNotNullOfOrNull { it.bookAuthor.takeIf(String::isNotBlank) }.orEmpty()
            val sourceId = list.firstNotNullOfOrNull { it.sourceId.takeIf(String::isNotBlank) }.orEmpty()
            val cover = list.firstNotNullOfOrNull { it.bookCover.takeIf(String::isNotBlank) }.orEmpty()
            val chars = list.flatMap { it.characterNames }.distinct()
            val genTags = list.flatMap { it.generalTags }.distinct()
            BookNoteSummary(
                bookUrl = url,
                bookTitle = title,
                bookAuthor = author,
                sourceId = sourceId,
                bookCover = cover,
                totalCount = list.size,
                annotationCount = list.count { it.hasAnnotation },
                characters = chars,
                generalTags = genTags,
                lastUpdatedAt = latest.updatedAt,
            )
        }.sortedByDescending { it.lastUpdatedAt }
    }

    /**
     * 双向合并两份笔记列表（用于云同步与备份恢复）：
     * - 优先按 id 匹配，其次按 (bookUrl, chapterIndex, quote) 匹配
     * - 保留 updatedAt 更新的一方，平局时保留内容更丰富（有批注/标签更多）的一方
     * - 保留较早的 createdAt 与更完整的书籍元数据
     */
    fun mergeNotes(
        local: List<BookNoteEntry>,
        remote: List<BookNoteEntry>,
        tombstones: List<DeletedEntry> = emptyList(),
    ): List<BookNoteEntry> {
        val byId = LinkedHashMap<String, BookNoteEntry>()
        val contentKeyToId = HashMap<Triple<String, Int, String>, String>()
        val noteTombstones = if (tombstones.isNotEmpty()) {
            TombstoneLogic.indexByType(tombstones, DeletedEntry.TYPE_NOTE)
        } else {
            emptyMap()
        }

        fun contentKey(e: BookNoteEntry) = Triple(e.bookUrl.trim(), e.chapterIndex, e.quote.trim())

        fun mergePair(a: BookNoteEntry, b: BookNoteEntry): BookNoteEntry {
            val pickB = when {
                b.updatedAt != a.updatedAt -> b.updatedAt > a.updatedAt
                b.hasAnnotation != a.hasAnnotation -> b.hasAnnotation
                b.tags.size != a.tags.size -> b.tags.size > a.tags.size
                else -> b.annotation.length > a.annotation.length
            }
            val winner = if (pickB) b else a
            val other = if (pickB) a else b
            val earliestCreated = when {
                a.createdAt > 0L && b.createdAt > 0L -> minOf(a.createdAt, b.createdAt)
                else -> maxOf(a.createdAt, b.createdAt)
            }
            return winner.copy(
                bookTitle = winner.bookTitle.ifBlank { other.bookTitle },
                bookAuthor = winner.bookAuthor.ifBlank { other.bookAuthor },
                sourceId = winner.sourceId.ifBlank { other.sourceId },
                bookCover = winner.bookCover.ifBlank { other.bookCover },
                chapterTitle = winner.chapterTitle.ifBlank { other.chapterTitle },
                paraOffset = if (winner.paraOffset >= 0) winner.paraOffset else other.paraOffset,
                charOffset = if (winner.charOffset >= 0) winner.charOffset else other.charOffset,
                tags = NoteTags.normalizeList(winner.tags),
                createdAt = earliestCreated,
                updatedAt = maxOf(a.updatedAt, b.updatedAt),
            )
        }

        fun insert(entry: BookNoteEntry) {
            val cleaned = entry.copy(
                quote = entry.quote.trim(),
                tags = NoteTags.normalizeList(entry.tags),
            )
            if (cleaned.bookUrl.isBlank() || cleaned.quote.isBlank()) return
            val cKey = contentKey(cleaned)
            val existingById = byId[cleaned.id]
            if (existingById != null) {
                val merged = mergePair(existingById, cleaned)
                byId[merged.id] = merged
                contentKeyToId[contentKey(merged)] = merged.id
                return
            }
            val matchedId = contentKeyToId[cKey]
            val existingByContent = matchedId?.let { byId[it] }
            if (existingByContent != null) {
                val merged = mergePair(existingByContent, cleaned)
                byId.remove(existingByContent.id)
                byId[merged.id] = merged
                contentKeyToId[cKey] = merged.id
                return
            }
            byId[cleaned.id] = cleaned
            contentKeyToId[cKey] = cleaned.id
        }

        for (e in local) insert(e)
        for (e in remote) insert(e)
        val survivors = if (noteTombstones.isEmpty()) {
            byId.values.toList()
        } else {
            byId.values.filterNot { TombstoneLogic.isNoteDeleted(it, noteTombstones) }
        }
        return sortByRecent(survivors)
    }

    /** 将笔记列表投影为旧版 v2 划线映射结构（保持向后兼容） */
    fun toLegacyHighlightsMap(entries: List<BookNoteEntry>): Map<String, Map<Int, List<String>>> {
        val out = LinkedHashMap<String, Map<Int, List<String>>>()
        val byBook = entries.groupBy { it.bookUrl }
        for ((url, bookEntries) in byBook) {
            val sorted = sortForBook(bookEntries)
            val chMap = LinkedHashMap<Int, List<String>>()
            for ((chIdx, list) in sorted.groupBy { it.chapterIndex }) {
                val quotes = list.map { it.quote.trim() }.filter { it.isNotBlank() }.distinct().take(200)
                if (quotes.isNotEmpty()) chMap[chIdx] = quotes
            }
            if (chMap.isNotEmpty()) out[url] = chMap
        }
        return out
    }
}

/**
 * 独立的原子文件持久化阅读笔记存储：
 * - 不挤占 SharedPreferences 体积
 * - 支持多色划线、句子批注、全局普通标签与按书隔离的「人物/」标签
 * - 所有写入均使用 tmp -> rename 原子落盘
 */
class ReadingNotesStore(
    private val notesFile: File,
    private val tagsFile: File,
    private val tombstoneStore: TombstoneStore? = null,
) {
    private var loaded = false
    private val entries = ArrayList<BookNoteEntry>()
    private val customGeneralTags = LinkedHashSet<String>()

    /** 任意书籍笔记变更后的回调（驱动 UI tick 与 Obsidian 实时自动同步） */
    @Volatile
    var onBookNotesChanged: ((bookUrl: String) -> Unit)? = null

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        entries.clear()
        customGeneralTags.clear()
        if (notesFile.exists()) {
            runCatching {
                val raw = notesFile.readText(Charsets.UTF_8)
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { BookNoteEntry.fromJson(it) }?.let { entries.add(it) }
                }
            }
        }
        if (tagsFile.exists()) {
            runCatching {
                val raw = tagsFile.readText(Charsets.UTF_8)
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val t = NoteTags.normalize(arr.optString(i))
                    if (t.isNotBlank() && !NoteTags.isCharacterTag(t)) {
                        customGeneralTags.add(t)
                    }
                }
            }
        }
    }

    @Synchronized
    private fun persistNotes() {
        val arr = JSONArray()
        for (e in entries) arr.put(e.toJson())
        atomicWriteText(notesFile, arr.toString())
    }

    @Synchronized
    private fun persistTags() {
        val arr = JSONArray()
        for (t in customGeneralTags) arr.put(t)
        atomicWriteText(tagsFile, arr.toString())
    }

    private fun atomicWriteText(target: File, content: String) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun allNotes(): List<BookNoteEntry> {
        ensureLoaded()
        return NoteQueryEngine.sortByRecent(entries)
    }

    @Synchronized
    fun notesForBook(bookUrl: String): List<BookNoteEntry> {
        if (bookUrl.isBlank()) return emptyList()
        ensureLoaded()
        return NoteQueryEngine.sortForBook(entries.filter { it.bookUrl == bookUrl })
    }

    @Synchronized
    fun notesForChapter(bookUrl: String, chapterIndex: Int): List<BookNoteEntry> {
        if (bookUrl.isBlank()) return emptyList()
        ensureLoaded()
        return NoteQueryEngine.sortForBook(
            entries.filter { it.bookUrl == bookUrl && it.chapterIndex == chapterIndex }
        )
    }

    @Synchronized
    fun noteCountForBook(bookUrl: String): Int {
        if (bookUrl.isBlank()) return 0
        ensureLoaded()
        return entries.count { it.bookUrl == bookUrl }
    }

    @Synchronized
    fun noteById(id: String): BookNoteEntry? {
        ensureLoaded()
        return entries.firstOrNull { it.id == id }
    }

    @Synchronized
    fun findMatchingNote(bookUrl: String, chapterIndex: Int, quote: String): BookNoteEntry? {
        val norm = quote.trim()
        if (bookUrl.isBlank() || norm.isBlank()) return null
        ensureLoaded()
        return entries.firstOrNull {
            it.bookUrl == bookUrl && it.chapterIndex == chapterIndex && it.quote.trim() == norm
        } ?: entries.firstOrNull {
            it.bookUrl == bookUrl && it.chapterIndex == chapterIndex &&
                (it.quote.contains(norm) || norm.contains(it.quote))
        }
    }

    @Synchronized
    fun upsertNote(entry: BookNoteEntry, notify: Boolean = true): BookNoteEntry {
        ensureLoaded()
        val now = System.currentTimeMillis()
        val normalizedTags = NoteTags.normalizeList(entry.tags)
        val cleanEntry = entry.copy(
            quote = entry.quote.trim(),
            annotation = entry.annotation.trim(),
            tags = normalizedTags,
            createdAt = if (entry.createdAt > 0L) entry.createdAt else now,
            updatedAt = if (entry.updatedAt > 0L) entry.updatedAt else now,
        )
        var tagsDirty = false
        for (t in normalizedTags) {
            if (!NoteTags.isCharacterTag(t) && t !in NoteTags.DEFAULT_GENERAL_TAGS && customGeneralTags.add(t)) {
                tagsDirty = true
            }
        }
        val idx = entries.indexOfFirst { it.id == cleanEntry.id }
        val saved = if (idx >= 0) {
            val prev = entries[idx]
            val merged = cleanEntry.copy(
                createdAt = minOf(prev.createdAt, cleanEntry.createdAt),
                updatedAt = maxOf(now, cleanEntry.updatedAt),
                bookTitle = cleanEntry.bookTitle.ifBlank { prev.bookTitle },
                bookAuthor = cleanEntry.bookAuthor.ifBlank { prev.bookAuthor },
                sourceId = cleanEntry.sourceId.ifBlank { prev.sourceId },
                bookCover = cleanEntry.bookCover.ifBlank { prev.bookCover },
                chapterTitle = cleanEntry.chapterTitle.ifBlank { prev.chapterTitle },
                paraOffset = if (cleanEntry.paraOffset >= 0) cleanEntry.paraOffset else prev.paraOffset,
                charOffset = if (cleanEntry.charOffset >= 0) cleanEntry.charOffset else prev.charOffset,
            )
            entries[idx] = merged
            merged
        } else {
            entries.add(cleanEntry)
            cleanEntry
        }
        persistNotes()
        tombstoneStore?.markRestored(DeletedEntry.TYPE_NOTE, saved.id, restoredAt = saved.updatedAt)
        if (tagsDirty) persistTags()
        if (notify) onBookNotesChanged?.invoke(saved.bookUrl)
        return saved
    }

    @Synchronized
    fun deleteNote(id: String, notify: Boolean = true): BookNoteEntry? {
        ensureLoaded()
        val idx = entries.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val removed = entries.removeAt(idx)
        tombstoneStore?.recordDeletion(DeletedEntry.TYPE_NOTE, removed.id)
        persistNotes()
        if (notify) onBookNotesChanged?.invoke(removed.bookUrl)
        return removed
    }

    @Synchronized
    fun deleteNotesForBook(bookUrl: String, notify: Boolean = true): Int {
        if (bookUrl.isBlank()) return 0
        ensureLoaded()
        val removedIds = entries.filter { it.bookUrl == bookUrl }.map { it.id }
        if (removedIds.isEmpty()) return 0
        entries.removeAll { it.bookUrl == bookUrl }
        val now = System.currentTimeMillis()
        for (id in removedIds) {
            tombstoneStore?.recordDeletion(DeletedEntry.TYPE_NOTE, id, deletedAt = now)
        }
        persistNotes()
        if (notify) onBookNotesChanged?.invoke(bookUrl)
        return removedIds.size
    }

    /** 换源时将旧源 URL 下的笔记无缝迁移到新源书籍 */
    @Synchronized
    fun migrateBookUrl(oldBookUrl: String, newBook: Book, notify: Boolean = true): Int {
        if (oldBookUrl.isBlank() || newBook.url.isBlank() || oldBookUrl == newBook.url) return 0
        ensureLoaded()
        var changed = 0
        val now = System.currentTimeMillis()
        for (i in entries.indices) {
            val e = entries[i]
            if (e.bookUrl == oldBookUrl) {
                entries[i] = e.copy(
                    bookUrl = newBook.url,
                    bookTitle = newBook.name.ifBlank { e.bookTitle },
                    bookAuthor = newBook.author.ifBlank { e.bookAuthor },
                    sourceId = newBook.sourceId.ifBlank { e.sourceId },
                    bookCover = newBook.cover.ifBlank { e.bookCover },
                    updatedAt = now,
                )
                changed++
            }
        }
        if (changed > 0) {
            persistNotes()
            if (notify) onBookNotesChanged?.invoke(newBook.url)
        }
        return changed
    }

    @Synchronized
    fun replaceAllNotes(newEntries: List<BookNoteEntry>, notify: Boolean = true) {
        ensureLoaded()
        val affectedBooks = LinkedHashSet<String>()
        entries.forEach { affectedBooks.add(it.bookUrl) }
        entries.clear()
        for (e in newEntries) {
            if (e.bookUrl.isNotBlank() && e.quote.isNotBlank()) {
                entries.add(e.copy(quote = e.quote.trim(), tags = NoteTags.normalizeList(e.tags)))
                affectedBooks.add(e.bookUrl)
            }
        }
        persistNotes()
        if (notify) {
            for (url in affectedBooks) onBookNotesChanged?.invoke(url)
        }
    }

    /** 无损导入旧版纯文本划线（去重，不覆盖已有结构化批注） */
    @Synchronized
    fun importLegacyHighlights(
        legacyByBook: Map<String, Map<Int, List<String>>>,
        bookLookup: (String) -> Book?,
        chapterTitleLookup: (String, Int) -> String,
    ): Int {
        ensureLoaded()
        var imported = 0
        val now = System.currentTimeMillis()
        for ((bookUrl, chMap) in legacyByBook) {
            if (bookUrl.isBlank()) continue
            val book = bookLookup(bookUrl)
            for ((chIdx, quotes) in chMap) {
                val chTitle = chapterTitleLookup(bookUrl, chIdx)
                for (rawQuote in quotes) {
                    val q = rawQuote.trim()
                    if (q.isBlank()) continue
                    val exists = entries.any {
                        it.bookUrl == bookUrl && it.chapterIndex == chIdx &&
                            (it.quote == q || it.quote.contains(q) || q.contains(it.quote))
                    }
                    if (!exists) {
                        entries.add(
                            BookNoteEntry(
                                id = BookNoteEntry.newId(),
                                bookUrl = bookUrl,
                                bookTitle = book?.name.orEmpty(),
                                bookAuthor = book?.author.orEmpty(),
                                sourceId = book?.sourceId.orEmpty(),
                                bookCover = book?.cover.orEmpty(),
                                chapterIndex = chIdx.coerceAtLeast(0),
                                chapterTitle = chTitle,
                                quote = q,
                                createdAt = now,
                                updatedAt = now,
                            )
                        )
                        imported++
                    }
                }
            }
        }
        if (imported > 0) {
            persistNotes()
        }
        return imported
    }

    /** 获取全局普通标签池（默认预置 + 用户自定义 + 笔记中已使用） */
    @Synchronized
    fun availableGeneralTags(): List<String> {
        ensureLoaded()
        val out = LinkedHashSet<String>()
        out.addAll(NoteTags.DEFAULT_GENERAL_TAGS)
        out.addAll(customGeneralTags)
        for (e in entries) {
            out.addAll(e.generalTags)
        }
        return out.toList()
    }

    @Synchronized
    fun addCustomGeneralTag(rawTag: String): String {
        ensureLoaded()
        val norm = NoteTags.normalize(rawTag)
        if (norm.isBlank() || NoteTags.isCharacterTag(norm)) return ""
        if (norm !in NoteTags.DEFAULT_GENERAL_TAGS && customGeneralTags.add(norm)) {
            persistTags()
        }
        return norm
    }

    @Synchronized
    fun removeCustomGeneralTag(tag: String) {
        ensureLoaded()
        if (customGeneralTags.remove(NoteTags.normalize(tag))) {
            persistTags()
        }
    }

    /** 获取指定书籍已出现的人物名列表（按书隔离） */
    @Synchronized
    fun charactersForBook(bookUrl: String): List<String> {
        if (bookUrl.isBlank()) return emptyList()
        ensureLoaded()
        return entries
            .filter { it.bookUrl == bookUrl }
            .flatMap { it.characterNames }
            .distinct()
    }

    /** 获取全库出现过的所有人物名（供全局跨书搜索筛选） */
    @Synchronized
    fun allCharacters(): List<String> {
        ensureLoaded()
        return entries.flatMap { it.characterNames }.distinct()
    }
}
