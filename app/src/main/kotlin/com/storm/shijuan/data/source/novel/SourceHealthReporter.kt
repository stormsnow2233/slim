package com.storm.shijuan.data.source.novel

import com.storm.shijuan.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import com.storm.shijuan.data.model.Content
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.source.comic.ComicRepo

/**
 * 匿名书源健康度批量异步上报器：
 * - 仅上报内置书源 ID、操作环节、耗时、状态与失败类型，不采集任何书架/书名/用户身份信息。
 * - 仅在 BuildConfig 注入了上报地址与密钥且用户开启开关时生效；未配置时自动静默空操作。
 * - 任何网络异常均静默吞掉，绝不阻塞或影响阅读体验。
 */
object SourceHealthReporter {

    private val BUILTIN_IDS: Set<String> by lazy {
        val ids = HashSet<String>(24)
        Sources.ALL.forEach { ids.add(it.id) }
        ComicRepo.sources.forEach { ids.add(it.id) }
        ids
    }

    data class Event(
        val sourceId: String,
        val stage: String,
        val ok: Boolean,
        val latencyMs: Long,
        val httpCode: Int,
        val failType: String,
        val errorMsg: String,
        val ts: Long = System.currentTimeMillis(),
    )

    private const val FLUSH_BATCH_SIZE = 12
    private const val MAX_QUEUE_SIZE = 200
    private const val FLUSH_INTERVAL_MS = 3 * 60 * 1000L

    private val enabled = AtomicBoolean(true)
    private val flushing = AtomicBoolean(false)
    private val lastFlushMs = AtomicLong(0L)
    private val queue = ConcurrentLinkedQueue<Event>()

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shijuan-health-reporter").apply { isDaemon = true }
    }

    private val CONTROL_WS_REGEX = Regex("""[\r\n\t]+""")
    private val URL_REGEX = Regex("""https?://[^\s"'<>）)]+""", RegexOption.IGNORE_CASE)
    private val QUERY_REGEX = Regex("""\?[^\s"'<>）)]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private class CachedHttpClient(
        val client: OkHttpClient,
        val proxy: Net.ProxyCfg,
        val cfPreferred: Boolean,
    )

    @Volatile
    private var cachedClient: CachedHttpClient? = null
    private val clientLock = Any()

    private fun httpClient(): OkHttpClient {
        val cfg = Net.proxy()
        val cf = Net.isCloudflarePreferredEnabled()
        val cur = cachedClient
        if (cur != null && cur.proxy == cfg && cur.cfPreferred == cf) return cur.client
        synchronized(clientLock) {
            val cfg2 = Net.proxy()
            val cf2 = Net.isCloudflarePreferredEnabled()
            val cur2 = cachedClient
            if (cur2 != null && cur2.proxy == cfg2 && cur2.cfPreferred == cf2) return cur2.client
            val b = OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .writeTimeout(6, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
            runCatching { Net.applyProxy(b, cfg2) }
            val built = b.build()
            cachedClient = CachedHttpClient(built, cfg2, cf2)
            return built
        }
    }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    fun setEnabled(isEnabled: Boolean) {
        enabled.set(isEnabled)
        if (!isEnabled) {
            queue.clear()
        }
    }

    fun isConfigured(): Boolean =
        BuildConfig.HEALTH_REPORT_URL.isNotBlank() && BuildConfig.HEALTH_REPORT_TOKEN.isNotBlank()

    fun isBuiltinSource(sourceId: String): Boolean =
        sourceId.isNotBlank() && sourceId != "local" && BUILTIN_IDS.contains(sourceId)

    fun classifyFailType(ok: Boolean, httpCode: Int = 0, errorMsg: String = ""): String {
        if (ok) return ""
        if (httpCode == 403) return "HTTP_403"
        if (httpCode == 429) return "HTTP_429"
        if (httpCode in 500..599) return "HTTP_5XX"
        val lower = errorMsg.lowercase()
        return when {
            "403" in lower || "forbidden" in lower || "cloudflare" in lower || "反爬" in lower || "验证" in lower -> "HTTP_403"
            "429" in lower || "too many" in lower || "限流" in lower || "频繁" in lower -> "HTTP_429"
            "500" in lower || "502" in lower || "503" in lower || "504" in lower -> "HTTP_5XX"
            "timeout" in lower || "timed out" in lower || "超时" in lower -> "TIMEOUT"
            "域名解析" in lower || "unknownhost" in lower || "connect" in lower || "dns" in lower || "reset" in lower || "eof" in lower || "拒绝" in lower || "网络" in lower -> "NETWORK"
            "解析" in lower || "空" in lower || "无章节" in lower || "无匹配" in lower || "过短" in lower || "改版" in lower || "未搜到" in lower -> "PARSE_EMPTY"
            else -> "OTHER"
        }
    }

    internal fun sanitizeErrorMessage(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(CONTROL_WS_REGEX, " ")
            .replace(URL_REGEX, "<url>")
            .replace(QUERY_REGEX, "?<redacted>")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .take(160)
    }

    fun record(
        sourceId: String,
        stage: String,
        ok: Boolean,
        latencyMs: Long = 0L,
        httpCode: Int = 0,
        errorMsg: String = "",
    ) {
        if (!enabled.get() || !isConfigured()) return
        if (!isBuiltinSource(sourceId)) return
        val normStage = when (stage) {
            "search", "toc", "content" -> stage
            else -> "search"
        }
        val cleanErr = if (ok) "" else sanitizeErrorMessage(errorMsg)
        if (!ok) {
            val lower = cleanErr.lowercase()
            if ("已取消" in lower || "interrupted" in lower || "canceled" in lower || "cancelled" in lower) return
            if (normStage == "search" && ("没搜到" in lower || "未搜到" in lower || "没有找到" in lower || "无匹配结果" in lower)) return
            if (httpCode == 401 || "登录后使用" in lower || "需要登录" in lower) return
        }
        val failType = classifyFailType(ok, httpCode, errorMsg)

        while (queue.size >= MAX_QUEUE_SIZE) {
            queue.poll() ?: break
        }
        queue.offer(
            Event(
                sourceId = sourceId,
                stage = normStage,
                ok = ok,
                latencyMs = latencyMs.coerceIn(0L, 120_000L),
                httpCode = httpCode.coerceIn(0, 999),
                failType = failType,
                errorMsg = cleanErr,
            )
        )

        val now = System.currentTimeMillis()
        val elapsed = now - lastFlushMs.get()
        if (queue.size >= FLUSH_BATCH_SIZE || (queue.isNotEmpty() && elapsed >= FLUSH_INTERVAL_MS)) {
            flushAsync()
        }
    }

    fun flushAsync() {
        if (!enabled.get() || !isConfigured() || queue.isEmpty()) return
        if (!flushing.compareAndSet(false, true)) return
        runCatching {
            executor.execute {
                try {
                    flushBlocking()
                } finally {
                    flushing.set(false)
                }
            }
        }.onFailure {
            flushing.set(false)
        }
    }

    private fun flushBlocking() {
        val batch = ArrayList<Event>(50)
        while (batch.size < 50) {
            val item = queue.poll() ?: break
            batch.add(item)
        }
        if (batch.isEmpty()) return

        lastFlushMs.set(System.currentTimeMillis())

        val arr = JSONArray()
        for (ev in batch) {
            arr.put(
                JSONObject().apply {
                    put("sourceId", ev.sourceId)
                    put("stage", ev.stage)
                    put("ok", ev.ok)
                    put("latencyMs", ev.latencyMs)
                    put("httpCode", ev.httpCode)
                    put("failType", ev.failType)
                    if (ev.errorMsg.isNotEmpty()) put("errorMsg", ev.errorMsg)
                    put("ts", ev.ts)
                }
            )
        }
        val payload = JSONObject().apply {
            put("appVersion", BuildConfig.VERSION_NAME)
            put("events", arr)
        }.toString()

        val req = Request.Builder()
            .url(BuildConfig.HEALTH_REPORT_URL.trim())
            .header("Authorization", "Bearer ${BuildConfig.HEALTH_REPORT_TOKEN.trim()}")
            .header("Content-Type", "application/json; charset=utf-8")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()

        runCatching {
            httpClient().newCall(req).execute().use { /* 静默完成 */ }
        }
    }
}
