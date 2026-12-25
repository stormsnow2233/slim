package com.storm.shijuan.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 双向云同步删除墓碑（LWW-Element-Set CRDT 语义）：
 * - 防止离线设备重新联网后把其他设备已删除的笔记、小说书架或漫画书架重新合并复活
 * - 重新添加/恢复条目时不直接抹除墓碑，而是记录 restoredAt > deletedAt，确保所有同步设备都能一致收敛
 * - 配合设备确认水位（deviceWatermarks）与墓碑地平线（tombstoneHorizonMs）处理超长期离线设备
 */
data class DeletedEntry(
    val entityId: String,
    val entityType: String,
    val deletedAt: Long,
    val deviceId: String = "",
    val revision: Long = 1L,
    /** 若删除后又被显式重新添加/恢复，记录恢复时间戳；restoredAt > deletedAt 表示当前有效 */
    val restoredAt: Long = 0L,
) {
    /** 当前墓碑是否处于生效删除态（未被更新的恢复操作覆盖） */
    val isCurrentlyDeleted: Boolean
        get() = deletedAt > restoredAt

    fun toJson(): JSONObject = JSONObject().apply {
        put("entityId", entityId)
        put("entityType", entityType)
        put("deletedAt", deletedAt)
        put("deviceId", deviceId)
        put("revision", revision)
        if (restoredAt > 0L) put("restoredAt", restoredAt)
    }

    companion object {
        const val TYPE_NOTE = "note"
        const val TYPE_NOVEL = "novel"
        const val TYPE_COMIC = "comic"

        /** 默认保留 180 天删除记录，兼顾长离线设备与体积控制 */
        const val RETENTION_MS: Long = 180L * 24L * 3600L * 1000L
        /** 当所有活跃设备均已确认超过该删除时间，额外保留 30 天安全缓冲后即可安全 GC */
        const val ACK_SAFETY_BUFFER_MS: Long = 30L * 24L * 3600L * 1000L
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
                restoredAt = o.optLong("restoredAt", 0L).coerceAtLeast(0L),
            )
        }
    }
}

/** 墓碑合并与 GC 裁剪结果（包含推进后的墓碑地平线水位） */
data class TombstonePruneResult(
    val tombstones: List<DeletedEntry>,
    val tombstoneHorizonMs: Long,
    val prunedCount: Int,
)

/** 墓碑合并、水位感知 GC 与超长期离线恢复仲裁纯逻辑（纯 JVM 可测） */
object TombstoneLogic {

    /**
     * 合并两端设备确认水位（取每台设备最新同步时间戳），自动清理超过 180 天未活跃的僵尸设备。
     */
    fun mergeDeviceWatermarks(
        local: Map<String, Long>,
        remote: Map<String, Long>,
        currentDeviceId: String = "",
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DeletedEntry.RETENTION_MS,
    ): Map<String, Long> {
        val cutoff = (nowMs - retentionMs).coerceAtLeast(0L)
        val out = LinkedHashMap<String, Long>()
        fun accept(devId: String, ts: Long) {
            val clean = devId.trim()
            if (clean.isBlank() || ts <= 0L || ts < cutoff) return
            val prev = out[clean] ?: 0L
            if (ts > prev) out[clean] = ts
        }
        for ((k, v) in local) accept(k, v)
        for ((k, v) in remote) accept(k, v)
        if (currentDeviceId.isNotBlank() && nowMs > 0L) {
            accept(currentDeviceId, nowMs)
        }
        return out
    }

    /**
     * 合并并裁剪墓碑，同时维护 tombstoneHorizonMs（已被 GC 淘汰的最新 deletedAt）：
     * - 同一 (entityType, entityId) 分别保留最大 deletedAt 与最大 restoredAt（LWW-Element-Set）
     * - 满足以下任一条件可安全 GC：
     *   1) 超过 180 天保留期（deletedAt < nowMs - retentionMs）
     *   2) 所有已知活跃设备的确认水位均已越过 deletedAt + 30 天安全缓冲
     *   3) 总数超过 2000 条上限时按最旧 deletedAt 淘汰
     * - 任何墓碑被淘汰时，tombstoneHorizonMs 自动推进至 max(horizon, deletedAt)，供长期离线设备识别
     */
    fun mergeAndPruneWithHorizon(
        local: List<DeletedEntry>,
        remote: List<DeletedEntry>,
        existingHorizonMs: Long = 0L,
        deviceWatermarks: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DeletedEntry.RETENTION_MS,
        maxCount: Int = DeletedEntry.MAX_TOMBSTONES,
    ): TombstonePruneResult {
        val ttlCutoff = (nowMs - retentionMs).coerceAtLeast(0L)
        val minActiveAck = deviceWatermarks.values
            .filter { it >= ttlCutoff && it > 0L }
            .minOrNull()
        val ackSafeCutoff = if (minActiveAck != null && deviceWatermarks.size >= 2) {
            (minActiveAck - DeletedEntry.ACK_SAFETY_BUFFER_MS).coerceAtLeast(0L)
        } else {
            0L
        }

        val map = LinkedHashMap<Pair<String, String>, DeletedEntry>()
        for (e in local + remote) {
            if (e.entityId.isBlank() || e.entityType.isBlank() || e.deletedAt <= 0L) continue
            val key = e.entityType to e.entityId
            val cur = map[key]
            if (cur == null) {
                map[key] = e
            } else {
                val maxDeleted = maxOf(cur.deletedAt, e.deletedAt)
                val maxRestored = maxOf(cur.restoredAt, e.restoredAt)
                val pickNewMeta = when {
                    e.deletedAt != cur.deletedAt -> e.deletedAt > cur.deletedAt
                    else -> e.revision >= cur.revision
                }
                val base = if (pickNewMeta) e else cur
                map[key] = base.copy(
                    deletedAt = maxDeleted,
                    restoredAt = maxRestored,
                    revision = maxOf(cur.revision, e.revision),
                )
            }
        }

        var horizon = existingHorizonMs.coerceAtLeast(0L)
        var prunedCount = 0
        val survivors = ArrayList<DeletedEntry>(map.size)

        for (e in map.values) {
            val effectiveTs = maxOf(e.deletedAt, e.restoredAt)
            val expiredByTtl = effectiveTs < ttlCutoff
            val ackedByAll = ackSafeCutoff > 0L && effectiveTs < ackSafeCutoff
            if (expiredByTtl || ackedByAll) {
                if (e.isCurrentlyDeleted && e.deletedAt > horizon) {
                    horizon = e.deletedAt
                }
                prunedCount++
            } else {
                survivors.add(e)
            }
        }

        val sorted = survivors.sortedWith(
            compareByDescending<DeletedEntry> { maxOf(it.deletedAt, it.restoredAt) }
                .thenByDescending { it.revision }
                .thenBy { it.entityId }
        )

        val limit = maxCount.coerceAtLeast(1)
        val kept = if (sorted.size > limit) {
            val evicted = sorted.subList(limit, sorted.size)
            for (ev in evicted) {
                if (ev.isCurrentlyDeleted && ev.deletedAt > horizon) {
                    horizon = ev.deletedAt
                }
                prunedCount++
            }
            sorted.subList(0, limit).toList()
        } else {
            sorted
        }

        return TombstonePruneResult(
            tombstones = kept,
            tombstoneHorizonMs = horizon,
            prunedCount = prunedCount,
        )
    }

    fun mergeAndPrune(
        local: List<DeletedEntry>,
        remote: List<DeletedEntry>,
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DeletedEntry.RETENTION_MS,
        maxCount: Int = DeletedEntry.MAX_TOMBSTONES,
    ): List<DeletedEntry> = mergeAndPruneWithHorizon(
        local = local,
        remote = remote,
        nowMs = nowMs,
        retentionMs = retentionMs,
        maxCount = maxCount,
    ).tombstones

    fun prune(
        entries: List<DeletedEntry>,
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DeletedEntry.RETENTION_MS,
        maxCount: Int = DeletedEntry.MAX_TOMBSTONES,
    ): List<DeletedEntry> = mergeAndPrune(entries, emptyList(), nowMs, retentionMs, maxCount)

    /** 判断本机是否为「已越过云端墓碑地平线」的超长期离线设备 */
    fun isStaleDevice(localLastSyncAt: Long, remoteHorizonMs: Long): Boolean =
        localLastSyncAt > 0L && remoteHorizonMs > 0L && localLastSyncAt < remoteHorizonMs

    fun indexByType(entries: List<DeletedEntry>, entityType: String): Map<String, DeletedEntry> {
        val out = HashMap<String, DeletedEntry>()
        for (e in entries) {
            if (e.entityType == entityType) {
                val cur = out[e.entityId]
                if (cur == null) {
                    out[e.entityId] = e
                } else {
                    val maxDel = maxOf(cur.deletedAt, e.deletedAt)
                    val maxRes = maxOf(cur.restoredAt, e.restoredAt)
                    out[e.entityId] = (if (e.deletedAt >= cur.deletedAt) e else cur).copy(
                        deletedAt = maxDel,
                        restoredAt = maxRes,
                        revision = maxOf(cur.revision, e.revision),
                    )
                }
            }
        }
        return out
    }

    /** LWW-Element-Set 仲裁：若笔记存在生效墓碑且 deletedAt >= updatedAt，则判定为已删除 */
    fun isNoteDeleted(note: BookNoteEntry, noteTombstones: Map<String, DeletedEntry>): Boolean {
        val t = noteTombstones[note.id] ?: return false
        if (!t.isCurrentlyDeleted) return false
        return t.deletedAt >= note.updatedAt
    }

    /** LWW-Element-Set 仲裁：若小说存在生效墓碑且 deletedAt >= max(lastReadAt, addedAt)，则判定为已删除 */
    fun isNovelDeleted(item: ShelfItem, novelTombstones: Map<String, DeletedEntry>): Boolean {
        val key = DeletedEntry.novelEntityId(item.book.sourceId, item.book.url)
        val t = novelTombstones[key] ?: return false
        if (!t.isCurrentlyDeleted) return false
        val itemTs = maxOf(item.lastReadAt, item.addedAt)
        return t.deletedAt >= itemTs
    }

    /** LWW-Element-Set 仲裁：若漫画存在生效墓碑（未被 restoredAt 覆盖）且 deletedAt >= 最近阅读时间戳，则判定为已删除 */
    fun isComicDeleted(
        comic: Comic,
        comicReadTimeByUrl: Map<String, Long>,
        comicTombstones: Map<String, DeletedEntry>,
    ): Boolean {
        val key = DeletedEntry.comicEntityId(comic.sourceId, comic.url)
        val t = comicTombstones[key] ?: return false
        if (!t.isCurrentlyDeleted) return false
        val comicTs = comicReadTimeByUrl[comic.url] ?: 0L
        return t.deletedAt >= comicTs
    }
}

/** 独立原子文件落盘的本地墓碑与同步水位存储 */
class TombstoneStore(
    private val file: File,
    private val deviceIdProvider: () -> String,
) {
    private var loaded = false
    private val entries = ArrayList<DeletedEntry>()
    private val deviceWatermarks = LinkedHashMap<String, Long>()
    private var tombstoneHorizonMs = 0L
    private var lastRevision = 0L

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        entries.clear()
        deviceWatermarks.clear()
        tombstoneHorizonMs = 0L
        if (file.exists()) {
            runCatching {
                val raw = file.readText(Charsets.UTF_8).trim()
                if (raw.startsWith("[")) {
                    // 兼容旧版纯数组 JSON 格式
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { DeletedEntry.fromJson(it) }?.let { e ->
                            entries.add(e)
                            if (e.revision > lastRevision) lastRevision = e.revision
                        }
                    }
                } else if (raw.startsWith("{")) {
                    val root = JSONObject(raw)
                    tombstoneHorizonMs = root.optLong("horizonMs", 0L).coerceAtLeast(0L)
                    val arr = root.optJSONArray("entries")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { DeletedEntry.fromJson(it) }?.let { e ->
                                entries.add(e)
                                if (e.revision > lastRevision) lastRevision = e.revision
                            }
                        }
                    }
                    val wm = root.optJSONObject("watermarks")
                    if (wm != null) {
                        val keys = wm.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = wm.optLong(k, 0L)
                            if (k.isNotBlank() && v > 0L) deviceWatermarks[k] = v
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    private fun persist() {
        val root = JSONObject().apply {
            put("horizonMs", tombstoneHorizonMs)
            put("entries", JSONArray().apply { entries.forEach { put(it.toJson()) } })
            put("watermarks", JSONObject().apply {
                for ((k, v) in deviceWatermarks) put(k, v)
            })
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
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
        val existing = entries.firstOrNull { it.entityType == cleanType && it.entityId == cleanId }
        val effectiveDeletedAt = maxOf(deletedAt, (existing?.restoredAt ?: 0L) + 1L)
        val entry = DeletedEntry(
            entityId = cleanId,
            entityType = cleanType,
            deletedAt = effectiveDeletedAt,
            deviceId = deviceIdProvider(),
            revision = lastRevision,
            restoredAt = existing?.restoredAt ?: 0L,
        )
        entries.removeAll { it.entityType == cleanType && it.entityId == cleanId }
        entries.add(entry)
        val res = TombstoneLogic.mergeAndPruneWithHorizon(
            local = entries,
            remote = emptyList(),
            existingHorizonMs = tombstoneHorizonMs,
            deviceWatermarks = deviceWatermarks,
            nowMs = effectiveDeletedAt,
        )
        entries.clear()
        entries.addAll(res.tombstones)
        tombstoneHorizonMs = res.tombstoneHorizonMs
        persist()
        return entry
    }

    /**
     * 重新添加书籍或恢复笔记时调用：不直接删除墓碑，而是将 restoredAt 推进到 deletedAt 之后，
     * 保证多设备同步时都能收到这次重新添加事件，且删除前的旧数据仍会被 deletedAt 拦截。
     */
    @Synchronized
    fun markRestored(
        entityType: String,
        entityId: String,
        restoredAt: Long = System.currentTimeMillis(),
    ) {
        val cleanId = entityId.trim()
        val cleanType = entityType.trim()
        if (cleanId.isBlank() || cleanType.isBlank()) return
        ensureLoaded()
        val idx = entries.indexOfFirst { it.entityType == cleanType && it.entityId == cleanId }
        if (idx < 0) return
        val cur = entries[idx]
        lastRevision++
        val effectiveRestoredAt = maxOf(restoredAt, cur.deletedAt + 1L)
        entries[idx] = cur.copy(
            restoredAt = effectiveRestoredAt,
            deviceId = deviceIdProvider(),
            revision = lastRevision,
        )
        persist()
    }

    @Synchronized
    fun horizonMs(): Long {
        ensureLoaded()
        return tombstoneHorizonMs
    }

    @Synchronized
    fun watermarks(): Map<String, Long> {
        ensureLoaded()
        return LinkedHashMap(deviceWatermarks)
    }

    @Synchronized
    fun all(nowMs: Long = System.currentTimeMillis()): List<DeletedEntry> {
        ensureLoaded()
        val res = TombstoneLogic.mergeAndPruneWithHorizon(
            local = entries,
            remote = emptyList(),
            existingHorizonMs = tombstoneHorizonMs,
            deviceWatermarks = deviceWatermarks,
            nowMs = nowMs,
        )
        if (res.prunedCount > 0 || res.tombstoneHorizonMs != tombstoneHorizonMs) {
            entries.clear()
            entries.addAll(res.tombstones)
            tombstoneHorizonMs = res.tombstoneHorizonMs
            persist()
        }
        return res.tombstones
    }

    @Synchronized
    fun replaceAll(
        newEntries: List<DeletedEntry>,
        newHorizonMs: Long = tombstoneHorizonMs,
        newWatermarks: Map<String, Long> = deviceWatermarks,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        ensureLoaded()
        val mergedWm = TombstoneLogic.mergeDeviceWatermarks(
            local = deviceWatermarks,
            remote = newWatermarks,
            currentDeviceId = deviceIdProvider(),
            nowMs = nowMs,
        )
        val res = TombstoneLogic.mergeAndPruneWithHorizon(
            local = newEntries,
            remote = emptyList(),
            existingHorizonMs = maxOf(tombstoneHorizonMs, newHorizonMs),
            deviceWatermarks = mergedWm,
            nowMs = nowMs,
        )
        entries.clear()
        entries.addAll(res.tombstones)
        tombstoneHorizonMs = res.tombstoneHorizonMs
        deviceWatermarks.clear()
        deviceWatermarks.putAll(mergedWm)
        val maxRev = res.tombstones.maxOfOrNull { it.revision } ?: 0L
        if (maxRev > lastRevision) lastRevision = maxRev
        persist()
    }
}
