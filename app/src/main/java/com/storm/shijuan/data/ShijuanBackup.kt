package com.storm.shijuan.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 拾卷私有二进制书架备份与云同步格式 (.shijuan)
 *
 * 文件结构（大端序）：
 * - [0..7]   Magic: "SHIJUAN\x01" (8 bytes)
 * - [8..9]   Format Version: uint16（v1 = 基础书架/进度；v2 = 扩展漫画进度、阅读记录、已读完与划线）
 * - [10..11] Flags: uint16 (bit 0 = GZIP + 密钥流掩码)
 * - [12..19] ExportedAt: int64 (导出时间戳 ms)
 * - [20..23] PayloadCRC32: int32 (解压后二进制载荷的 CRC-32 校验码)
 * - [24..]   Masked Compressed Payload: GZIP 压缩后的二进制记录流经 SHA-256 密钥流异或掩码
 */
object ShijuanBackup {
    private val MAGIC = byteArrayOf(
        'S'.code.toByte(),
        'H'.code.toByte(),
        'I'.code.toByte(),
        'J'.code.toByte(),
        'U'.code.toByte(),
        'A'.code.toByte(),
        'N'.code.toByte(),
        0x01,
    )
    private const val FORMAT_VERSION_V1 = 1
    private const val FORMAT_VERSION_V2 = 2
    private const val FORMAT_VERSION_V3 = 3
    private const val FORMAT_VERSION_V4 = 4
    private const val FORMAT_VERSION = 5
    private const val FLAG_GZIP_MASKED = 0x0001
    private const val HEADER_SIZE = 24
    private const val MAX_STR_BYTES = 2 * 1024 * 1024 // 2 MB 防畸形文件保护

    data class BackupData(
        val exportedAt: Long,
        val novels: List<ShelfItem>,
        val comics: List<Comic>,
        val progresses: Map<String, Store.BookProgress>,
        val comicRecords: List<ComicRecord> = emptyList(),
        val readingRecords: List<ReadingRecord> = emptyList(),
        val finishedBooks: List<FinishedBookRecord> = emptyList(),
        val highlights: Map<String, Map<Int, List<String>>> = emptyMap(),
        val notes: List<BookNoteEntry> = emptyList(),
        val tombstones: List<DeletedEntry> = emptyList(),
        val tombstoneHorizonMs: Long = 0L,
        val deviceWatermarks: Map<String, Long> = emptyMap(),
    )

    data class ImportResult(
        val addedNovels: Int,
        val addedComics: Int,
        val totalNovels: Int,
        val totalComics: Int,
    )

    fun snapshotFromStore(store: Store, includeHighlights: Boolean = true): BackupData {
        if (includeHighlights) {
            store.migrateLegacyHighlightsIfNeeded()
        }
        val novels = store.shelf()
        val comics = store.comicShelf()
        val readingRecords = store.records()
        val comicRecords = store.comicRecords().filter { it.comic.sourceId != "jm" }
        val finishedBooks = store.finishedBooks()
        val tombstones = store.tombstoneStore.all()
        val tombstoneHorizonMs = store.tombstoneStore.horizonMs()
        val deviceWatermarks = store.tombstoneStore.watermarks()

        val allNovelUrls = LinkedHashSet<String>()
        for (item in novels) if (item.book.url.isNotBlank()) allNovelUrls.add(item.book.url)
        for (rec in readingRecords) if (rec.book.url.isNotBlank()) allNovelUrls.add(rec.book.url)

        val notes = if (includeHighlights) store.notesStore.allNotes() else emptyList()
        val highlights = LinkedHashMap<String, Map<Int, List<String>>>()
        if (includeHighlights) {
            highlights.putAll(NoteQueryEngine.toLegacyHighlightsMap(notes))
        }

        val legacyMigrated = if (includeHighlights) store.isLegacyHighlightsMigrated() else true
        val progresses = LinkedHashMap<String, Store.BookProgress>()
        for (url in allNovelUrls) {
            progresses[url] = store.loadBookProgress(url)
            if (includeHighlights && !legacyMigrated && url !in highlights) {
                val hl = store.loadAllBookHighlights(url)
                if (hl.isNotEmpty()) highlights[url] = hl
            }
        }
        return BackupData(
            exportedAt = System.currentTimeMillis(),
            novels = novels,
            comics = comics,
            progresses = progresses,
            comicRecords = comicRecords,
            readingRecords = readingRecords,
            finishedBooks = finishedBooks,
            highlights = highlights,
            notes = notes,
            tombstones = tombstones,
            tombstoneHorizonMs = tombstoneHorizonMs,
            deviceWatermarks = deviceWatermarks,
        )
    }

    fun exportToBytes(store: Store, includeHighlights: Boolean = true): ByteArray =
        encode(snapshotFromStore(store, includeHighlights))

    /** 计算与 exportedAt / deviceWatermarks 无关的稳定内容指纹（用于自动同步判断本地/云端是否真正有变动） */
    fun contentFingerprint(data: BackupData): String {
        val canonical = BackupData(
            exportedAt = 0L,
            novels = data.novels.sortedWith(compareBy({ it.book.sourceId }, { it.book.url })),
            comics = data.comics.filter { it.sourceId != "jm" }.sortedWith(compareBy({ it.sourceId }, { it.url })),
            progresses = data.progresses.toSortedMap(),
            comicRecords = data.comicRecords.filter { it.comic.sourceId != "jm" }.sortedBy { it.comic.url },
            readingRecords = data.readingRecords.sortedWith(compareBy({ it.book.sourceId }, { it.book.url })),
            finishedBooks = data.finishedBooks.sortedBy { it.key },
            highlights = data.highlights.entries
                .sortedBy { it.key }
                .associate { (u, chMap) -> u to chMap.toSortedMap() },
            notes = data.notes.sortedWith(compareBy({ it.bookUrl }, { it.chapterIndex }, { it.id })),
            tombstones = data.tombstones.sortedWith(
                compareBy({ it.entityType }, { it.entityId }, { it.deletedAt }, { it.restoredAt }, { it.revision })
            ),
            tombstoneHorizonMs = data.tombstoneHorizonMs,
            deviceWatermarks = emptyMap(),
        )
        val raw = buildBinaryPayload(canonical, FORMAT_VERSION)
        return CloudSyncCrypto.sha256Hex(raw)
    }

    /**
     * 智能双向合并两份备份：
     * - 维护设备确认水位（deviceWatermarks）与墓碑地平线（tombstoneHorizonMs）
     * - 优先合并并水位感知 GC 裁剪删除墓碑（180 天 / 全活跃设备已确认 + 30 天缓冲 / 2000 条上限）
     * - 若本机为超长期离线设备（localLastSyncAt < remote.tombstoneHorizonMs），自动丢弃本机在云端地平线之前且云端已不存在的旧数据，防止 GC 后复活，同时保留地平线之后的新增/编辑内容
     * - 重新添加的条目保留 restoredAt > deletedAt 墓碑记录，保证多设备一致收敛
     */
    fun mergeBackupData(
        local: BackupData,
        remote: BackupData,
        includeNewShelfBooks: Boolean = true,
        nowMs: Long = maxOf(System.currentTimeMillis(), maxOf(local.exportedAt, remote.exportedAt)),
        localLastSyncAt: Long = 0L,
        localDeviceId: String = "",
    ): BackupData {
        // 0. 合并设备确认水位与删除墓碑（含墓碑地平线推进）
        val mergedWatermarks = TombstoneLogic.mergeDeviceWatermarks(
            local = local.deviceWatermarks,
            remote = remote.deviceWatermarks,
            currentDeviceId = localDeviceId,
            nowMs = nowMs,
        )
        val tombPrune = TombstoneLogic.mergeAndPruneWithHorizon(
            local = local.tombstones,
            remote = remote.tombstones,
            existingHorizonMs = maxOf(local.tombstoneHorizonMs, remote.tombstoneHorizonMs),
            deviceWatermarks = mergedWatermarks,
            nowMs = nowMs,
        )
        val mergedTombstones = tombPrune.tombstones
        val mergedHorizon = tombPrune.tombstoneHorizonMs
        val novelTombstones = TombstoneLogic.indexByType(mergedTombstones, DeletedEntry.TYPE_NOVEL)
        val comicTombstones = TombstoneLogic.indexByType(mergedTombstones, DeletedEntry.TYPE_COMIC)
        val noteTombstones = TombstoneLogic.indexByType(mergedTombstones, DeletedEntry.TYPE_NOTE)

        // 超长期离线设备恢复策略：本机上次同步早于云端已 GC 的墓碑地平线
        val staleLocal = TombstoneLogic.isStaleDevice(localLastSyncAt, remote.tombstoneHorizonMs)
        val remoteHorizon = remote.tombstoneHorizonMs

        // 1. 漫画阅读记录先合并（为漫画书架 LWW 墓碑仲裁提供最新时间戳）
        val comicRecMap = LinkedHashMap<String, ComicRecord>()
        for (r in local.comicRecords) if (r.comic.sourceId != "jm") comicRecMap[r.comic.url] = r
        for (r in remote.comicRecords) {
            if (r.comic.sourceId == "jm") continue
            val cur = comicRecMap[r.comic.url]
            comicRecMap[r.comic.url] = if (cur == null) r else mergeComicRecord(cur, r)
        }
        val mergedComicRecords = comicRecMap.values.sortedByDescending { it.lastReadAt }.take(60)
        val comicReadTimeByUrl = comicRecMap.mapValues { it.value.lastReadAt }

        // 2. 小说书架合并 + 墓碑过滤 + 长期离线预地平线防复活
        val remoteNovelKeys = remote.novels.mapTo(HashSet()) { it.book.url to it.book.sourceId }
        val novelMap = LinkedHashMap<Pair<String, String>, ShelfItem>()
        for (item in local.novels) {
            val key = item.book.url to item.book.sourceId
            val itemTs = maxOf(item.lastReadAt, item.addedAt)
            if (staleLocal && key !in remoteNovelKeys && itemTs <= remoteHorizon) {
                continue
            }
            novelMap[key] = item
        }
        for (item in remote.novels) {
            val key = item.book.url to item.book.sourceId
            val cur = novelMap[key]
            if (cur != null) {
                novelMap[key] = mergeShelfItem(cur, item)
            } else if (includeNewShelfBooks) {
                novelMap[key] = item
            }
        }
        val mergedNovels = novelMap.values
            .filterNot { TombstoneLogic.isNovelDeleted(it, novelTombstones) }
            .sortedByDescending { maxOf(it.lastReadAt, it.addedAt) }

        // 3. 漫画书架合并 + 墓碑过滤 + 长期离线预地平线防复活
        val remoteComicKeys = remote.comics.mapTo(HashSet()) { it.url to it.sourceId }
        val comicMap = LinkedHashMap<Pair<String, String>, Comic>()
        for (c in local.comics) {
            if (c.sourceId == "jm") continue
            val key = c.url to c.sourceId
            val cTs = comicReadTimeByUrl[c.url] ?: 0L
            if (staleLocal && key !in remoteComicKeys && cTs <= remoteHorizon) {
                continue
            }
            comicMap[key] = c
        }
        for (c in remote.comics) {
            if (c.sourceId == "jm") continue
            val key = c.url to c.sourceId
            val cur = comicMap[key]
            if (cur != null) {
                comicMap[key] = mergeComicMeta(cur, c)
            } else if (includeNewShelfBooks) {
                comicMap[key] = c
            }
        }
        val mergedComics = comicMap.values
            .filterNot { TombstoneLogic.isComicDeleted(it, comicReadTimeByUrl, comicTombstones) }
            .toList()

        // 4. 小说阅读记忆合并
        val recMap = LinkedHashMap<Pair<String, String>, ReadingRecord>()
        for (r in local.readingRecords) recMap[r.book.url to r.book.sourceId] = r
        for (r in remote.readingRecords) {
            val key = r.book.url to r.book.sourceId
            val cur = recMap[key]
            recMap[key] = if (cur == null) r else mergeReadingRecord(cur, r)
        }
        val mergedRecords = recMap.values.sortedByDescending { it.lastReadAt }.take(60)

        // 5. 小说精细进度合并（优先参考各侧的 lastReadAt）
        val localReadTime = HashMap<String, Long>()
        for (item in local.novels) localReadTime[item.book.url] = maxOf(localReadTime[item.book.url] ?: 0L, item.lastReadAt)
        for (rec in local.readingRecords) localReadTime[rec.book.url] = maxOf(localReadTime[rec.book.url] ?: 0L, rec.lastReadAt)
        val remoteReadTime = HashMap<String, Long>()
        for (item in remote.novels) remoteReadTime[item.book.url] = maxOf(remoteReadTime[item.book.url] ?: 0L, item.lastReadAt)
        for (rec in remote.readingRecords) remoteReadTime[rec.book.url] = maxOf(remoteReadTime[rec.book.url] ?: 0L, rec.lastReadAt)

        val mergedProgresses = LinkedHashMap<String, Store.BookProgress>()
        val allProgUrls = LinkedHashSet<String>()
        allProgUrls.addAll(local.progresses.keys)
        allProgUrls.addAll(remote.progresses.keys)
        for (url in allProgUrls) {
            val lp = local.progresses[url]
            val rp = remote.progresses[url]
            mergedProgresses[url] = when {
                lp == null -> rp!!
                rp == null -> lp
                else -> pickNewerProgress(lp, localReadTime[url] ?: 0L, rp, remoteReadTime[url] ?: 0L)
            }
        }

        // 6. 已读完记录合并
        val finishedMap = LinkedHashMap<String, FinishedBookRecord>()
        for (f in local.finishedBooks) finishedMap[f.key] = f
        for (f in remote.finishedBooks) {
            val cur = finishedMap[f.key]
            if (cur == null || f.finishedAtMs > cur.finishedAtMs) {
                finishedMap[f.key] = f
            }
        }
        val mergedFinished = finishedMap.values.sortedWith(
            compareByDescending<FinishedBookRecord> { it.finishedDate }.thenByDescending { it.finishedAtMs }
        )

        // 7. 结构化阅读笔记合并 + 墓碑过滤 + 长期离线预地平线防复活
        val remoteNoteIds = remote.notes.mapTo(HashSet()) { it.id }
        val staleDroppedQuotes = HashSet<Triple<String, Int, String>>()
        val effectiveLocalNotes = if (staleLocal) {
            local.notes.filter { n ->
                val drop = n.id !in remoteNoteIds && n.updatedAt <= remoteHorizon
                if (drop) staleDroppedQuotes.add(Triple(n.bookUrl.trim(), n.chapterIndex, n.quote.trim()))
                !drop
            }
        } else {
            local.notes
        }
        val mergedNotes = NoteQueryEngine.mergeNotes(effectiveLocalNotes, remote.notes, mergedTombstones)

        // 收集被墓碑淘汰或长期离线过滤掉的笔记原文，防止通过旧版 highlights 映射重新复活
        val deletedQuoteKeys = HashSet<Triple<String, Int, String>>(staleDroppedQuotes)
        if (noteTombstones.isNotEmpty()) {
            for (n in local.notes + remote.notes) {
                if (TombstoneLogic.isNoteDeleted(n, noteTombstones)) {
                    deletedQuoteKeys.add(Triple(n.bookUrl.trim(), n.chapterIndex, n.quote.trim()))
                }
            }
        }

        // 8. 旧版划线映射取并集并剔除已墓碑删除条目（超长期离线设备不再带回未在云端出现的旧版纯文本划线）
        val mergedHighlights = LinkedHashMap<String, Map<Int, List<String>>>()
        val projectedFromNotes = NoteQueryEngine.toLegacyHighlightsMap(mergedNotes)
        val localHlEffective = if (staleLocal) emptyMap() else local.highlights
        val allHlUrls = LinkedHashSet<String>().apply {
            addAll(localHlEffective.keys)
            addAll(remote.highlights.keys)
            addAll(projectedFromNotes.keys)
        }
        for (url in allHlUrls) {
            val lm = localHlEffective[url].orEmpty()
            val rm = remote.highlights[url].orEmpty()
            val pm = projectedFromNotes[url].orEmpty()
            val chMap = LinkedHashMap<Int, List<String>>()
            val chKeys = LinkedHashSet<Int>().apply { addAll(lm.keys); addAll(rm.keys); addAll(pm.keys) }
            for (chIdx in chKeys) {
                val combined = (pm[chIdx].orEmpty() + lm[chIdx].orEmpty() + rm[chIdx].orEmpty())
                    .map { it.trim() }
                    .filter { it.isNotBlank() && Triple(url.trim(), chIdx, it) !in deletedQuoteKeys }
                    .distinct()
                    .take(200)
                if (combined.isNotEmpty()) chMap[chIdx] = combined
            }
            if (chMap.isNotEmpty()) mergedHighlights[url] = chMap
        }

        return BackupData(
            exportedAt = nowMs,
            novels = mergedNovels,
            comics = mergedComics,
            progresses = mergedProgresses,
            comicRecords = mergedComicRecords,
            readingRecords = mergedRecords,
            finishedBooks = mergedFinished,
            highlights = mergedHighlights,
            notes = mergedNotes,
            tombstones = mergedTombstones,
            tombstoneHorizonMs = mergedHorizon,
            deviceWatermarks = mergedWatermarks,
        )
    }

    private fun mergeShelfItem(a: ShelfItem, b: ShelfItem): ShelfItem {
        val pickB = when {
            b.lastReadAt != a.lastReadAt -> b.lastReadAt > a.lastReadAt
            b.chapterIndex != a.chapterIndex -> b.chapterIndex > a.chapterIndex
            b.pageIndex != a.pageIndex -> b.pageIndex > a.pageIndex
            else -> b.progress > a.progress
        }
        val winner = if (pickB) b else a
        val other = if (pickB) a else b
        val mergedBook = winner.book.copy(
            cover = winner.book.cover.ifBlank { other.book.cover },
            intro = winner.book.intro.ifBlank { other.book.intro },
            latest = winner.book.latest.ifBlank { other.book.latest },
            author = winner.book.author.ifBlank { other.book.author },
        )
        val earliestAdded = when {
            a.addedAt > 0L && b.addedAt > 0L -> minOf(a.addedAt, b.addedAt)
            else -> maxOf(a.addedAt, b.addedAt)
        }
        return winner.copy(
            book = mergedBook,
            addedAt = earliestAdded,
            totalChapters = maxOf(a.totalChapters, b.totalChapters),
        )
    }

    private fun mergeComicMeta(a: Comic, b: Comic): Comic = a.copy(
        cover = a.cover.ifBlank { b.cover },
        author = a.author.ifBlank { b.author },
        intro = a.intro.ifBlank { b.intro },
        latest = b.latest.ifBlank { a.latest },
        status = a.status.ifBlank { b.status },
        detailed = a.detailed || b.detailed,
    )

    private fun mergeReadingRecord(a: ReadingRecord, b: ReadingRecord): ReadingRecord {
        val pickB = when {
            b.lastReadAt != a.lastReadAt -> b.lastReadAt > a.lastReadAt
            b.chapterIndex != a.chapterIndex -> b.chapterIndex > a.chapterIndex
            else -> b.pageIndex > a.pageIndex
        }
        val winner = if (pickB) b else a
        val other = if (pickB) a else b
        return winner.copy(
            book = winner.book.copy(cover = winner.book.cover.ifBlank { other.book.cover }),
            total = maxOf(a.total, b.total),
        )
    }

    private fun mergeComicRecord(a: ComicRecord, b: ComicRecord): ComicRecord {
        val pickB = when {
            b.lastReadAt != a.lastReadAt -> b.lastReadAt > a.lastReadAt
            b.chapterIndex != a.chapterIndex -> b.chapterIndex > a.chapterIndex
            else -> b.pageIndex > a.pageIndex
        }
        return if (pickB) b else a
    }

    private fun pickNewerProgress(
        lp: Store.BookProgress,
        lt: Long,
        rp: Store.BookProgress,
        rt: Long,
    ): Store.BookProgress {
        val lpEmpty = lp.chapterIndex == 0 && lp.page == 0 && lp.scrollY == 0
        val rpEmpty = rp.chapterIndex == 0 && rp.page == 0 && rp.scrollY == 0
        if (lpEmpty && !rpEmpty) return rp
        if (rpEmpty && !lpEmpty) return lp
        if (rt != lt) return if (rt > lt) rp else lp
        return when {
            rp.chapterIndex != lp.chapterIndex -> if (rp.chapterIndex > lp.chapterIndex) rp else lp
            rp.page != lp.page -> if (rp.page > lp.page) rp else lp
            else -> if (rp.scrollY > lp.scrollY) rp else lp
        }
    }

    fun encode(data: BackupData): ByteArray = encodeWithVersion(data, FORMAT_VERSION)

    internal fun encodeWithVersion(data: BackupData, version: Int): ByteArray {
        val rawPayload = buildBinaryPayload(data, version)
        val crc = CRC32().apply { update(rawPayload) }.value.toInt()

        val gzBos = ByteArrayOutputStream()
        GZIPOutputStream(gzBos).use { it.write(rawPayload) }
        val compressed = gzBos.toByteArray()
        val masked = applyKeyStreamMask(compressed, version, data.exportedAt)

        val out = ByteBuffer.allocate(HEADER_SIZE + masked.size)
        out.put(MAGIC)
        out.putShort(version.toShort())
        out.putShort(FLAG_GZIP_MASKED.toShort())
        out.putLong(data.exportedAt)
        out.putInt(crc)
        out.put(masked)
        return out.array()
    }

    fun parseFromBytes(bytes: ByteArray): BackupData {
        if (bytes.size < HEADER_SIZE) {
            throw IllegalArgumentException("无效的 .shijuan 文件：文件过短")
        }
        val buf = ByteBuffer.wrap(bytes)
        val magic = ByteArray(MAGIC.size)
        buf.get(magic)
        if (!magic.contentEquals(MAGIC)) {
            throw IllegalArgumentException("不是有效的 .shijuan 书架备份文件")
        }
        val version = buf.short.toInt() and 0xFFFF
        if (version !in FORMAT_VERSION_V1..FORMAT_VERSION) {
            throw IllegalArgumentException("不支持的备份格式版本：v$version")
        }
        val flags = buf.short.toInt() and 0xFFFF
        val exportedAt = buf.long
        val expectedCrc = buf.int

        val body = ByteArray(buf.remaining())
        buf.get(body)

        val rawPayload = if ((flags and FLAG_GZIP_MASKED) != 0) {
            val compressed = applyKeyStreamMask(body, version, exportedAt)
            GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        } else {
            body
        }

        val actualCrc = CRC32().apply { update(rawPayload) }.value.toInt()
        if (actualCrc != expectedCrc) {
            throw IllegalArgumentException("备份文件校验失败，文件可能已损坏")
        }

        return readBinaryPayload(exportedAt, version, rawPayload)
    }

    internal fun diffChangedNoteBooks(
        before: List<BookNoteEntry>,
        after: List<BookNoteEntry>,
    ): List<String> {
        val beforeByBook = before.groupBy { it.bookUrl }
        val afterByBook = after.groupBy { it.bookUrl }
        val allUrls = LinkedHashSet<String>().apply {
            addAll(beforeByBook.keys)
            addAll(afterByBook.keys)
        }
        return allUrls.filter { url ->
            url.isNotBlank() &&
                NoteQueryEngine.sortByRecent(beforeByBook[url].orEmpty()) !=
                NoteQueryEngine.sortByRecent(afterByBook[url].orEmpty())
        }
    }

    fun applyBackup(
        store: Store,
        data: BackupData,
        overwrite: Boolean,
        includeHighlights: Boolean = true,
    ): ImportResult {
        val effective = if (overwrite) {
            data
        } else {
            mergeBackupData(snapshotFromStore(store, includeHighlights = includeHighlights), data)
        }
        val oldNovelKeys = store.shelf().mapTo(HashSet()) { it.book.url to it.book.sourceId }
        val oldComicKeys = store.comicShelf().mapTo(HashSet()) { it.url to it.sourceId }

        val finalNovels = effective.novels
        val finalComics = effective.comics.filter { it.sourceId != "jm" }
        val addedNovels = if (overwrite) finalNovels.size else finalNovels.count { (it.book.url to it.book.sourceId) !in oldNovelKeys }
        val addedComics = if (overwrite) finalComics.size else finalComics.count { (it.url to it.sourceId) !in oldComicKeys }

        for ((bookUrl, progress) in effective.progresses) {
            store.saveBookProgress(bookUrl, progress)
        }
        if (overwrite || effective.readingRecords.isNotEmpty()) {
            store.saveRecords(effective.readingRecords)
        }
        if (overwrite || effective.comicRecords.isNotEmpty()) {
            store.saveComicRecords(effective.comicRecords)
        }
        if (overwrite || effective.finishedBooks.isNotEmpty()) {
            store.saveFinishedBooks(effective.finishedBooks)
        }
        store.tombstoneStore.replaceAll(
            newEntries = effective.tombstones,
            newHorizonMs = effective.tombstoneHorizonMs,
            newWatermarks = effective.deviceWatermarks,
        )

        val changedNoteBooks = if (includeHighlights) {
            val beforeNotes = store.notesStore.allNotes()
            if (overwrite) {
                store.clearLegacyHighlightKeys(keepUrls = effective.highlights.keys)
            }
            for ((bookUrl, chMap) in effective.highlights) {
                store.saveBookHighlightsMap(bookUrl, chMap)
            }
            if (overwrite || effective.notes.isNotEmpty() || effective.tombstones.any { it.entityType == DeletedEntry.TYPE_NOTE }) {
                store.notesStore.replaceAllNotes(effective.notes, notify = false)
            }
            val isLegacyOnlyBackup = effective.notes.isEmpty() &&
                effective.tombstones.none { it.entityType == DeletedEntry.TYPE_NOTE }
            if (isLegacyOnlyBackup && effective.highlights.isNotEmpty()) {
                val bookByUrl = (finalNovels.map { it.book } + effective.readingRecords.map { it.book }).associateBy { it.url }
                store.notesStore.importLegacyHighlights(
                    legacyByBook = effective.highlights,
                    bookLookup = { url -> bookByUrl[url] ?: store.findBookByUrl(url) },
                    chapterTitleLookup = { url, chIdx -> store.loadToc(url).getOrNull(chIdx)?.name.orEmpty() },
                )
            }
            if (overwrite) {
                store.markLegacyHighlightsMigrated()
            }
            diffChangedNoteBooks(beforeNotes, store.notesStore.allNotes())
        } else {
            emptyList()
        }

        store.saveShelf(finalNovels)
        store.saveComicShelf(finalComics)
        if (changedNoteBooks.isNotEmpty()) {
            store.notifyNotesChanged()
            for (bookUrl in changedNoteBooks) {
                runCatching { ObsidianVaultSync.scheduleAutoSync(store.context, store, bookUrl) }
            }
        }
        return ImportResult(
            addedNovels = addedNovels,
            addedComics = addedComics,
            totalNovels = finalNovels.size,
            totalComics = finalComics.size,
        )
    }

    private fun buildBinaryPayload(data: BackupData, version: Int): ByteArray {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { out ->
            out.writeInt(data.novels.size)
            for (item in data.novels) {
                writeBook(out, item.book)
                out.writeInt(item.chapterIndex)
                writeStr(out, item.chapterName)
                out.writeFloat(item.progress)
                out.writeInt(item.pageIndex)
                out.writeLong(item.addedAt)
                out.writeLong(item.lastReadAt)
                out.writeInt(item.totalChapters)
            }

            out.writeInt(data.comics.size)
            for (c in data.comics) {
                writeComic(out, c)
            }

            out.writeInt(data.progresses.size)
            for ((url, p) in data.progresses) {
                writeStr(out, url)
                out.writeInt(p.chapterIndex)
                out.writeInt(p.page)
                out.writeInt(p.scrollY)
            }

            if (version >= FORMAT_VERSION_V2) {
                out.writeInt(data.comicRecords.size)
                for (cr in data.comicRecords) {
                    writeComic(out, cr.comic)
                    out.writeInt(cr.chapterIndex)
                    writeStr(out, cr.chapterName)
                    out.writeInt(cr.pageIndex)
                    out.writeLong(cr.lastReadAt)
                }

                out.writeInt(data.readingRecords.size)
                for (rr in data.readingRecords) {
                    writeBook(out, rr.book)
                    out.writeInt(rr.chapterIndex)
                    writeStr(out, rr.chapterName)
                    out.writeFloat(rr.progress)
                    out.writeInt(rr.pageIndex)
                    out.writeInt(rr.total)
                    out.writeLong(rr.lastReadAt)
                }

                out.writeInt(data.finishedBooks.size)
                for (fb in data.finishedBooks) {
                    writeStr(out, fb.key)
                    out.writeBoolean(fb.isComic)
                    writeStr(out, fb.sourceId)
                    writeStr(out, fb.url)
                    writeStr(out, fb.name)
                    writeStr(out, fb.author)
                    writeStr(out, fb.cover)
                    writeStr(out, fb.finishedDate)
                    out.writeLong(fb.finishedAtMs)
                }

                out.writeInt(data.highlights.size)
                for ((url, chMap) in data.highlights) {
                    writeStr(out, url)
                    out.writeInt(chMap.size)
                    for ((chIdx, quotes) in chMap) {
                        out.writeInt(chIdx)
                        out.writeInt(quotes.size)
                        for (q in quotes) writeStr(out, q)
                    }
                }
            }

            if (version >= FORMAT_VERSION_V3) {
                out.writeInt(data.notes.size)
                for (n in data.notes) {
                    writeStr(out, n.id)
                    writeStr(out, n.bookUrl)
                    writeStr(out, n.bookTitle)
                    writeStr(out, n.bookAuthor)
                    writeStr(out, n.sourceId)
                    writeStr(out, n.bookCover)
                    out.writeInt(n.chapterIndex)
                    writeStr(out, n.chapterTitle)
                    writeStr(out, n.quote)
                    out.writeInt(n.paraOffset)
                    out.writeInt(n.charOffset)
                    writeStr(out, n.annotation)
                    writeStr(out, n.color.id)
                    out.writeInt(n.tags.size)
                    for (t in n.tags) writeStr(out, t)
                    out.writeLong(n.createdAt)
                    out.writeLong(n.updatedAt)
                }
            }

            if (version >= FORMAT_VERSION_V4) {
                out.writeInt(data.tombstones.size)
                for (t in data.tombstones) {
                    writeStr(out, t.entityId)
                    writeStr(out, t.entityType)
                    out.writeLong(t.deletedAt)
                    writeStr(out, t.deviceId)
                    out.writeLong(t.revision)
                }
            }

            if (version >= FORMAT_VERSION) {
                out.writeLong(data.tombstoneHorizonMs)
                out.writeInt(data.deviceWatermarks.size)
                for ((devId, ts) in data.deviceWatermarks) {
                    writeStr(out, devId)
                    out.writeLong(ts)
                }
                out.writeInt(data.tombstones.size)
                for (t in data.tombstones) {
                    out.writeLong(t.restoredAt)
                }
            }
        }
        return bos.toByteArray()
    }

    private fun readBinaryPayload(exportedAt: Long, version: Int, rawPayload: ByteArray): BackupData {
        DataInputStream(ByteArrayInputStream(rawPayload)).use { inp ->
            val novelCount = inp.readInt().coerceAtLeast(0)
            val novels = ArrayList<ShelfItem>(novelCount.coerceAtMost(10000))
            repeat(novelCount) {
                val book = readBook(inp)
                val chapterIndex = inp.readInt()
                val chapterName = readStr(inp)
                val progress = inp.readFloat()
                val pageIndex = inp.readInt()
                val addedAt = inp.readLong()
                val lastReadAt = inp.readLong()
                val totalChapters = inp.readInt()
                novels.add(
                    ShelfItem(
                        book = book,
                        chapterIndex = chapterIndex,
                        chapterName = chapterName,
                        progress = progress,
                        pageIndex = pageIndex,
                        addedAt = addedAt,
                        lastReadAt = lastReadAt,
                        totalChapters = totalChapters,
                    )
                )
            }

            val comicCount = inp.readInt().coerceAtLeast(0)
            val comics = ArrayList<Comic>(comicCount.coerceAtMost(10000))
            repeat(comicCount) {
                comics.add(readComic(inp))
            }

            val progressCount = inp.readInt().coerceAtLeast(0)
            val progresses = LinkedHashMap<String, Store.BookProgress>(progressCount.coerceAtMost(10000))
            repeat(progressCount) {
                val url = readStr(inp)
                val chapterIndex = inp.readInt()
                val page = inp.readInt()
                val scrollY = inp.readInt()
                if (url.isNotBlank()) {
                    progresses[url] = Store.BookProgress(chapterIndex, page, scrollY)
                }
            }

            if (version < FORMAT_VERSION_V2) {
                return BackupData(
                    exportedAt = exportedAt,
                    novels = novels,
                    comics = comics,
                    progresses = progresses,
                )
            }

            val comicRecCount = inp.readInt().coerceAtLeast(0)
            val comicRecords = ArrayList<ComicRecord>(comicRecCount.coerceAtMost(10000))
            repeat(comicRecCount) {
                comicRecords.add(
                    ComicRecord(
                        comic = readComic(inp),
                        chapterIndex = inp.readInt(),
                        chapterName = readStr(inp),
                        pageIndex = inp.readInt(),
                        lastReadAt = inp.readLong(),
                    )
                )
            }

            val readingRecCount = inp.readInt().coerceAtLeast(0)
            val readingRecords = ArrayList<ReadingRecord>(readingRecCount.coerceAtMost(10000))
            repeat(readingRecCount) {
                readingRecords.add(
                    ReadingRecord(
                        book = readBook(inp),
                        chapterIndex = inp.readInt(),
                        chapterName = readStr(inp),
                        progress = inp.readFloat(),
                        pageIndex = inp.readInt(),
                        total = inp.readInt(),
                        lastReadAt = inp.readLong(),
                    )
                )
            }

            val finishedCount = inp.readInt().coerceAtLeast(0)
            val finishedBooks = ArrayList<FinishedBookRecord>(finishedCount.coerceAtMost(10000))
            repeat(finishedCount) {
                finishedBooks.add(
                    FinishedBookRecord(
                        key = readStr(inp),
                        isComic = inp.readBoolean(),
                        sourceId = readStr(inp),
                        url = readStr(inp),
                        name = readStr(inp),
                        author = readStr(inp),
                        cover = readStr(inp),
                        finishedDate = readStr(inp),
                        finishedAtMs = inp.readLong(),
                    )
                )
            }

            val hlBookCount = inp.readInt().coerceAtLeast(0)
            val highlights = LinkedHashMap<String, Map<Int, List<String>>>(hlBookCount.coerceAtMost(5000))
            repeat(hlBookCount) {
                val url = readStr(inp)
                val chCount = inp.readInt().coerceAtLeast(0)
                val chMap = LinkedHashMap<Int, List<String>>(chCount.coerceAtMost(5000))
                repeat(chCount) {
                    val chIdx = inp.readInt()
                    val qCount = inp.readInt().coerceAtLeast(0)
                    val quotes = ArrayList<String>(qCount.coerceAtMost(500))
                    repeat(qCount) {
                        val q = readStr(inp)
                        if (q.isNotBlank()) quotes.add(q)
                    }
                    if (quotes.isNotEmpty()) chMap[chIdx] = quotes
                }
                if (url.isNotBlank() && chMap.isNotEmpty()) highlights[url] = chMap
            }

            val notes = if (version >= FORMAT_VERSION_V3) {
                val noteCount = inp.readInt().coerceAtLeast(0)
                val list = ArrayList<BookNoteEntry>(noteCount.coerceAtMost(50000))
                repeat(noteCount) {
                    val id = readStr(inp)
                    val bookUrl = readStr(inp)
                    val bookTitle = readStr(inp)
                    val bookAuthor = readStr(inp)
                    val sourceId = readStr(inp)
                    val bookCover = readStr(inp)
                    val chapterIndex = inp.readInt().coerceAtLeast(0)
                    val chapterTitle = readStr(inp)
                    val quote = readStr(inp)
                    val paraOffset = inp.readInt()
                    val charOffset = inp.readInt()
                    val annotation = readStr(inp)
                    val color = NoteHighlightColor.fromId(readStr(inp))
                    val tagCount = inp.readInt().coerceAtLeast(0)
                    val tags = ArrayList<String>(tagCount.coerceAtMost(100))
                    repeat(tagCount) {
                        val t = readStr(inp)
                        if (t.isNotBlank()) tags.add(t)
                    }
                    val createdAt = inp.readLong()
                    val updatedAt = inp.readLong()
                    if (bookUrl.isNotBlank() && quote.isNotBlank()) {
                        list.add(
                            BookNoteEntry(
                                id = id.ifBlank { BookNoteEntry.newId() },
                                bookUrl = bookUrl,
                                bookTitle = bookTitle,
                                bookAuthor = bookAuthor,
                                sourceId = sourceId,
                                bookCover = bookCover,
                                chapterIndex = chapterIndex,
                                chapterTitle = chapterTitle,
                                quote = quote,
                                paraOffset = paraOffset,
                                charOffset = charOffset,
                                annotation = annotation,
                                color = color,
                                tags = NoteTags.normalizeList(tags),
                                createdAt = createdAt,
                                updatedAt = updatedAt,
                            )
                        )
                    }
                }
                list
            } else {
                emptyList()
            }

            val rawTombstones = if (version >= FORMAT_VERSION_V4) {
                val tombCount = inp.readInt().coerceAtLeast(0)
                val list = ArrayList<DeletedEntry>(tombCount.coerceAtMost(10000))
                repeat(tombCount) {
                    val entityId = readStr(inp)
                    val entityType = readStr(inp)
                    val deletedAt = inp.readLong()
                    val deviceId = readStr(inp)
                    val revision = inp.readLong().coerceAtLeast(1L)
                    list.add(
                        DeletedEntry(
                            entityId = entityId,
                            entityType = entityType,
                            deletedAt = deletedAt,
                            deviceId = deviceId,
                            revision = revision,
                        )
                    )
                }
                list
            } else {
                emptyList()
            }

            var tombstoneHorizonMs = 0L
            val deviceWatermarks = LinkedHashMap<String, Long>()
            val tombstones = if (version >= FORMAT_VERSION) {
                tombstoneHorizonMs = inp.readLong().coerceAtLeast(0L)
                val wmCount = inp.readInt().coerceAtLeast(0)
                repeat(wmCount) {
                    val devId = readStr(inp)
                    val ts = inp.readLong()
                    if (devId.isNotBlank() && ts > 0L) {
                        deviceWatermarks[devId] = ts
                    }
                }
                val restoredCount = inp.readInt().coerceAtLeast(0)
                val restoredList = LongArray(restoredCount.coerceAtMost(10000)) { 0L }
                repeat(restoredCount) { idx ->
                    val r = inp.readLong().coerceAtLeast(0L)
                    if (idx < restoredList.size) restoredList[idx] = r
                }
                rawTombstones.mapIndexedNotNull { idx, entry ->
                    if (entry.entityId.isBlank() || entry.entityType.isBlank() || entry.deletedAt <= 0L) {
                        null
                    } else {
                        val r = if (idx < restoredList.size) restoredList[idx] else 0L
                        if (r > 0L) entry.copy(restoredAt = r) else entry
                    }
                }
            } else {
                rawTombstones.filter { it.entityId.isNotBlank() && it.entityType.isNotBlank() && it.deletedAt > 0L }
            }

            return BackupData(
                exportedAt = exportedAt,
                novels = novels,
                comics = comics,
                progresses = progresses,
                comicRecords = comicRecords,
                readingRecords = readingRecords,
                finishedBooks = finishedBooks,
                highlights = highlights,
                notes = notes,
                tombstones = tombstones,
                tombstoneHorizonMs = tombstoneHorizonMs,
                deviceWatermarks = deviceWatermarks,
            )
        }
    }

    private fun writeBook(out: DataOutputStream, b: Book) {
        writeStr(out, b.name)
        writeStr(out, b.author)
        writeStr(out, b.cover)
        writeStr(out, b.intro)
        writeStr(out, b.latest)
        writeStr(out, b.url)
        writeStr(out, b.sourceId)
        writeStr(out, b.sourceName)
        writeStr(out, b.kind)
        writeStr(out, b.wordCount)
        out.writeBoolean(b.external)
        writeStr(out, b.downloadUrl)
        writeStr(out, b.year)
        writeStr(out, b.language)
        out.writeBoolean(b.isImported)
    }

    private fun readBook(inp: DataInputStream): Book = Book(
        name = readStr(inp),
        author = readStr(inp),
        cover = readStr(inp),
        intro = readStr(inp),
        latest = readStr(inp),
        url = readStr(inp),
        sourceId = readStr(inp),
        sourceName = readStr(inp),
        kind = readStr(inp),
        wordCount = readStr(inp),
        external = inp.readBoolean(),
        downloadUrl = readStr(inp),
        year = readStr(inp),
        language = readStr(inp),
        isImported = inp.readBoolean(),
    )

    private fun writeComic(out: DataOutputStream, c: Comic) {
        writeStr(out, c.name)
        writeStr(out, c.cover)
        writeStr(out, c.author)
        writeStr(out, c.intro)
        writeStr(out, c.latest)
        writeStr(out, c.url)
        writeStr(out, c.sourceId)
        writeStr(out, c.sourceName)
        writeStr(out, c.status)
        writeStr(out, c.pathWord)
        out.writeBoolean(c.detailed)
    }

    private fun readComic(inp: DataInputStream): Comic = Comic(
        name = readStr(inp),
        cover = readStr(inp),
        author = readStr(inp),
        intro = readStr(inp),
        latest = readStr(inp),
        url = readStr(inp),
        sourceId = readStr(inp),
        sourceName = readStr(inp),
        status = readStr(inp),
        pathWord = readStr(inp),
        detailed = inp.readBoolean(),
    )

    private fun writeStr(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        if (bytes.isNotEmpty()) out.write(bytes)
    }

    private fun readStr(inp: DataInputStream): String {
        val len = inp.readInt()
        if (len < 0 || len > MAX_STR_BYTES) {
            throw IllegalArgumentException("备份文件数据异常")
        }
        if (len == 0) return ""
        val bytes = ByteArray(len)
        inp.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun applyKeyStreamMask(input: ByteArray, version: Int, exportedAt: Long): ByteArray {
        val out = ByteArray(input.size)
        val md = MessageDigest.getInstance("SHA-256")
        val seedBuf = ByteBuffer.allocate(32)
        seedBuf.put("SHIJUAN-BIN".toByteArray(Charsets.US_ASCII))
        seedBuf.putInt(version)
        seedBuf.putLong(exportedAt)
        var block = md.digest(seedBuf.array())
        var offset = 0
        while (offset < input.size) {
            val chunk = minOf(block.size, input.size - offset)
            for (i in 0 until chunk) {
                out[offset + i] = (input[offset + i].toInt() xor block[i].toInt()).toByte()
            }
            offset += chunk
            if (offset < input.size) {
                block = md.digest(block)
            }
        }
        return out
    }
}
