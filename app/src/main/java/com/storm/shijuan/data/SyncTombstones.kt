package com.storm.shijuan.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 双向云同步删除墓碑（Tombstone）：
 * - 防止离线设备重新联网后把其他设备已删除的笔记、小说书架或漫画书架重新合并复活
 * - 按 (entityType, entityId) 唯一标识，结合 LWW 时间戳仲裁与 90 天 / 2000 条自动 GC
 */
data class DeletedEntry(
    val entityId: String,
    val entityType: String,
    val deletedAt: Long,
    val deviceId: String = "",
    val revision: Long = 1L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("entityId", entityId)
        put("entityType", entityType)
        put("deletedAt", deletedAt)
        put("deviceId", deviceId)
        put("revision", revision)
    }

    companion object {
        const val TYPE_NOTE = "note"
        const val TYPE_NOVEL = "novel"
        const val TYPE_COMIC = "comic"

        const val RETENTION_MS: Long = 90L * 24L * 3600L * 1000L
        const val MAX_TOMBSTONES: Int = 2000

        fun novelEntityId(sourceId: String, url: String): String =
            "${sourceId.trim()}|${url.trim()}"

        fun comicEntityId(sourceId: String, url: String): String =
            "${sourceId.trim()}|${url.trim()}"

        fun fromJson(o: JSONObject): DeletedEntry? {
            val id = o.optString("entityId").trim()
            val type = o.optString("entityType").trim()
            val deletedAt = o.optLong("deletedAt", 0L)
            if (id.isBlank() || type.isBlank() || deletedAt <= 0L) return null
            return DeletedEntry(
                entityId = id,
                entityType = type,
                deletedAt = deletedAt,
                deviceId = o.optString("deviceId").trim(),
                revision = o.optLong("revision", 1L).coerceAtLeast(1L),
            )
        }
    }
}

/** 墓碑合并、GC 淘汰与 LWW 删除仲裁纯逻辑（纯 JVM 可测） */
object TombstoneLogic {

    /**
     * 合并并清理过期/超量墓碑：
     * - 同一 (entityType, entityId) 保留 deletedAt 更大的一方（平局保留 revision 更大）
     * - 淘汰超过 90 天（retentionMs）的过期墓碑
     * - 超过 2000 条上限时按最旧 deletedAt 淘汰
     */
    fun mergeAndPrune(
        local: List<DeletedEntry>,
        remote: List<DeletedEntry>,
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DeletedEntry.RETENTION_MS,
        maxCount: Int = DeletedEntry.MAX_TOMBSTONES,
    ): List<DeletedEntry> {
        val cutoff = (nowMs - retentionMs).coerceAtLeast(0L)
        val map = LinkedHashMap<Pair<String, String>, DeletedEntry>()

        fun accept(e: DeletedEntry) {
            if (e.entityId.isBlank() || e.entityType.isBlank() || e.deletedAt <= 0L) return
            if (e.deletedAt < cutoff) return
            val key = e.entityType to e.entityId
            val cur = map[key]
            val pickNew = when {
                cur == null -> true
                e.deletedAt != cur.deletedAt -> e.deletedAt > cur.deletedAt
                else -> e.revision > cur.revision
            }
            if (pickNew) map[key] = e
        }

        for (e in local) accept(e)
        for (e in remote) accept(e)

        return map.values
            .sortedWith(compareByDescending<DeletedEntry> { it.deletedAt }.thenByDescending { it.revision }.thenBy { it.entityId })
            .take(maxCount.coerceAtLeast(1))
    }

    fun prune(
        entries: List<DeletedEntry>,
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DeletedEntry.RETENTION_MS,
        maxCount: Int = DeletedEntry.MAX_TOMBSTONES,
    ): List<DeletedEntry> = mergeAndPrune(entries, emptyList(), nowMs, retentionMs, maxCount)

    fun indexByType(entries: List<DeletedEntry>, entityType: String): Map<String, DeletedEntry> {
        val out = HashMap<String, DeletedEntry>()
        for (e in entries) {
            if (e.entityType == entityType) {
                val cur = out[e.entityId]
                if (cur == null || e.deletedAt > cur.deletedAt || (e.deletedAt == cur.deletedAt && e.revision > cur.revision)) {
                    out[e.entityId] = e
                }
            }
        }
        return out
    }

    /** LWW 仲裁：若笔记存在墓碑且 deletedAt >= updatedAt，则判定为已删除 */
    fun isNoteDeleted(note: BookNoteEntry, noteTombstones: Map<String, DeletedEntry>): Boolean {
        val t = noteTombstones[note.id] ?: return false
        return t.deletedAt >= note.updatedAt
    }

    /** LWW 仲裁：若小说存在墓碑且 deletedAt >= max(lastReadAt, addedAt)，则判定为已删除 */
    fun isNovelDeleted(item: ShelfItem, novelTombstones: Map<String, DeletedEntry>): Boolean {
        val key = DeletedEntry.novelEntityId(item.book.sourceId, item.book.url)
        val t = novelTombstones[key] ?: return false
        val itemTs = maxOf(item.lastReadAt, item.addedAt)
        return t.deletedAt >= itemTs
    }

    /** LWW 仲裁：若漫画存在墓碑且 deletedAt >= 最近阅读时间戳（无记录则为 0），则判定为已删除 */
    fun isComicDeleted(
        comic: Comic,
        comicReadTimeByUrl: Map<String, Long>,
        comicTombstones: Map<String, DeletedEntry>,
    ): Boolean {
        val key = DeletedEntry.comicEntityId(comic.sourceId, comic.url)
        val t = comicTombstones[key] ?: return false
        val comicTs = comicReadTimeByUrl[comic.url] ?: 0L
        return t.deletedAt >= comicTs
    }
}

/** 独立原子文件落盘的本地墓碑存储 */
class TombstoneStore(
    private val file: File,
    private val deviceIdProvider: () -> String,
) {
    private var loaded = false
    private val entries = ArrayList<DeletedEntry>()
    private var lastRevision = 0L

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        entries.clear()
        if (file.exists()) {
            runCatching {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { DeletedEntry.fromJson(it) }?.let { e ->
                        entries.add(e)
                        if (e.revision > lastRevision) lastRevision = e.revision
                    }
                }
            }
        }
    }

    @Synchronized
    private fun persist() {
        val arr = JSONArray()
        for (e in entries) arr.put(e.toJson())
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun recordDeletion(
        entityType: String,
        entityId: String,
        deletedAt: Long = System.currentTimeMillis(),
    ): DeletedEntry? {
        val cleanId = entityId.trim()
        val cleanType = entityType.trim()
        if (cleanId.isBlank() || cleanType.isBlank()) return null
        ensureLoaded()
        lastRevision++
        val entry = DeletedEntry(
            entityId = cleanId,
            entityType = cleanType,
            deletedAt = deletedAt,
            deviceId = deviceIdProvider(),
            revision = lastRevision,
        )
        entries.removeAll { it.entityType == cleanType && it.entityId == cleanId }
        entries.add(entry)
        val pruned = TombstoneLogic.prune(entries, nowMs = deletedAt)
        entries.clear()
        entries.addAll(pruned)
        persist()
        return entry
    }

    @Synchronized
    fun clearDeletion(entityType: String, entityId: String) {
        val cleanId = entityId.trim()
        val cleanType = entityType.trim()
        if (cleanId.isBlank() || cleanType.isBlank()) return
        ensureLoaded()
        if (entries.removeAll { it.entityType == cleanType && it.entityId == cleanId }) {
            persist()
        }
    }

    @Synchronized
    fun all(nowMs: Long = System.currentTimeMillis()): List<DeletedEntry> {
        ensureLoaded()
        val pruned = TombstoneLogic.prune(entries, nowMs = nowMs)
        if (pruned.size != entries.size) {
            entries.clear()
            entries.addAll(pruned)
            persist()
        }
        return pruned
    }

    @Synchronized
    fun replaceAll(newEntries: List<DeletedEntry>, nowMs: Long = System.currentTimeMillis()) {
        ensureLoaded()
        val pruned = TombstoneLogic.prune(newEntries, nowMs = nowMs)
        entries.clear()
        entries.addAll(pruned)
        val maxRev = pruned.maxOfOrNull { it.revision } ?: 0L
        if (maxRev > lastRevision) lastRevision = maxRev
        persist()
    }
}
