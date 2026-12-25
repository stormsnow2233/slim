package com.storm.shijuan.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLException

/** 云同步通道 */
enum class CloudSyncProvider(val id: String, val label: String) {
    NONE("none", "未启用"),
    OFFICIAL_D1("d1", "官方云同步"),
    WEBDAV("webdav", "WebDAV 网盘");

    companion object {
        fun fromId(id: String?): CloudSyncProvider = entries.firstOrNull { it.id == id } ?: NONE
    }
}

/** 云同步冲突合并策略（参考静读天下专业版） */
enum class CloudSyncStrategy(val id: String, val label: String, val desc: String) {
    SMART_MERGE("merge", "智能双向合并", "按每本书最新阅读时间合并进度与书架"),
    LOCAL_FIRST("push", "以本机为准", "上传本机数据并覆盖云端"),
    REMOTE_FIRST("pull", "以云端为准", "拉取云端数据并覆盖本机");

    companion object {
        fun fromId(id: String?): CloudSyncStrategy = entries.firstOrNull { it.id == id } ?: SMART_MERGE
    }
}

/** 云同步完整配置与最近一次同步状态 */
data class CloudSyncConfig(
    val provider: CloudSyncProvider = CloudSyncProvider.NONE,
    val autoSync: Boolean = true,
    val wifiOnly: Boolean = false,
    val syncOnOpenBook: Boolean = true,
    val promptBeforeJump: Boolean = true,
    val syncOnExitReader: Boolean = true,
    val syncOnLaunch: Boolean = true,
    val syncShelfBooks: Boolean = true,
    val syncHighlights: Boolean = true,
    val strategy: CloudSyncStrategy = CloudSyncStrategy.SMART_MERGE,
    // 官方 Cloudflare Workers + D1 同步码
    val d1Endpoint: String = CloudSyncManager.DEFAULT_D1_ENDPOINT,
    val syncCode: String = "",
    // WebDAV 用户自填配置
    val webdavUrl: String = "",
    val webdavUser: String = "",
    val webdavPassword: String = "",
    val webdavDir: String = "Shijuan",
    val webdavKeepSnapshots: Int = 5,
    // 最近同步状态
    val lastSyncAt: Long = 0L,
    val lastSyncOk: Boolean = false,
    val lastSyncSummary: String = "",
    val lastPayloadHash: String = "",
    val lastRemoteEtag: String = "",
    val lastRemoteDevice: String = "",
) {
    val isConfigured: Boolean
        get() = when (provider) {
            CloudSyncProvider.NONE -> false
            CloudSyncProvider.OFFICIAL_D1 -> CloudSyncCrypto.normalizeSyncCode(syncCode).length >= 12 &&
                d1Endpoint.trim().startsWith("http")
            CloudSyncProvider.WEBDAV -> webdavUrl.trim().startsWith("http")
        }
}

/** 打开书籍时探测到的云端更新阅读进度（供阅读器询问确认或自动跳转） */
data class RemoteBookProgressHint(
    val chapterIndex: Int,
    val chapterName: String,
    val pageIndex: Int,
    val remoteLastReadAt: Long,
    val remoteDevice: String,
    val remoteEtag: String,
    val remoteData: ShijuanBackup.BackupData,
)

/** WebDAV 远端历史快照记录 */
data class WebDavSnapshot(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    val lastModified: String,
)

/** 单次云同步执行结果 */
data class CloudSyncOutcome(
    val ok: Boolean,
    val summary: String,
    val changedLocal: Boolean = false,
    val uploaded: Boolean = false,
    val skipped: Boolean = false,
    val remoteDevice: String = "",
)

/**
 * 端到端加密与同步码工具（纯 JVM 实现，服务端 D1 仅存盲密文）。
 *
 * 线格式：[0..3] Magic "SJE1" | [4..15] 12B Random IV | [16..] AES-256-GCM Ciphertext + 16B Tag (AAD = syncId)
 */
object CloudSyncCrypto {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'J'.code.toByte(), 'E'.code.toByte(), '1'.code.toByte())
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val rng = SecureRandom()

    /** 生成 16 位易读无歧义同步码（80-bit 熵）：XXXX-XXXX-XXXX-XXXX */
    fun generateSyncCode(): String {
        val sb = StringBuilder(19)
        for (i in 0 until 16) {
            if (i > 0 && i % 4 == 0) sb.append('-')
            sb.append(ALPHABET[rng.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }

    /** 规范化用户输入：去空格与横杠、转大写 */
    fun normalizeSyncCode(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.uppercase(Locale.US)) {
            if (ch in 'A'..'Z' || ch in '0'..'9') sb.append(ch)
        }
        return sb.toString()
    }

    /** 格式化为 4-4-4-4 形式便于核对 */
    fun formatSyncCode(raw: String): String {
        val norm = normalizeSyncCode(raw)
        if (norm.length <= 4) return norm
        return norm.chunked(4).joinToString("-")
    }

    /** 由同步码派生 64 位十六进制对象键 syncId（发送给 D1 Worker） */
    fun deriveSyncId(code: String): String {
        val norm = normalizeSyncCode(code)
        require(norm.length >= 12) { "同步码长度至少 12 位" }
        return sha256Hex("shijuan-d1-id-v1:$norm")
    }

    /** 由同步码派生 64 位鉴权令牌（Worker 存其二次哈希，防止知道 syncId 就随意篡改） */
    fun deriveAuthToken(code: String): String {
        val norm = normalizeSyncCode(code)
        require(norm.length >= 12) { "同步码长度至少 12 位" }
        return sha256Hex("shijuan-d1-auth-v1:$norm")
    }

    private fun deriveAesKey(code: String): SecretKeySpec {
        val norm = normalizeSyncCode(code)
        require(norm.length >= 12) { "同步码长度至少 12 位" }
        val keyBytes = sha256Bytes("shijuan-d1-key-v1:$norm")
        return SecretKeySpec(keyBytes, "AES")
    }

    /** AES-256-GCM 本地加密 */
    fun encrypt(plain: ByteArray, code: String): ByteArray {
        val syncId = deriveSyncId(code)
        val iv = ByteArray(IV_LEN)
        rng.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveAesKey(code), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(syncId.toByteArray(StandardCharsets.UTF_8))
        val ct = cipher.doFinal(plain)
        val out = ByteArray(MAGIC.size + IV_LEN + ct.size)
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.size)
        System.arraycopy(iv, 0, out, MAGIC.size, IV_LEN)
        System.arraycopy(ct, 0, out, MAGIC.size + IV_LEN, ct.size)
        return out
    }

    /** AES-256-GCM 本地解密 */
    fun decrypt(blob: ByteArray, code: String): ByteArray {
        if (blob.size <= MAGIC.size + IV_LEN + 16) {
            throw IllegalArgumentException("云端加密数据长度异常")
        }
        for (i in MAGIC.indices) {
            if (blob[i] != MAGIC[i]) throw IllegalArgumentException("云端数据格式不匹配")
        }
        val syncId = deriveSyncId(code)
        val iv = blob.copyOfRange(MAGIC.size, MAGIC.size + IV_LEN)
        val ct = blob.copyOfRange(MAGIC.size + IV_LEN, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveAesKey(code), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(syncId.toByteArray(StandardCharsets.UTF_8))
        return try {
            cipher.doFinal(ct)
        } catch (_: Exception) {
            throw IllegalArgumentException("解密失败：请检查同步码是否正确")
        }
    }

    fun sha256Hex(text: String): String = sha256Bytes(text).joinToString("") { "%02x".format(it) }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256Bytes(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
}

/** 内部拉取结果 */
internal data class RemotePullResult(
    val notModified: Boolean = false,
    val notFound: Boolean = false,
    val payload: ByteArray? = null,
    val etag: String = "",
    val deviceName: String = "",
)

/** 内部推送结果 */
internal data class RemotePushResult(
    val ok: Boolean,
    val conflict: Boolean = false,
    val etag: String = "",
    val error: String = "",
)

/**
 * Cloudflare Workers + D1 官方云同步客户端。
 * 自动复用 Net.applyProxy（含 .us.ci / .workers.dev / .pages.dev Cloudflare 优选 IP）。
 */
internal object D1SyncClient {
    private val OCTET_STREAM = "application/octet-stream".toMediaType()
    const val MAX_PAYLOAD_BYTES = 512 * 1024 // 512 KB 上限，保护 D1 单行容量

    @Volatile
    private var client: OkHttpClient? = null
    @Volatile
    private var clientProxy: Net.ProxyCfg? = null
    @Volatile
    private var clientCfPreferred: Boolean = true

    private fun httpClient(): OkHttpClient {
        val cfg = Net.proxy()
        val cf = Net.isCloudflarePreferredEnabled()
        val cur = client
        if (cur != null && clientProxy == cfg && clientCfPreferred == cf) return cur
        synchronized(this) {
            val cur2 = client
            if (cur2 != null && clientProxy == cfg && clientCfPreferred == cf) return cur2
            val b = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
            runCatching { Net.applyProxy(b, cfg) }
            val built = b.build()
            client = built
            clientProxy = cfg
            clientCfPreferred = cf
            return built
        }
    }

    private fun normalizeEndpoint(endpoint: String): String =
        endpoint.trim().trimEnd('/')

    fun testConnection(endpoint: String, syncCode: String): Result<String> = runCatching {
        val base = normalizeEndpoint(endpoint)
        require(base.startsWith("http://") || base.startsWith("https://")) { "请填写以 http:// 或 https:// 开头的服务地址" }
        val t0 = System.currentTimeMillis()
        val req = Request.Builder()
            .url("$base/health")
            .header("User-Agent", "ShijuanSync/1.0")
            .get()
            .build()
        httpClient().newCall(req).execute().use { resp ->
            val ms = System.currentTimeMillis() - t0
            if (!resp.isSuccessful) {
                error("连接失败（HTTP ${resp.code}）")
            }
            val norm = CloudSyncCrypto.normalizeSyncCode(syncCode)
            if (norm.length >= 12) {
                val syncId = CloudSyncCrypto.deriveSyncId(norm)
                val token = CloudSyncCrypto.deriveAuthToken(norm)
                val headReq = Request.Builder()
                    .url("$base/v1/sync/$syncId")
                    .header("User-Agent", "ShijuanSync/1.0")
                    .header("X-Sync-Token", token)
                    .head()
                    .build()
                httpClient().newCall(headReq).execute().use { hResp ->
                    return@runCatching when (hResp.code) {
                        200 -> "连接正常（${ms}ms），云端已有同步备份"
                        404 -> "连接正常（${ms}ms），云端尚无数据，点击同步即可上传"
                        401, 403 -> error("同步码鉴权失败，请检查同步码")
                        else -> "服务连通（${ms}ms）"
                    }
                }
            }
            "服务连通（${ms}ms）"
        }
    }.recoverCatching { e ->
        throw IllegalStateException(CloudSyncManager.formatConnectionError(e), e)
    }

    fun pull(endpoint: String, syncCode: String, ifNoneMatch: String = ""): RemotePullResult {
        val base = normalizeEndpoint(endpoint)
        val syncId = CloudSyncCrypto.deriveSyncId(syncCode)
        val token = CloudSyncCrypto.deriveAuthToken(syncCode)
        val rb = Request.Builder()
            .url("$base/v1/sync/$syncId")
            .header("User-Agent", "ShijuanSync/1.0")
            .header("X-Sync-Token", token)
            .get()
        if (ifNoneMatch.isNotBlank()) {
            rb.header("If-None-Match", ifNoneMatch)
        }
        httpClient().newCall(rb.build()).execute().use { resp ->
            return when (resp.code) {
                304 -> RemotePullResult(notModified = true, etag = ifNoneMatch)
                404 -> RemotePullResult(notFound = true)
                401, 403 -> throw IOException("同步码校验失败（HTTP ${resp.code}）")
                in 200..299 -> {
                    val encrypted = resp.body?.bytes() ?: ByteArray(0)
                    val plain = CloudSyncCrypto.decrypt(encrypted, syncCode)
                    val etag = resp.header("ETag").orEmpty().trim('"')
                    val dev = resp.header("X-Device-Name").orEmpty()
                    RemotePullResult(payload = plain, etag = etag, deviceName = dev)
                }
                else -> throw IOException("连接失败（HTTP ${resp.code}）")
            }
        }
    }

    fun push(
        endpoint: String,
        syncCode: String,
        plainPayload: ByteArray,
        deviceName: String,
        ifMatch: String = "",
    ): RemotePushResult {
        val encrypted = CloudSyncCrypto.encrypt(plainPayload, syncCode)
        if (encrypted.size > MAX_PAYLOAD_BYTES) {
            return RemotePushResult(false, error = "同步包超过 512 KB 上限（当前 ${encrypted.size / 1024} KB）")
        }
        val base = normalizeEndpoint(endpoint)
        val syncId = CloudSyncCrypto.deriveSyncId(syncCode)
        val token = CloudSyncCrypto.deriveAuthToken(syncCode)
        val safeDev = URLEncoder.encode(deviceName.take(40), "UTF-8")
        val rb = Request.Builder()
            .url("$base/v1/sync/$syncId")
            .header("User-Agent", "ShijuanSync/1.0")
            .header("X-Sync-Token", token)
            .header("X-Device-Name", safeDev)
            .put(encrypted.toRequestBody(OCTET_STREAM))
        if (ifMatch.isNotBlank()) {
            rb.header("If-Match", ifMatch)
        }
        httpClient().newCall(rb.build()).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            return when (resp.code) {
                409 -> RemotePushResult(ok = false, conflict = true, error = "云端已被其他设备更新")
                401, 403 -> RemotePushResult(ok = false, error = "同步码校验失败（HTTP ${resp.code}）")
                413 -> RemotePushResult(ok = false, error = "云端拒绝：同步包过大")
                429 -> RemotePushResult(ok = false, error = "同步过于频繁，请稍后再试")
                in 200..299 -> {
                    val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                    val etag = json?.optString("etag").orEmpty()
                        .ifBlank { resp.header("ETag").orEmpty().trim('"') }
                    RemotePushResult(ok = true, etag = etag)
                }
                else -> {
                    val msg = runCatching { JSONObject(bodyStr).optString("error") }.getOrNull().orEmpty()
                    RemotePushResult(ok = false, error = msg.ifBlank { "连接失败（HTTP ${resp.code}）" })
                }
            }
        }
    }
}

/**
 * 标准 WebDAV 客户端（零第三方依赖，兼容坚果云 / Alist / Nextcloud / 群晖 / 飞牛 NAS 等）。
 */
internal object WebDavSyncClient {
    private val OCTET_STREAM = "application/octet-stream".toMediaType()
    private val XML_MEDIA = "application/xml; charset=utf-8".toMediaType()
    private const val LATEST_FILE = "shijuan_latest.shijuan"
    private const val SNAPSHOT_DIR = "snapshots"
    private const val PROPFIND_BODY =
        """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:getlastmodified/><d:getetag/><d:resourcetype/></d:prop></d:propfind>"""

    @Volatile
    private var client: OkHttpClient? = null
    @Volatile
    private var clientProxy: Net.ProxyCfg? = null

    private fun httpClient(): OkHttpClient {
        val cfg = Net.proxy()
        val cur = client
        if (cur != null && clientProxy == cfg) return cur
        synchronized(this) {
            val cur2 = client
            if (cur2 != null && clientProxy == cfg) return cur2
            val b = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
            runCatching { Net.applyProxy(b, cfg) }
            val built = b.build()
            client = built
            clientProxy = cfg
            return built
        }
    }

    /** 将用户填写的服务器地址与远程目录规范化拼接（返回带尾斜杠的目录 URL） */
    internal fun resolveSyncDirUrl(serverUrl: String, remoteDir: String): String {
        val base = serverUrl.trim().trimEnd('/')
        val cleanDir = remoteDir.trim().trim('/').split('/').filter { it.isNotBlank() && it != ".." && it != "." }
        if (cleanDir.isEmpty()) return "$base/"
        val encoded = cleanDir.joinToString("/") { seg ->
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        return "$base/$encoded/"
    }

    private fun authHeader(user: String, pass: String): String? =
        if (user.isNotBlank() || pass.isNotBlank()) Credentials.basic(user, pass, StandardCharsets.UTF_8) else null

    private fun Request.Builder.withAuth(user: String, pass: String): Request.Builder {
        header("User-Agent", "ShijuanWebDAV/1.0")
        authHeader(user, pass)?.let { header("Authorization", it) }
        return this
    }

    private fun mkcol(dirUrl: String, user: String, pass: String): Int {
        val req = Request.Builder()
            .url(dirUrl)
            .withAuth(user, pass)
            .method("MKCOL", ByteArray(0).toRequestBody(null))
            .build()
        return httpClient().newCall(req).execute().use { it.code }
    }

    private fun ensureDirPath(serverUrl: String, remoteDir: String, user: String, pass: String) {
        val base = serverUrl.trim().trimEnd('/')
        val segments = remoteDir.trim().trim('/').split('/').filter { it.isNotBlank() && it != ".." && it != "." }
        var cur = base
        for (seg in segments) {
            val enc = URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            cur = "$cur/$enc"
            val code = mkcol("$cur/", user, pass)
            // 201 Created / 405 Already exists / 301 / 409 部分网盘目录已存在
            if (code == 401 || code == 403) {
                throw IOException(friendlyWebDavError(code))
            }
        }
    }

    private fun friendlyWebDavError(code: Int): String = when (code) {
        401 -> "WebDAV 认证失败（401），请检查账号与应用密码"
        403 -> "WebDAV 权限不足（403），请确认目录可读写"
        404 -> "WebDAV 路径不存在（404），请检查服务器地址"
        405 -> "服务器不支持该 WebDAV 方法（405）"
        507 -> "WebDAV 网盘空间不足（507）"
        else -> "WebDAV 请求失败（HTTP $code）"
    }

    fun testConnection(serverUrl: String, user: String, pass: String, remoteDir: String): Result<String> = runCatching {
        val base = serverUrl.trim()
        require(base.startsWith("http://") || base.startsWith("https://")) { "请填写完整的 WebDAV 地址（含 https://）" }
        val t0 = System.currentTimeMillis()
        val probeReq = Request.Builder()
            .url(base.trimEnd('/') + "/")
            .withAuth(user, pass)
            .header("Depth", "0")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA))
            .build()
        httpClient().newCall(probeReq).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403 || resp.code == 404) {
                error(friendlyWebDavError(resp.code))
            }
            if (resp.code !in 200..299 && resp.code != 207) {
                error(friendlyWebDavError(resp.code))
            }
        }
        ensureDirPath(base, remoteDir, user, pass)
        val ms = System.currentTimeMillis() - t0
        "WebDAV 连接成功（${ms}ms），目录已就绪"
    }.recoverCatching { e ->
        throw IllegalStateException(CloudSyncManager.formatConnectionError(e), e)
    }

    fun pull(
        serverUrl: String,
        user: String,
        pass: String,
        remoteDir: String,
        ifNoneMatch: String = "",
    ): RemotePullResult {
        val fileUrl = resolveSyncDirUrl(serverUrl, remoteDir) + LATEST_FILE
        val rb = Request.Builder()
            .url(fileUrl)
            .withAuth(user, pass)
            .get()
        if (ifNoneMatch.isNotBlank()) {
            rb.header("If-None-Match", ifNoneMatch)
        }
        httpClient().newCall(rb.build()).execute().use { resp ->
            return when (resp.code) {
                304 -> RemotePullResult(notModified = true, etag = ifNoneMatch)
                404 -> RemotePullResult(notFound = true)
                401, 403 -> throw IOException(friendlyWebDavError(resp.code))
                in 200..299 -> {
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    val etag = resp.header("ETag").orEmpty().trim('"')
                    RemotePullResult(payload = bytes, etag = etag)
                }
                else -> throw IOException(friendlyWebDavError(resp.code))
            }
        }
    }

    fun push(
        serverUrl: String,
        user: String,
        pass: String,
        remoteDir: String,
        payload: ByteArray,
        keepSnapshots: Int = 5,
    ): RemotePushResult {
        ensureDirPath(serverUrl, remoteDir, user, pass)
        val dirUrl = resolveSyncDirUrl(serverUrl, remoteDir)
        val latestUrl = dirUrl + LATEST_FILE
        val req = Request.Builder()
            .url(latestUrl)
            .withAuth(user, pass)
            .put(payload.toRequestBody(OCTET_STREAM))
            .build()
        val etag: String
        httpClient().newCall(req).execute().use { resp ->
            if (resp.code !in 200..299) {
                return RemotePushResult(false, error = friendlyWebDavError(resp.code))
            }
            etag = resp.header("ETag").orEmpty().trim('"')
        }

        // 可选写入一份时间戳快照并按保留份数滚动清理（失败不影响主同步）
        if (keepSnapshots > 0) {
            runCatching {
                val snapDirUrl = "$dirUrl$SNAPSHOT_DIR/"
                mkcol(snapDirUrl, user, pass)
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val snapUrl = "${snapDirUrl}shijuan_$stamp.shijuan"
                val snapReq = Request.Builder()
                    .url(snapUrl)
                    .withAuth(user, pass)
                    .put(payload.toRequestBody(OCTET_STREAM))
                    .build()
                httpClient().newCall(snapReq).execute().close()
                pruneSnapshots(snapDirUrl, user, pass, keepSnapshots)
            }
        }

        return RemotePushResult(ok = true, etag = etag)
    }

    fun listSnapshots(serverUrl: String, user: String, pass: String, remoteDir: String): Result<List<WebDavSnapshot>> = runCatching {
        val dirUrl = resolveSyncDirUrl(serverUrl, remoteDir)
        val snapDirUrl = "$dirUrl$SNAPSHOT_DIR/"
        val req = Request.Builder()
            .url(snapDirUrl)
            .withAuth(user, pass)
            .header("Depth", "1")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA))
            .build()
        httpClient().newCall(req).execute().use { resp ->
            if (resp.code == 404) return@runCatching emptyList()
            if (resp.code !in 200..299 && resp.code != 207) {
                error(friendlyWebDavError(resp.code))
            }
            val xml = resp.body?.string().orEmpty()
            parsePropfindSnapshots(snapDirUrl, xml)
        }
    }

    fun pullSnapshot(user: String, pass: String, snapshotUrl: String): Result<ByteArray> = runCatching {
        val req = Request.Builder()
            .url(snapshotUrl)
            .withAuth(user, pass)
            .get()
            .build()
        httpClient().newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error(friendlyWebDavError(resp.code))
            resp.body?.bytes() ?: error("快照文件为空")
        }
    }

    private fun pruneSnapshots(snapDirUrl: String, user: String, pass: String, keep: Int) {
        val req = Request.Builder()
            .url(snapDirUrl)
            .withAuth(user, pass)
            .header("Depth", "1")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA))
            .build()
        val xml = httpClient().newCall(req).execute().use { resp ->
            if (resp.code !in 200..299 && resp.code != 207) return
            resp.body?.string().orEmpty()
        }
        val all = parsePropfindSnapshots(snapDirUrl, xml)
        if (all.size <= keep) return
        for (old in all.drop(keep)) {
            runCatching {
                val del = Request.Builder()
                    .url(old.url)
                    .withAuth(user, pass)
                    .delete()
                    .build()
                httpClient().newCall(del).execute().close()
            }
        }
    }

    private val RESPONSE_BLOCK_REGEX = Regex("""<(?:\w+:)?response\b[^>]*>(.*?)</(?:\w+:)?response>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val HREF_REGEX = Regex("""<(?:\w+:)?href\b[^>]*>(.*?)</(?:\w+:)?href>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val LENGTH_REGEX = Regex("""<(?:\w+:)?getcontentlength\b[^>]*>(.*?)</(?:\w+:)?getcontentlength>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val MODIFIED_REGEX = Regex("""<(?:\w+:)?getlastmodified\b[^>]*>(.*?)</(?:\w+:)?getlastmodified>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    /** 解析标准 WebDAV PROPFIND XML 响应中的 .shijuan 快照列表（按名称倒序，最新在前） */
    internal fun parsePropfindSnapshots(baseDirUrl: String, xml: String): List<WebDavSnapshot> {
        val baseUri = runCatching { URI(baseDirUrl) }.getOrNull() ?: return emptyList()
        val out = ArrayList<WebDavSnapshot>()
        for (m in RESPONSE_BLOCK_REGEX.findAll(xml)) {
            val block = m.groupValues[1]
            val rawHref = HREF_REGEX.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (rawHref.isEmpty() || rawHref.endsWith("/")) continue
            val resolved = runCatching { baseUri.resolve(rawHref).toString() }.getOrNull() ?: continue
            val name = resolved.substringAfterLast('/')
            if (!name.endsWith(".shijuan", ignoreCase = true)) continue
            val len = LENGTH_REGEX.find(block)?.groupValues?.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
            val mod = MODIFIED_REGEX.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            out.add(WebDavSnapshot(name = name, url = resolved, sizeBytes = len, lastModified = mod))
        }
        return out.sortedByDescending { it.name }
    }
}

/**
 * 拾卷云同步统一调度器：
 * - 支持官方 Cloudflare D1 同步码与 WebDAV 网盘双通道
 * - 端到端加密 + 内容指纹防重复写入 + 乐观锁冲突自动拉取合并重传
 * - 参考静读天下专业版自动同步时机：启动拉取、退阅读/切后台防抖上传
 */
object CloudSyncManager {
    const val DEFAULT_D1_ENDPOINT = "https://shijuan-sync.pages.dev"

    private const val AUTO_PUSH_COOLDOWN_MS = 90_000L
    private const val READER_EXIT_COOLDOWN_MS = 25_000L
    private const val AUTO_LAUNCH_COOLDOWN_MS = 30_000L

    private val USER_ERROR_PREFIXES = listOf(
        "请先",
        "请填写",
        "同步码",
        "同步包",
        "同步过于频繁",
        "解密失败",
        "云端",
        "连接失败",
        "WebDAV",
        "上传",
        "服务端",
        "服务器",
    )

    internal fun formatConnectionError(t: Throwable): String {
        val msg = t.message?.trim().orEmpty()
        if (t is IllegalArgumentException || t is IllegalStateException) {
            if (msg.startsWith("服务端返回 HTTP ")) {
                val code = msg.removePrefix("服务端返回 HTTP ").trim()
                if (code.isNotEmpty()) return "连接失败（HTTP $code）"
            }
            if (USER_ERROR_PREFIXES.any { msg.startsWith(it) }) {
                return msg
            }
        }
        return when (t) {
            is UnknownHostException -> "连接失败（ERR_DNS）"
            is SocketTimeoutException -> "连接失败（ERR_TIMEOUT）"
            is ConnectException -> "连接失败（ERR_CONNECT）"
            is SSLException -> "连接失败（ERR_SSL）"
            is IOException -> {
                if (msg.contains("连接失败") || msg.contains("HTTP ") || msg.contains("同步码") || msg.contains("WebDAV")) {
                    msg
                } else {
                    "连接失败（ERR_NETWORK）"
                }
            }
            else -> "连接失败（ERR_UNKNOWN）"
        }
    }

    private val syncMutex = Mutex()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastAutoPushMs = 0L
    @Volatile
    private var lastAutoLaunchMs = 0L

    private fun currentDeviceName(): String {
        val brand = runCatching { Build.BRAND.orEmpty() }.getOrDefault("")
        val model = runCatching { Build.MODEL.orEmpty() }.getOrDefault("")
        val combined = listOf(brand, model)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.US) }
            .joinToString(" ")
        return combined.ifBlank { "Android" }.take(32)
    }

    private fun canAutoSyncNetwork(ctx: Context, cfg: CloudSyncConfig): Boolean {
        if (!Offline.isOnline(ctx)) return false
        if (cfg.wifiOnly && !Offline.isWifi(ctx)) return false
        return true
    }

    /** 立即执行一次完整同步（支持指定覆盖策略，默认按用户配置的策略执行） */
    suspend fun syncNow(
        ctx: Context,
        store: Store,
        overrideStrategy: CloudSyncStrategy? = null,
        skipIfUnchanged: Boolean = false,
    ): CloudSyncOutcome = syncMutex.withLock {
        val cfg = store.cloudSyncConfig()
        if (cfg.provider == CloudSyncProvider.NONE) {
            return@withLock CloudSyncOutcome(false, "未启用云同步")
        }
        if (!cfg.isConfigured) {
            val hint = if (cfg.provider == CloudSyncProvider.OFFICIAL_D1) "请先生成或填写同步码" else "请先填写 WebDAV 地址"
            return@withLock CloudSyncOutcome(false, hint)
        }
        if (!Offline.isOnline(ctx)) {
            return@withLock CloudSyncOutcome(false, "当前无网络连接")
        }

        val strategy = overrideStrategy ?: cfg.strategy
        val localData = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
        val localFingerprint = ShijuanBackup.contentFingerprint(localData)

        return@withLock try {
            val outcome = when (strategy) {
                CloudSyncStrategy.LOCAL_FIRST -> executePushOnly(store, cfg, localData, localFingerprint, skipIfUnchanged)
                CloudSyncStrategy.REMOTE_FIRST -> executePullOverwrite(store, cfg)
                CloudSyncStrategy.SMART_MERGE -> executeSmartMerge(store, cfg, localData, localFingerprint, skipIfUnchanged)
            }
            outcome
        } catch (e: Exception) {
            val msg = formatConnectionError(e)
            DevLog.e("CloudSync", "同步异常: $msg", e)
            store.saveCloudSyncConfig(
                cfg.copy(
                    lastSyncAt = System.currentTimeMillis(),
                    lastSyncOk = false,
                    lastSyncSummary = msg,
                )
            )
            CloudSyncOutcome(false, msg)
        }
    }

    private fun executePushOnly(
        store: Store,
        cfg: CloudSyncConfig,
        localData: ShijuanBackup.BackupData,
        localFingerprint: String,
        skipIfUnchanged: Boolean,
    ): CloudSyncOutcome {
        if (skipIfUnchanged && localFingerprint == cfg.lastPayloadHash) {
            return CloudSyncOutcome(true, "本地无变更，无需上传", skipped = true)
        }
        val now = System.currentTimeMillis()
        val deviceId = store.syncDeviceId()
        val pushData = if (deviceId.isNotBlank()) {
            val updatedWatermarks = TombstoneLogic.mergeDeviceWatermarks(
                local = localData.deviceWatermarks,
                remote = emptyMap(),
                currentDeviceId = deviceId,
                nowMs = now,
            )
            localData.copy(deviceWatermarks = updatedWatermarks)
        } else {
            localData
        }
        val bytes = ShijuanBackup.encode(pushData)
        val push = pushRaw(cfg, bytes, ifMatch = "")
        if (!push.ok) error(push.error.ifBlank { "上传云端失败" })
        if (deviceId.isNotBlank()) {
            store.tombstoneStore.replaceAll(
                newEntries = pushData.tombstones,
                newHorizonMs = pushData.tombstoneHorizonMs,
                newWatermarks = pushData.deviceWatermarks,
                nowMs = now,
            )
        }
        val summary = "已上传：${localData.novels.size} 本小说，${localData.comics.size} 部漫画"
        store.saveCloudSyncConfig(
            cfg.copy(
                lastSyncAt = now,
                lastSyncOk = true,
                lastSyncSummary = summary,
                lastPayloadHash = localFingerprint,
                lastRemoteEtag = push.etag.ifBlank { cfg.lastRemoteEtag },
                lastRemoteDevice = currentDeviceName(),
            )
        )
        return CloudSyncOutcome(true, summary, uploaded = true, remoteDevice = currentDeviceName())
    }

    private fun executePullOverwrite(store: Store, cfg: CloudSyncConfig): CloudSyncOutcome {
        val pull = pullRaw(cfg, ifNoneMatch = "")
        if (pull.notFound || pull.payload == null) {
            error("云端暂无同步数据")
        }
        val remoteData = ShijuanBackup.parseFromBytes(pull.payload)
        val res = ShijuanBackup.applyBackup(store, remoteData, overwrite = true)
        val newLocal = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
        val newHash = ShijuanBackup.contentFingerprint(newLocal)
        val summary = "已从云端恢复：${res.totalNovels} 本小说，${res.totalComics} 部漫画"
        store.saveCloudSyncConfig(
            cfg.copy(
                lastSyncAt = System.currentTimeMillis(),
                lastSyncOk = true,
                lastSyncSummary = summary,
                lastPayloadHash = newHash,
                lastRemoteEtag = pull.etag.ifBlank { cfg.lastRemoteEtag },
                lastRemoteDevice = decodeDeviceName(pull.deviceName).ifBlank { cfg.lastRemoteDevice },
            )
        )
        return CloudSyncOutcome(true, summary, changedLocal = true, remoteDevice = decodeDeviceName(pull.deviceName))
    }

    internal data class SmartMergePlan(
        val localTarget: ShijuanBackup.BackupData,
        val cloudTarget: ShijuanBackup.BackupData,
        val localChanged: Boolean,
        val needUpload: Boolean,
        val staleRecovered: Boolean,
    )

    internal fun shouldPushWatermarkAck(
        deviceId: String,
        remoteData: ShijuanBackup.BackupData,
    ): Boolean {
        val cleanId = deviceId.trim()
        if (cleanId.isBlank()) return false
        val remoteWm = remoteData.deviceWatermarks[cleanId] ?: 0L
        if (remoteWm <= 0L) return true
        val latestTombstoneTs = maxOf(
            remoteData.tombstoneHorizonMs,
            remoteData.tombstones.maxOfOrNull { maxOf(it.deletedAt, it.restoredAt) } ?: 0L,
        )
        return remoteWm < latestTombstoneTs
    }

    internal fun buildSmartMergePlan(
        local: ShijuanBackup.BackupData,
        remote: ShijuanBackup.BackupData?,
        syncShelfBooks: Boolean,
        syncHighlights: Boolean,
        localLastSyncAt: Long,
        deviceId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): SmartMergePlan {
        if (remote == null) {
            val cloudWithWm = if (deviceId.isNotBlank()) {
                local.copy(
                    deviceWatermarks = TombstoneLogic.mergeDeviceWatermarks(
                        local = local.deviceWatermarks,
                        remote = emptyMap(),
                        currentDeviceId = deviceId,
                        nowMs = nowMs,
                    )
                )
            } else {
                local
            }
            return SmartMergePlan(
                localTarget = local,
                cloudTarget = cloudWithWm,
                localChanged = false,
                needUpload = true,
                staleRecovered = false,
            )
        }

        val staleRecovered = TombstoneLogic.isStaleDevice(localLastSyncAt, remote.tombstoneHorizonMs)
        val initialLocalHash = ShijuanBackup.contentFingerprint(local)
        val remoteHash = ShijuanBackup.contentFingerprint(remote)
        val effectiveNow = maxOf(
            nowMs,
            local.exportedAt,
            remote.exportedAt,
            remote.tombstoneHorizonMs,
            remote.tombstones.maxOfOrNull { maxOf(it.deletedAt, it.restoredAt) } ?: 0L,
        )

        var localTarget = local
        var cloudTarget = local
        var localChanged = false

        if (remoteHash != initialLocalHash) {
            val mergedForLocalRaw = ShijuanBackup.mergeBackupData(
                local = local,
                remote = remote,
                includeNewShelfBooks = syncShelfBooks,
                nowMs = effectiveNow,
                localLastSyncAt = localLastSyncAt,
                localDeviceId = deviceId,
            )
            // 关闭“同步书签与划线”时，本地不改动笔记/划线，指纹对比也忽略远端笔记差异
            val mergedForLocal = if (syncHighlights) {
                mergedForLocalRaw
            } else {
                mergedForLocalRaw.copy(notes = emptyList(), highlights = emptyMap())
            }
            if (ShijuanBackup.contentFingerprint(mergedForLocal) != initialLocalHash) {
                localChanged = true
            }
            localTarget = mergedForLocal

            // 关闭“同步书签与划线”时，普通智能合并保留云端已有笔记、划线及笔记墓碑，避免抹除其他设备的云端笔记
            val localForCloud = if (syncHighlights) {
                local
            } else {
                local.copy(
                    tombstones = local.tombstones.filterNot { it.entityType == DeletedEntry.TYPE_NOTE },
                )
            }
            // 若关闭“同步书架书籍”，上传云端时仍保留远端已有书籍，避免误删其他设备的书架
            val mergedForCloudRaw = if (syncShelfBooks && syncHighlights) {
                mergedForLocalRaw
            } else {
                ShijuanBackup.mergeBackupData(
                    local = localForCloud,
                    remote = remote,
                    includeNewShelfBooks = true,
                    nowMs = effectiveNow,
                    localLastSyncAt = localLastSyncAt,
                    localDeviceId = deviceId,
                )
            }
            cloudTarget = if (syncHighlights) {
                mergedForCloudRaw
            } else {
                mergedForCloudRaw.copy(
                    notes = remote.notes,
                    highlights = remote.highlights,
                )
            }
        }

        val needWatermarkAck = shouldPushWatermarkAck(deviceId, remote)
        val mergedWatermarks = TombstoneLogic.mergeDeviceWatermarks(
            local = cloudTarget.deviceWatermarks,
            remote = remote.deviceWatermarks,
            currentDeviceId = deviceId,
            nowMs = effectiveNow,
        )
        val cloudFinalHash = ShijuanBackup.contentFingerprint(cloudTarget)
        val needUpload = cloudFinalHash != remoteHash || needWatermarkAck
        if (needUpload && deviceId.isNotBlank()) {
            cloudTarget = cloudTarget.copy(deviceWatermarks = mergedWatermarks)
        }

        return SmartMergePlan(
            localTarget = localTarget,
            cloudTarget = cloudTarget,
            localChanged = localChanged,
            needUpload = needUpload,
            staleRecovered = staleRecovered,
        )
    }

    private fun executeSmartMerge(
        store: Store,
        cfg: CloudSyncConfig,
        initialLocal: ShijuanBackup.BackupData,
        initialLocalHash: String,
        skipIfUnchanged: Boolean,
    ): CloudSyncOutcome {
        val localChanged = initialLocalHash != cfg.lastPayloadHash
        // 若本地没变化且有上次的 ETag，带 If-None-Match 探查远端，双方均无变化则 304 秒返
        val pull = pullRaw(cfg, ifNoneMatch = if (!localChanged) cfg.lastRemoteEtag else "")
        if (pull.notModified) {
            if (skipIfUnchanged) {
                return CloudSyncOutcome(true, "已是最新，无需同步", skipped = true)
            }
            val summary = "已是最新：${initialLocal.novels.size} 本小说，${initialLocal.comics.size} 部漫画"
            store.saveCloudSyncConfig(
                cfg.copy(
                    lastSyncAt = System.currentTimeMillis(),
                    lastSyncOk = true,
                    lastSyncSummary = summary,
                )
            )
            return CloudSyncOutcome(true, summary, skipped = true)
        }

        val deviceId = store.syncDeviceId()
        val remoteDevice = decodeDeviceName(pull.deviceName)
        var remoteEtag = pull.etag
        val remoteData = if (!pull.notFound && pull.payload != null) {
            ShijuanBackup.parseFromBytes(pull.payload)
        } else {
            null
        }

        val initialPlan = buildSmartMergePlan(
            local = initialLocal,
            remote = remoteData,
            syncShelfBooks = cfg.syncShelfBooks,
            syncHighlights = cfg.syncHighlights,
            localLastSyncAt = cfg.lastSyncAt,
            deviceId = deviceId,
        )
        var localWorking = initialPlan.localTarget
        var cloudWorking = initialPlan.cloudTarget
        var changedLocal = false
        var staleRecovered = initialPlan.staleRecovered

        if (initialPlan.localChanged) {
            ShijuanBackup.applyBackup(
                store = store,
                data = localWorking,
                overwrite = true,
                includeHighlights = cfg.syncHighlights,
            )
            changedLocal = true
        }

        var uploaded = false
        if (initialPlan.needUpload) {
            val bytes = ShijuanBackup.encode(cloudWorking)
            var push = pushRaw(cfg, bytes, ifMatch = remoteEtag)
            var didPush = true
            // 遇到并发 409 冲突：再拉一次最新远端合并重传一次
            if (push.conflict) {
                val retryPull = pullRaw(cfg, ifNoneMatch = "")
                if (!retryPull.notFound && retryPull.payload != null) {
                    val latestRemote = ShijuanBackup.parseFromBytes(retryPull.payload)
                    val retryPlan = buildSmartMergePlan(
                        local = localWorking,
                        remote = latestRemote,
                        syncShelfBooks = cfg.syncShelfBooks,
                        syncHighlights = cfg.syncHighlights,
                        localLastSyncAt = cfg.lastSyncAt,
                        deviceId = deviceId,
                    )
                    if (retryPlan.staleRecovered) staleRecovered = true
                    localWorking = retryPlan.localTarget
                    if (retryPlan.localChanged) {
                        ShijuanBackup.applyBackup(
                            store = store,
                            data = localWorking,
                            overwrite = true,
                            includeHighlights = cfg.syncHighlights,
                        )
                        changedLocal = true
                    }
                    cloudWorking = retryPlan.cloudTarget
                    remoteEtag = retryPull.etag
                    if (retryPlan.needUpload) {
                        push = pushRaw(cfg, ShijuanBackup.encode(cloudWorking), ifMatch = remoteEtag)
                    } else {
                        didPush = false
                        push = RemotePushResult(ok = true, etag = remoteEtag)
                    }
                } else {
                    push = pushRaw(cfg, ShijuanBackup.encode(cloudWorking), ifMatch = remoteEtag)
                }
            }
            if (!push.ok) error(push.error.ifBlank { "上传合并结果失败" })
            remoteEtag = push.etag.ifBlank { remoteEtag }
            uploaded = didPush
            if (!changedLocal && uploaded && deviceId.isNotBlank()) {
                store.tombstoneStore.replaceAll(
                    newEntries = localWorking.tombstones,
                    newHorizonMs = maxOf(localWorking.tombstoneHorizonMs, cloudWorking.tombstoneHorizonMs),
                    newWatermarks = cloudWorking.deviceWatermarks,
                )
            }
        }

        val actionLabel = when {
            changedLocal && uploaded -> "双向合并完成"
            changedLocal -> "已从云端合并"
            uploaded -> "已上传最新进度"
            else -> "已是最新"
        }
        val staleNote = if (staleRecovered) "（长期离线已按云端水位防复活）" else ""
        val summary = "$actionLabel：${localWorking.novels.size} 本小说，${localWorking.comics.size} 部漫画$staleNote"
        val persistedLocal = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
        store.saveCloudSyncConfig(
            cfg.copy(
                lastSyncAt = System.currentTimeMillis(),
                lastSyncOk = true,
                lastSyncSummary = summary,
                lastPayloadHash = ShijuanBackup.contentFingerprint(persistedLocal),
                lastRemoteEtag = remoteEtag,
                lastRemoteDevice = if (uploaded) currentDeviceName() else remoteDevice.ifBlank { cfg.lastRemoteDevice },
            )
        )
        return CloudSyncOutcome(
            ok = true,
            summary = summary,
            changedLocal = changedLocal,
            uploaded = uploaded,
            remoteDevice = if (uploaded) currentDeviceName() else remoteDevice,
        )
    }

    private fun pullRaw(cfg: CloudSyncConfig, ifNoneMatch: String): RemotePullResult = when (cfg.provider) {
        CloudSyncProvider.OFFICIAL_D1 -> D1SyncClient.pull(cfg.d1Endpoint, cfg.syncCode, ifNoneMatch)
        CloudSyncProvider.WEBDAV -> WebDavSyncClient.pull(cfg.webdavUrl, cfg.webdavUser, cfg.webdavPassword, cfg.webdavDir, ifNoneMatch)
        CloudSyncProvider.NONE -> RemotePullResult(notFound = true)
    }

    private fun pushRaw(cfg: CloudSyncConfig, payload: ByteArray, ifMatch: String): RemotePushResult = when (cfg.provider) {
        CloudSyncProvider.OFFICIAL_D1 -> D1SyncClient.push(cfg.d1Endpoint, cfg.syncCode, payload, currentDeviceName(), ifMatch)
        CloudSyncProvider.WEBDAV -> WebDavSyncClient.push(
            cfg.webdavUrl, cfg.webdavUser, cfg.webdavPassword, cfg.webdavDir, payload, cfg.webdavKeepSnapshots,
        )
        CloudSyncProvider.NONE -> RemotePushResult(false, error = "未启用云同步")
    }

    private fun decodeDeviceName(raw: String): String =
        runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim()

    /** 测试当前配置连通性 */
    fun testConnection(cfg: CloudSyncConfig): Result<String> = when (cfg.provider) {
        CloudSyncProvider.NONE -> Result.failure(IllegalStateException("请先选择一种云同步方式"))
        CloudSyncProvider.OFFICIAL_D1 -> D1SyncClient.testConnection(cfg.d1Endpoint, cfg.syncCode)
        CloudSyncProvider.WEBDAV -> WebDavSyncClient.testConnection(cfg.webdavUrl, cfg.webdavUser, cfg.webdavPassword, cfg.webdavDir)
    }

    /** 列出 WebDAV 历史快照 */
    fun listWebDavSnapshots(cfg: CloudSyncConfig): Result<List<WebDavSnapshot>> {
        if (cfg.provider != CloudSyncProvider.WEBDAV || !cfg.isConfigured) {
            return Result.failure(IllegalStateException("请先配置 WebDAV 服务器"))
        }
        return WebDavSyncClient.listSnapshots(cfg.webdavUrl, cfg.webdavUser, cfg.webdavPassword, cfg.webdavDir)
    }

    /** 从指定 WebDAV 历史快照恢复 */
    fun restoreWebDavSnapshot(store: Store, cfg: CloudSyncConfig, snapshot: WebDavSnapshot, overwrite: Boolean): Result<String> = runCatching {
        val bytes = WebDavSyncClient.pullSnapshot(cfg.webdavUser, cfg.webdavPassword, snapshot.url).getOrThrow()
        val data = ShijuanBackup.parseFromBytes(bytes)
        val res = if (overwrite) {
            ShijuanBackup.applyBackup(store, data, overwrite = true)
        } else {
            val local = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
            val merged = ShijuanBackup.mergeBackupData(
                local = local,
                remote = data,
                includeNewShelfBooks = cfg.syncShelfBooks,
                localLastSyncAt = cfg.lastSyncAt,
                localDeviceId = store.syncDeviceId(),
            )
            ShijuanBackup.applyBackup(store, merged, overwrite = true, includeHighlights = cfg.syncHighlights)
        }
        val modeText = if (overwrite) "覆盖恢复" else "合并恢复"
        "已从快照$modeText：${res.totalNovels} 本小说，${res.totalComics} 部漫画"
    }

    /**
     * 比较本地与云端指定书籍的阅读进度，仅当云端存在更新或更靠后的位置时返回跳转提示。
     */
    internal fun findNewerRemoteProgress(
        localData: ShijuanBackup.BackupData,
        remoteData: ShijuanBackup.BackupData,
        bookUrl: String,
        sourceId: String,
        currentChapterIndex: Int,
        currentPageIndex: Int,
        remoteDevice: String = "",
        remoteEtag: String = "",
    ): RemoteBookProgressHint? {
        val remoteShelf = remoteData.novels.firstOrNull { it.book.url == bookUrl && it.book.sourceId == sourceId }
            ?: remoteData.novels.firstOrNull { it.book.url == bookUrl }
        val remoteRec = remoteData.readingRecords.firstOrNull { it.book.url == bookUrl && it.book.sourceId == sourceId }
            ?: remoteData.readingRecords.firstOrNull { it.book.url == bookUrl }
        val remoteProg = remoteData.progresses[bookUrl]
        if (remoteShelf == null && remoteRec == null && remoteProg == null) return null

        var remoteCh = 0
        var remoteChName = ""
        var remotePage = 0
        var remoteLastReadAt = 0L

        if (remoteShelf != null && remoteRec != null) {
            val pickRec = when {
                remoteRec.lastReadAt != remoteShelf.lastReadAt -> remoteRec.lastReadAt > remoteShelf.lastReadAt
                remoteRec.chapterIndex != remoteShelf.chapterIndex -> remoteRec.chapterIndex > remoteShelf.chapterIndex
                else -> remoteRec.pageIndex > remoteShelf.pageIndex
            }
            if (pickRec) {
                remoteCh = remoteRec.chapterIndex
                remoteChName = remoteRec.chapterName
                remotePage = remoteRec.pageIndex
                remoteLastReadAt = remoteRec.lastReadAt
            } else {
                remoteCh = remoteShelf.chapterIndex
                remoteChName = remoteShelf.chapterName
                remotePage = remoteShelf.pageIndex
                remoteLastReadAt = remoteShelf.lastReadAt
            }
        } else if (remoteShelf != null) {
            remoteCh = remoteShelf.chapterIndex
            remoteChName = remoteShelf.chapterName
            remotePage = remoteShelf.pageIndex
            remoteLastReadAt = remoteShelf.lastReadAt
        } else if (remoteRec != null) {
            remoteCh = remoteRec.chapterIndex
            remoteChName = remoteRec.chapterName
            remotePage = remoteRec.pageIndex
            remoteLastReadAt = remoteRec.lastReadAt
        }

        if (remoteProg != null) {
            if (remoteShelf == null && remoteRec == null) {
                remoteCh = remoteProg.chapterIndex
                remotePage = remoteProg.page
                remoteLastReadAt = remoteData.exportedAt
            } else if (remoteProg.chapterIndex == remoteCh && remotePage == 0 && remoteProg.page > 0) {
                remotePage = remoteProg.page
            }
        }

        if (remoteCh == currentChapterIndex && remotePage == currentPageIndex) return null

        val localShelf = localData.novels.firstOrNull { it.book.url == bookUrl && it.book.sourceId == sourceId }
            ?: localData.novels.firstOrNull { it.book.url == bookUrl }
        val localRec = localData.readingRecords.firstOrNull { it.book.url == bookUrl && it.book.sourceId == sourceId }
            ?: localData.readingRecords.firstOrNull { it.book.url == bookUrl }
        val localLastReadAt = maxOf(localShelf?.lastReadAt ?: 0L, localRec?.lastReadAt ?: 0L)

        val remoteFurther = remoteCh > currentChapterIndex ||
            (remoteCh == currentChapterIndex && remotePage > currentPageIndex)
        val isNewer = when {
            remoteLastReadAt > 0L && localLastReadAt > 0L ->
                remoteLastReadAt > localLastReadAt + 1_000L ||
                    (kotlin.math.abs(remoteLastReadAt - localLastReadAt) <= 1_000L && remoteFurther)
            remoteLastReadAt > 0L && localLastReadAt == 0L -> remoteCh > 0 || remotePage > 0
            else -> remoteFurther
        }
        if (!isNewer) return null

        return RemoteBookProgressHint(
            chapterIndex = remoteCh.coerceAtLeast(0),
            chapterName = remoteChName,
            pageIndex = remotePage.coerceAtLeast(0),
            remoteLastReadAt = remoteLastReadAt,
            remoteDevice = remoteDevice,
            remoteEtag = remoteEtag,
            remoteData = remoteData,
        )
    }

    /** 打开书籍时检查云端是否有更新阅读进度（参考静读天下专业版开书同步逻辑） */
    suspend fun checkBookRemoteProgress(
        ctx: Context,
        store: Store,
        book: Book,
        currentChapterIndex: Int,
        currentPageIndex: Int,
    ): RemoteBookProgressHint? = syncMutex.withLock {
        val cfg = store.cloudSyncConfig()
        if (!cfg.autoSync || !cfg.syncOnOpenBook || !cfg.isConfigured) return@withLock null
        if (!canAutoSyncNetwork(ctx, cfg)) return@withLock null
        return@withLock try {
            val pull = pullRaw(cfg, ifNoneMatch = cfg.lastRemoteEtag)
            if (pull.notModified || pull.notFound || pull.payload == null) return@withLock null
            val remoteData = ShijuanBackup.parseFromBytes(pull.payload)
            val localData = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
            findNewerRemoteProgress(
                localData = localData,
                remoteData = remoteData,
                bookUrl = book.url,
                sourceId = book.sourceId,
                currentChapterIndex = currentChapterIndex,
                currentPageIndex = currentPageIndex,
                remoteDevice = decodeDeviceName(pull.deviceName),
                remoteEtag = pull.etag,
            )
        } catch (e: Exception) {
            DevLog.d("CloudSync", "开书检查云端进度失败: ${e.message}")
            null
        }
    }

    /** 将开书检查获取的云端最新进度与划线合并写入本地 */
    suspend fun applyRemoteBookProgress(store: Store, hint: RemoteBookProgressHint) = syncMutex.withLock {
        val cfg = store.cloudSyncConfig()
        val local = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
        val merged = ShijuanBackup.mergeBackupData(
            local = local,
            remote = hint.remoteData,
            includeNewShelfBooks = cfg.syncShelfBooks,
            localLastSyncAt = cfg.lastSyncAt,
            localDeviceId = store.syncDeviceId(),
        )
        ShijuanBackup.applyBackup(store, merged, overwrite = true, includeHighlights = cfg.syncHighlights)
        val updatedLocal = ShijuanBackup.snapshotFromStore(store, includeHighlights = cfg.syncHighlights)
        val summary = "已同步阅读进度：${updatedLocal.novels.size} 本小说，${updatedLocal.comics.size} 部漫画"
        store.saveCloudSyncConfig(
            cfg.copy(
                lastSyncAt = System.currentTimeMillis(),
                lastSyncOk = true,
                lastSyncSummary = summary,
                lastPayloadHash = ShijuanBackup.contentFingerprint(updatedLocal),
                lastRemoteEtag = hint.remoteEtag.ifBlank { cfg.lastRemoteEtag },
                lastRemoteDevice = hint.remoteDevice.ifBlank { cfg.lastRemoteDevice },
            )
        )
    }

    /** 启动应用时自动检查云端更新（参考静读天下专业版启动同步逻辑） */
    fun autoSyncOnLaunch(ctx: Context, store: Store, onMerged: ((String) -> Unit)? = null) {
        val cfg = store.cloudSyncConfig()
        if (!cfg.autoSync || !cfg.syncOnLaunch || !cfg.isConfigured) return
        if (!canAutoSyncNetwork(ctx, cfg)) return
        val now = System.currentTimeMillis()
        if (now - lastAutoLaunchMs < AUTO_LAUNCH_COOLDOWN_MS) return
        lastAutoLaunchMs = now
        val appCtx = ctx.applicationContext
        bgScope.launch {
            val outcome = syncNow(appCtx, store, skipIfUnchanged = true)
            if (outcome.ok && outcome.changedLocal) {
                onMerged?.invoke(outcome.summary)
            }
        }
    }

    /** 退出阅读器或应用切后台时防抖自动上传（参考静读天下专业版退书/切后台上传逻辑） */
    fun autoSyncOnPause(ctx: Context, store: Store, forceAfterReader: Boolean = false) {
        val cfg = store.cloudSyncConfig()
        if (!cfg.autoSync || !cfg.syncOnExitReader || !cfg.isConfigured) return
        if (!canAutoSyncNetwork(ctx, cfg)) return
        val now = System.currentTimeMillis()
        val cooldown = if (forceAfterReader) READER_EXIT_COOLDOWN_MS else AUTO_PUSH_COOLDOWN_MS
        if (now - lastAutoPushMs < cooldown) return
        lastAutoPushMs = now
        val appCtx = ctx.applicationContext
        bgScope.launch {
            syncNow(appCtx, store, skipIfUnchanged = true)
        }
    }
}
