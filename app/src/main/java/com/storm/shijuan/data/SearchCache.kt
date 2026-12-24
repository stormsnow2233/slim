package com.storm.shijuan.data

import java.util.concurrent.ConcurrentHashMap

/**
 * 搜索结果与负缓存 (Negative Cache) 引擎：
 *  - 正常有结果缓存：5 分钟 TTL（300,000 ms）
 *  - 确认无结果负缓存：20 秒 TTL（20,000 ms），防短时间内重复无效扫网
 *  - 网络报错/403/超时异常：不缓存，避免瞬时故障扩散
 *  - 最大条目数上限 [MAX_ENTRIES]，超限时优先清理过期项再淘汰最早过期项
 */
object SearchCache {

    const val POSITIVE_TTL_MS = 5 * 60 * 1000L  // 5 分钟
    const val NEGATIVE_TTL_MS = 20 * 1000L       // 20 秒
    const val MAX_ENTRIES = 512

    data class Entry(
        val result: SourceResult,
        val expireAt: Long,
    ) {
        val isExpired: Boolean get() = System.currentTimeMillis() > expireAt
    }

    private val cache = ConcurrentHashMap<String, Entry>()

    private fun keyOf(sourceId: String, keyword: String): String {
        return "$sourceId:${keyword.trim().lowercase()}"
    }

    /** 检索缓存。过期或未命中返回 null */
    fun get(sourceId: String, keyword: String): SourceResult? {
        val key = keyOf(sourceId, keyword)
        val entry = cache[key] ?: return null
        if (entry.isExpired) {
            cache.remove(key, entry)
            return null
        }
        return entry.result
    }

    /** 判断是否存在未过期的缓存条目（用于搜索调度优先派发瞬时命中源） */
    fun hasFresh(sourceId: String, keyword: String): Boolean = get(sourceId, keyword) != null

    /** 写入成功结果缓存（5 分钟） */
    fun putSuccess(sourceId: String, keyword: String, result: SourceResult) {
        if (!result.ok || result.books.isEmpty()) return
        evictIfNeeded()
        val key = keyOf(sourceId, keyword)
        val expireAt = System.currentTimeMillis() + POSITIVE_TTL_MS
        cache[key] = Entry(result, expireAt)
    }

    /** 写入正常空结果负缓存（20 秒） */
    fun putNegative(sourceId: String, keyword: String, result: SourceResult) {
        if (!result.ok || result.books.isNotEmpty()) return
        evictIfNeeded()
        val key = keyOf(sourceId, keyword)
        val expireAt = System.currentTimeMillis() + NEGATIVE_TTL_MS
        cache[key] = Entry(result, expireAt)
    }

    /** 写入站点明确返回「无此书」的负缓存（20 秒；网络故障/超时/403 不会写入） */
    fun putNoHit(sourceId: String, keyword: String, result: SourceResult) {
        if (result.books.isNotEmpty()) return
        if (result.httpCode != 200) return
        val err = result.error
        val isExplicitNoHit = err.contains("没有这本书") || err.contains("没搜到")
        if (!isExplicitNoHit) return
        evictIfNeeded()
        val key = keyOf(sourceId, keyword)
        val expireAt = System.currentTimeMillis() + NEGATIVE_TTL_MS
        cache[key] = Entry(result, expireAt)
    }

    /** 智能写入：自动区分正缓存、负缓存或放弃缓存（错误） */
    fun put(sourceId: String, keyword: String, result: SourceResult) {
        if (!result.ok) return // 报错/超时/403 不缓存
        if (result.books.isNotEmpty()) {
            putSuccess(sourceId, keyword, result)
        } else {
            putNegative(sourceId, keyword, result)
        }
    }

    fun invalidate(sourceId: String, keyword: String) {
        cache.remove(keyOf(sourceId, keyword))
    }

    fun size(): Int = cache.size

    fun clear() {
        cache.clear()
    }

    private fun evictIfNeeded() {
        if (cache.size < MAX_ENTRIES) return
        val now = System.currentTimeMillis()
        for ((k, v) in cache) {
            if (now > v.expireAt) cache.remove(k, v)
        }
        if (cache.size < MAX_ENTRIES) return
        val dropCount = (cache.size - MAX_ENTRIES + MAX_ENTRIES / 8).coerceAtLeast(1)
        cache.entries
            .sortedBy { it.value.expireAt }
            .take(dropCount)
            .forEach { cache.remove(it.key, it.value) }
    }
}
