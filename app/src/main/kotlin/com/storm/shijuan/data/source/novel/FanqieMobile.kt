package com.storm.shijuan.data.source.novel

import android.content.Context
import android.content.SharedPreferences
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import com.storm.shijuan.data.core.DevLog
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.Content
import com.storm.shijuan.data.network.Net

/**
 * 番茄小说移动端网关客户端（从 fanqie_app.py 移植）。
 *
 * 网页版从第 ~101 章起只给「扫码下载 APP」门页 / 截断试读，而 App 网关对免费书整本放行，
 * 正文是 AES-CBC 加密的 XHTML，解密后为干净明文（无字体混淆）。
 *
 * 链路：
 *   1) device_register（tt_encrypt 包体，不签名）→ device_id / install_id
 *   2) registerkey（签名头）→ 每设备一份正文 AES 密钥
 *   3) GET /reading/reader/full/v（签名头）→ 加密正文
 *   4) base64 → IV(16) + AES-128-CBC → 可选 gzip → XHTML → 纯文本
 */
internal object FanqieMobile {

    private const val PKG = "com.dragon.read"
    private const val VERSION_NAME = "6.1.7.32"
    private const val VERSION_CODE = "61732"
    private const val AID = "1967"
    private const val APP_NAME = "novelapp"
    private const val API_HOST = "api5-normal-sinfonlinea.fqnovel.com"
    private const val API_HOST_B = "api5-normal-sinfonlineb.fqnovel.com"
    private const val READING_HOST = "reading.snssdk.com"
    private const val REGISTER_PATH = "/reading/crypt/registerkey"
    private const val FULL_PATH = "/reading/reader/full/v"
    private const val SEARCH_TAB_PATH = "/reading/bookapi/search/tab/v"
    private const val REGISTER_HOST = "https://log5-applog-lq.fqnovel.com"
    private const val REGISTER_URL_PATH = "/service/2/device_register/"

    private val REGISTER_KEY = hexToBytes("ac25c67ddd8f38c1b37a2348828e222e")

    private const val BRAND = "Xiaomi"
    private const val MODEL = "23127PN0CC"
    private const val OS_VERSION = "14"
    private const val OS_API = 34
    private const val BUILD = "UKQ1.230804.001"
    private const val RESOLUTION = "1200*2670"
    private const val DPI = 460
    private const val CHANNEL = "xiaomi_1967_64"

    private val REG_HEADER_KEYS = listOf(
        "display_name", "update_version_code", "manifest_version_code", "app_version_minor",
        "aid", "channel", "package", "app_version", "version_code", "os", "os_version", "os_api",
        "device_model", "device_brand", "device_manufacturer", "cpu_abi", "language", "timezone",
        "access", "region", "tz_name", "tz_offset", "cdid", "openudid", "clientudid", "ipv6_list",
        "sim_serial_number", "oaid", "oaid_may_support", "req_id", "device_platform", "guest_mode",
        "is_system_app", "sdk_flavor", "device_id", "install_id",
    )

    private const val PREFS_NAME = "fanqie_mobile"
    private const val PREFS_KEY = "devices"

    private const val BASE_COOLDOWN_SEC = 30L
    private const val MAX_COOLDOWN_SEC = 1800L
    private const val MAX_FAILS = 4
    private const val MAX_SPAWN_TOTAL = 24
    private const val MAX_ATTEMPTS = 8

    private const val NO_PERMISSION_CODE = "101009"

    private val USER_AGENT =
        "$PKG/$VERSION_CODE (Linux; U; Android $OS_VERSION; zh_CN; $MODEL; Build/$BUILD; " +
            "Cronet/TTNetVersion:8d40f833 2026-03-03 QuicVersion:21ac1950 2025-11-18)"

    /** 仅保护内存设备池与 SharedPreferences 读写，绝不跨网络 I/O 持有 */
    private val lock = Any()
    /** 串行化匿名设备注册，避免并发预读同时触发多台重复注册 */
    private val registerLock = Any()

    @Volatile
    private var prefs: SharedPreferences? = null
    private var devices: MutableList<Device>? = null
    private var spawned = 0

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** 释放/重置外部依赖（测试用） */
    internal fun resetForTest() {
        synchronized(lock) {
            devices = null
            spawned = 0
        }
    }

    class ApiException(val apiCode: String, message: String) : Exception(message)

    // ------------------------------------------------------------------
    //  设备模型与持久化
    // ------------------------------------------------------------------

    private data class Identity(
        val cdid: String,
        val openudid: String,
        val clientudid: String,
        val oaid: String,
        val reqId: String,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("cdid", cdid)
            put("openudid", openudid)
            put("clientudid", clientudid)
            put("oaid", oaid)
            put("reqId", reqId)
        }

        companion object {
            fun fromJson(o: JSONObject) = Identity(
                cdid = o.str("cdid"),
                openudid = o.str("openudid"),
                clientudid = o.str("clientudid"),
                oaid = o.str("oaid"),
                reqId = o.str("reqId"),
            )
        }
    }

    private fun newIdentity(): Identity = Identity(
        cdid = UUID.randomUUID().toString(),
        openudid = UUID.randomUUID().toString().replace("-", "").take(16),
        clientudid = UUID.randomUUID().toString(),
        oaid = UUID.randomUUID().toString(),
        reqId = UUID.randomUUID().toString(),
    )

    private class Device(val data: JSONObject) {
        val deviceId: String = data.str("device_id")
        val installId: String = data.str("install_id")
        val identity: Identity = Identity.fromJson(data.optJSONObject("identity") ?: JSONObject())
        val createdAt: Long = data.optLong("created_at", 0L)
        val cookieHeader: String = "store-region=; store-region-src=; install_id=$installId; ttreq="
        val basePairs: List<Pair<String, String>> = listOf(
            "iid" to installId,
            "device_id" to deviceId,
            "ac" to "wifi",
            "channel" to CHANNEL,
            "aid" to AID,
            "app_name" to APP_NAME,
            "cdid" to identity.cdid,
            "version_code" to VERSION_CODE,
            "version_name" to VERSION_NAME,
            "device_platform" to "android",
            "os" to "android",
            "ssmix" to "a",
            "device_type" to MODEL,
            "device_brand" to BRAND,
            "language" to "zh",
            "os_api" to OS_API.toString(),
            "os_version" to OS_VERSION,
            "manifest_version_code" to VERSION_CODE,
            "resolution" to RESOLUTION,
            "dpi" to DPI.toString(),
            "update_version_code" to VERSION_CODE,
            "host_abi" to "arm64-v8a",
            "dragon_device_type" to "phone",
            "pv_player" to VERSION_CODE,
            "compliance_status" to "0",
            "need_personal_recommend" to "1",
            "player_so_load" to "1",
            "is_android_pad_screen" to "0",
            "openudid" to identity.openudid,
        )

        var fails: Int = data.optInt("fails", 0)
        var retired: Boolean = data.optBoolean("retired", false)
        var cooldownUntil: Long = data.optLong("cooldown_until", 0L)

        @Volatile
        var keyHex: String = data.str("key_hex")
        @Volatile
        var keyVer: Int = data.optInt("keyver", 0)

        /** 将内存字段同步回 JSONObject（仅在 lock 内调用） */
        fun syncToJson() {
            data.put("fails", fails)
            data.put("retired", retired)
            data.put("cooldown_until", cooldownUntil)
            data.put("key_hex", keyHex)
            data.put("keyver", keyVer)
        }
    }

    private fun ensureLoadedLocked(): MutableList<Device> {
        devices?.let { return it }
        val list = ArrayList<Device>()
        val raw = runCatching { prefs?.getString(PREFS_KEY, null) }.getOrNull()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.str("device_id").isNotBlank() && o.str("install_id").isNotBlank()) {
                        val d = Device(o)
                        if (!d.retired) list.add(d)
                    }
                }
            }
        }
        devices = list
        return list
    }

    private fun saveLocked() {
        val list = devices ?: return
        // 清理已弃用设备，避免 SharedPreferences 无限膨胀
        list.removeAll { it.retired }
        val p = prefs ?: return
        val arr = JSONArray()
        for (d in list) {
            d.syncToJson()
            arr.put(d.data)
        }
        runCatching { p.edit().putString(PREFS_KEY, arr.toString()).apply() }
    }

    private fun acquire(exclude: Set<String>): Device? = synchronized(lock) {
        val list = ensureLoadedLocked()
        val nowSec = System.currentTimeMillis() / 1000L
        var best: Device? = null
        for (d in list) {
            if (d.retired || d.cooldownUntil > nowSec || d.deviceId in exclude) continue
            if (best == null || d.fails < best.fails ||
                (d.fails == best.fails && d.createdAt < best.createdAt)
            ) {
                best = d
            }
        }
        best
    }

    private fun markOk(dev: Device) = synchronized(lock) {
        if (dev.fails == 0 && dev.cooldownUntil == 0L) return@synchronized
        dev.fails = maxOf(0, dev.fails - 1)
        dev.cooldownUntil = 0L
        saveLocked()
    }

    private fun markFail(dev: Device, reason: String, soft: Boolean) = synchronized(lock) {
        if (!soft) {
            dev.fails = dev.fails + 1
            if (dev.fails >= MAX_FAILS) {
                dev.retired = true
                DevLog.d("Fanqie", "移动端设备 ${dev.deviceId.takeLast(6)} 累计失败 ${dev.fails} 次，已弃用（$reason）")
                saveLocked()
                return@synchronized
            }
        } else {
            dev.fails = minOf(dev.fails + 1, MAX_FAILS - 1)
        }
        val cd = minOf(BASE_COOLDOWN_SEC shl (dev.fails - 1).coerceAtLeast(0), MAX_COOLDOWN_SEC)
        dev.cooldownUntil = System.currentTimeMillis() / 1000L + cd
        DevLog.d("Fanqie", "移动端设备 ${dev.deviceId.takeLast(6)} 冷却 ${cd}s（$reason）")
        saveLocked()
    }

    private fun updateDeviceKey(dev: Device, keyHex: String, keyVer: Int) = synchronized(lock) {
        dev.keyHex = keyHex
        dev.keyVer = keyVer
        saveLocked()
    }

    // ------------------------------------------------------------------
    //  HTTP
    // ------------------------------------------------------------------

    @Volatile
    private var client: OkHttpClient? = null
    @Volatile
    private var clientProxy: Net.ProxyCfg? = null
    @Volatile
    private var clientOfficialProxy: Boolean = false

    private fun httpClient(): OkHttpClient {
        val cfg = Net.proxy()
        val official = Net.isOfficialProxyActive()
        val cur = client
        if (cur != null && clientProxy == cfg && clientOfficialProxy == official) return cur
        synchronized(this) {
            val cur2 = client
            if (cur2 != null && clientProxy == cfg && clientOfficialProxy == official) return cur2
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
            clientOfficialProxy = official
            return built
        }
    }

    private fun userAgent(): String = USER_AGENT

    private fun regUserAgent(): String = USER_AGENT

    private fun devicePairs(dev: Device): List<Pair<String, String>> = dev.basePairs

    private fun cookie(dev: Device): String = dev.cookieHeader

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private fun send(
        path: String,
        pairs: List<Pair<String, String>>,
        dev: Device,
        body: ByteArray?,
        host: String,
        tag: Any?,
        contentType: MediaType? = null,
    ): Pair<Int, String> {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("FanqieMobile cancelled")
        val nowMs = System.currentTimeMillis()
        val signed = FanqieSign.signRequest(path, pairs, nowMs, dev.deviceId, VERSION_NAME, body)
        val url = host + path + "?" + signed.query
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent())
            .header("x-ss-dp", AID)
            .header("lc", "101")
            .header("Cookie", cookie(dev))
        for ((k, v) in signed.headers) {
            if (v.isNotEmpty()) b.header(k, v)
        }
        b.header("x-reading-request", "$nowMs-${(nowMs * 997L) % 2147483647L}")
        if (body != null) b.post(body.toRequestBody(contentType)) else b.get()
        val call = httpClient().newCall(b.build())
        if (tag != null) runCatching { Net.registerCall(tag, call) }
        try {
            call.execute().use { resp ->
                return resp.code to (resp.body?.string() ?: "")
            }
        } catch (e: java.io.IOException) {
            if (call.isCanceled() || Thread.currentThread().isInterrupted) {
                throw InterruptedException("FanqieMobile request canceled")
            }
            throw e
        } finally {
            if (tag != null) runCatching { Net.unregisterCall(tag, call) }
        }
    }

    // ------------------------------------------------------------------
    //  设备注册
    // ------------------------------------------------------------------

    private fun jsonQuote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun buildRegisterBody(p: Identity, nowMs: Long): ByteArray {
        val oaidJson = "{\"req_id\":" + jsonQuote(p.oaid) +
            ",\"hw_id_version_code\":\"0\",\"take_ms\":\"6\",\"is_track_limited\":\"false\"," +
            "\"query_times\":\"1\",\"id\":" + jsonQuote(p.oaid) +
            ",\"time\":" + jsonQuote((nowMs - 200).toString()) + "}"
        val fields = LinkedHashMap<String, String>(48)
        fields["display_name"] = jsonQuote("番茄免费小说")
        fields["update_version_code"] = "61732"
        fields["manifest_version_code"] = "61732"
        fields["app_version_minor"] = jsonQuote(VERSION_NAME)
        fields["aid"] = "1967"
        fields["channel"] = jsonQuote(CHANNEL)
        fields["package"] = jsonQuote(PKG)
        fields["app_version"] = jsonQuote(VERSION_NAME)
        fields["version_code"] = "61732"
        fields["os"] = jsonQuote("Android")
        fields["os_version"] = jsonQuote(OS_VERSION)
        fields["os_api"] = OS_API.toString()
        fields["device_model"] = jsonQuote(MODEL)
        fields["device_brand"] = jsonQuote(BRAND)
        fields["device_manufacturer"] = jsonQuote(BRAND)
        fields["cpu_abi"] = jsonQuote("arm64-v8a")
        fields["language"] = jsonQuote("zh")
        fields["timezone"] = "8"
        fields["access"] = jsonQuote("wifi")
        fields["region"] = jsonQuote("CN")
        fields["tz_name"] = jsonQuote("Asia/Shanghai")
        fields["tz_offset"] = "28800"
        fields["cdid"] = jsonQuote(p.cdid)
        fields["openudid"] = jsonQuote(p.openudid)
        fields["clientudid"] = jsonQuote(p.clientudid)
        fields["ipv6_list"] = "[]"
        fields["sim_serial_number"] = "[]"
        fields["oaid"] = oaidJson
        fields["oaid_may_support"] = "true"
        fields["req_id"] = jsonQuote(p.reqId)
        fields["device_platform"] = jsonQuote("android")
        fields["guest_mode"] = "0"
        fields["is_system_app"] = "0"
        fields["sdk_flavor"] = jsonQuote("china")
        fields["device_id"] = jsonQuote("0")
        fields["install_id"] = jsonQuote("0")

        val header = StringBuilder(1024)
        for ((idx, k) in REG_HEADER_KEYS.withIndex()) {
            if (idx > 0) header.append(',')
            header.append(jsonQuote(k)).append(':').append(fields[k] ?: "null")
        }
        val plain = "{\"magic_tag\":\"ss_app_log\",\"header\":{$header},\"_gen_time\":$nowMs}"
        val gzOut = ByteArrayOutputStream(512)
        GZIPOutputStream(gzOut).use { it.write(plain.toByteArray(Charsets.UTF_8)) }
        return FanqieSign.ttEncrypt(gzOut.toByteArray())
    }

    private fun acquireOrRegister(exclude: Set<String>, tag: Any?): Device? {
        acquire(exclude)?.let { return it }
        synchronized(registerLock) {
            acquire(exclude)?.let { return it }
            return registerDevice(tag)
        }
    }

    private fun registerDevice(tag: Any?): Device? {
        val allowed = synchronized(lock) {
            if (spawned >= MAX_SPAWN_TOTAL) false
            else {
                spawned++
                true
            }
        }
        if (!allowed) return null

        for (attempt in 0 until 2) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("FanqieMobile registerDevice cancelled")
            }
            val ident = newIdentity()
            val nowMs = System.currentTimeMillis()
            val body: ByteArray
            try {
                body = buildRegisterBody(ident, nowMs)
            } catch (e: Exception) {
                DevLog.e("Fanqie", "构建注册包体失败: ${e.message}", e)
                return null
            }
            val url = "$REGISTER_HOST$REGISTER_URL_PATH?req_id=${ident.reqId}&tt_data=a"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", regUserAgent())
                .header("Content-Type", "application/octet-stream;tt-data=a")
                .header("log-encode-type", "gzip")
                .header("sdk-version", "2")
                .header("passport-sdk-version", "5051452")
                .header("x-vc-bdturing-sdk-version", "4.0.3.cn")
                .header("x-ss-dp", AID)
                .header("X-SS-STUB", FanqieSign.md5(body).toHexUpper())
                .post(body.toRequestBody(null))
                .build()
            val call = httpClient().newCall(req)
            if (tag != null) runCatching { Net.registerCall(tag, call) }
            val raw = try {
                call.execute().use { r -> if (r.code == 200) (r.body?.string() ?: "") else "" }
            } catch (e: java.io.IOException) {
                if (call.isCanceled() || Thread.currentThread().isInterrupted) {
                    throw InterruptedException("FanqieMobile registerDevice canceled")
                }
                DevLog.d("Fanqie", "设备注册请求异常: ${e.message}")
                ""
            } catch (e: Exception) {
                if (e is InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
                DevLog.d("Fanqie", "设备注册请求异常: ${e.message}")
                ""
            } finally {
                if (tag != null) runCatching { Net.unregisterCall(tag, call) }
            }
            if (raw.isNotEmpty()) {
                val j = runCatching { JSONObject(raw) }.getOrNull()
                val did = j?.let { it.str("device_id_str").ifBlank { it.str("device_id") } }.orEmpty()
                val iid = j?.let { it.str("install_id_str").ifBlank { it.str("install_id") } }.orEmpty()
                if (did.isNotBlank() && did != "0" && iid.isNotBlank() && iid != "0") {
                    val d = Device(JSONObject().apply {
                        put("identity", ident.toJson())
                        put("device_id", did)
                        put("install_id", iid)
                        put("fails", 0)
                        put("cooldown_until", 0L)
                        put("retired", false)
                        put("created_at", System.currentTimeMillis())
                        put("key_hex", "")
                        put("keyver", 0)
                    })
                    val poolSize = synchronized(lock) {
                        val list = ensureLoadedLocked()
                        list.add(d)
                        saveLocked()
                        list.size
                    }
                    DevLog.d("Fanqie", "移动端设备已注册 ${did.takeLast(6)}（池 $poolSize 台）")
                    return d
                }
            }
            if (attempt == 0) {
                Thread.sleep(800L)
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    //  接口
    // ------------------------------------------------------------------

    private fun registerKey(dev: Device, keyVersion: Int, tag: Any?): String = synchronized(dev) {
        if (keyVersion == 0 && dev.keyHex.isNotEmpty()) return dev.keyHex
        if (keyVersion > 0 && dev.keyHex.isNotEmpty() && dev.keyVer == keyVersion) return dev.keyHex
        val plain = le8(dev.deviceId) + ByteArray(8)
        val iv = UUID.randomUUID().toString().replace("-", "").take(16).toByteArray(Charsets.US_ASCII)
        val ct = FanqieSign.cbcEncrypt(plain, REGISTER_KEY, iv)
        val content = FanqieSign.b64Encode(iv + ct)
        val body = "{\"content\":\"$content\",\"keyver\":$keyVersion}".toByteArray(Charsets.UTF_8)
        val (status, raw) = send(REGISTER_PATH, devicePairs(dev), dev, body, "https://$READING_HOST", tag)
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: error("registerkey 非 JSON：status=$status body=${raw.take(200)}")
        val code = j.opt("code")
        if (code != null && code != JSONObject.NULL && code.toString() != "0") {
            error("registerkey 失败：code=$code message=${j.str("message").ifBlank { j.str("msg") }}")
        }
        val data = j.optJSONObject("data") ?: JSONObject()
        val key = data.str("key")
        if (key.isEmpty()) error("registerkey 未返回 key")
        val rawKey = FanqieSign.b64Decode(key)
        require(rawKey.size > 16) { "registerkey 密钥长度异常" }
        val plainKey = FanqieSign.cbcDecrypt(
            rawKey.copyOfRange(16, rawKey.size), REGISTER_KEY, rawKey.copyOfRange(0, 16), unpad = true,
        )
        val keyHex = plainKey.toHex()
        updateDeviceKey(dev, keyHex, data.optInt("keyver", keyVersion))
        return keyHex
    }

    private fun getKey(dev: Device, tag: Any?): String {
        val cached = dev.keyHex
        if (cached.isNotEmpty()) return cached
        return registerKey(dev, 0, tag)
    }

    private fun findContent(obj: Any?): JSONObject? {
        when (obj) {
            is JSONObject -> {
                val c = obj.opt("content")
                if (c is String && c.isNotEmpty()) return obj
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    findContent(obj.opt(k))?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    findContent(obj.opt(i))?.let { return it }
                }
            }
        }
        return null
    }

    private fun requestChapter(dev: Device, itemId: String, tag: Any?): JSONObject {
        val pairs = devicePairs(dev) + listOf("book_id" to "0", "item_id" to itemId)
        val (status, raw) = send(FULL_PATH, pairs, dev, null, "https://$API_HOST", tag)
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: throw ApiException("empty", "正文返回空包/非 JSON (status=$status)")
        val code = j.opt("code")
        if (code != null && code != JSONObject.NULL && code.toString() != "0") {
            throw ApiException(
                code.toString(),
                "正文请求失败：${j.str("message").ifBlank { j.str("msg") }} (code=$code)",
            )
        }
        return findContent(j.opt("data"))
            ?: throw ApiException("empty", "正文响应里找不到 content 字段")
    }

    /** 解密单章：base64 → IV(16)+AES-CBC → 可选 gzip → XHTML 字符串 */
    fun decryptChapter(contentB64: String, keyHex: String, compressStatus: Int = 0): String {
        val raw = FanqieSign.b64Decode(contentB64)
        require(raw.size > 16) { "密文过短：${raw.size} 字节" }
        val iv = raw.copyOfRange(0, 16)
        val ct = raw.copyOfRange(16, raw.size)
        val key = hexToBytes(keyHex)
        val plain0 = FanqieSign.cbcDecrypt(ct, key, iv, unpad = true)
        var plain = plain0
        if (compressStatus == 1 || (plain0.size >= 2 && plain0[0] == 0x1f.toByte() && plain0[1] == 0x8b.toByte())) {
            runCatching {
                GZIPInputStream(ByteArrayInputStream(plain0)).use { it.readBytes() }
            }.getOrNull()?.let { plain = it }
        }
        return String(plain, Charsets.UTF_8)
    }

    private fun le8(decimal: String): ByteArray {
        val out = ByteArray(8)
        val mag = runCatching { BigInteger(decimal).toByteArray() }.getOrNull() ?: return out
        val n = minOf(8, mag.size)
        for (i in 0 until n) out[i] = mag[mag.size - 1 - i]
        return out
    }

    /** 移动端 XHTML 的正文段落前带一个 <h1> 标题，去掉它避免和 Content.title 重复。 */
    internal fun stripLeadingTitle(text: String, title: String): String {
        val firstLine = text.lineSequence().firstOrNull()?.trim().orEmpty()
        if (title.isNotBlank() && firstLine.replace(" ", "") == title.trim().replace(" ", "")) {
            return text.substringAfter('\n', "").trimStart()
        }
        return text
    }

    /**
     * 用移动端网关取一章正文。
     *
     * @throws ApiException code=101009 表示付费/VIP 章节（匿名设备确定拿不到）
     * @throws Exception 其他可重试/设备问题
     */
    fun fetchChapter(itemId: String, fallbackTitle: String, tag: Any? = null): Content {
        val tried = HashSet<String>()
        var lastErr: Exception? = null
        var attempts = 0
        while (attempts < MAX_ATTEMPTS) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("FanqieMobile fetchChapter cancelled")
            }
            attempts++
            val dev = acquireOrRegister(tried, tag)
                ?: throw lastErr ?: ApiException("no_device", "番茄移动端设备注册失败（可能被限流）")
            tried.add(dev.deviceId)
            try {
                var keyHex = getKey(dev, tag)
                var node = requestChapter(dev, itemId, tag)
                if (node.str("crypt_status") == "2") {
                    keyHex = registerKey(dev, node.optInt("key_version", 0), tag)
                    node = requestChapter(dev, itemId, tag)
                }
                val markup = decryptChapter(
                    node.str("content"), keyHex, node.optInt("compress_status", 0),
                )
                val title = node.str("title").ifBlank { fallbackTitle }
                val text = stripLeadingTitle(Fanqie.htmlToText(markup).trim(), title)
                markOk(dev)
                return Content(title, text, markup)
            } catch (e: ApiException) {
                lastErr = e
                if (e.apiCode == NO_PERMISSION_CODE) throw e
                if (e.apiCode == "empty") {
                    markFail(dev, "空包/限流", soft = true)
                } else {
                    markFail(dev, "code=${e.apiCode} ${e.message.orEmpty().take(30)}", soft = false)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: Exception) {
                lastErr = e
                // 密钥协商失败 / 网络异常：设备冷却，换设备
                markFail(dev, "${e.javaClass.simpleName} ${e.message.orEmpty().take(30)}", soft = e !is IllegalStateException)
            }
        }
        throw lastErr ?: ApiException("exhausted", "番茄移动端取正文失败")
    }

    private fun requestSearch(dev: Device, query: String, limit: Int, tag: Any?): String {
        val pairs = devicePairs(dev) + listOf(
            "query" to query,
            "tab_type" to "3",
            "passback" to "0",
            "offset" to "0",
            "count" to limit.coerceIn(1, 30).toString(),
            "query_type" to "0",
        )
        val (status, raw) = send(SEARCH_TAB_PATH, pairs, dev, null, "https://$API_HOST", tag)
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: throw ApiException("empty", "搜索返回空包/非 JSON (status=$status)")
        val code = j.opt("code")
        if (code != null && code != JSONObject.NULL && code.toString() != "0") {
            throw ApiException(
                code.toString(),
                "搜索请求失败：${j.str("message").ifBlank { j.str("msg") }} (code=$code)",
            )
        }
        return raw
    }

    private fun toBook(o: JSONObject): Book? {
        val bookId = o.str("book_id").ifBlank { o.str("bookId") }.trim()
        val name = o.str("book_name").ifBlank { o.str("bookName") }.trim()
        if (bookId.isBlank() || name.isBlank() || !bookId.all { it.isDigit() }) return null
        val author = o.str("author").ifBlank { o.str("author_name") }.trim()
        val intro = o.str("abstract").ifBlank { o.str("book_abstract").ifBlank { o.str("bookAbstract") } }.trim()
        val kind = o.str("category").ifBlank { o.str("sub_info") }.trim()
        val latest = o.str("last_chapter_title").ifBlank { o.str("lastChapterTitle") }.trim()
        val words = o.str("word_number").toLongOrNull() ?: o.optLong("word_number", 0L)
        val wordCount = when {
            words >= 10_000L -> "${words / 10_000L}万字"
            words > 0L -> "${words}字"
            else -> ""
        }
        var cover = o.str("thumb_url")
            .ifBlank { o.str("thumbUrl") }
            .ifBlank { o.str("expand_thumb_url") }
            .ifBlank { o.str("audio_thumb_uri") }
            .trim()
        if (cover.startsWith("http://")) cover = "https://" + cover.removePrefix("http://")
        return Book(
            name = name,
            author = author,
            cover = cover,
            intro = intro,
            latest = latest,
            url = "https://fanqienovel.com/page/$bookId",
            sourceId = Fanqie.ID,
            sourceName = Fanqie.source.name,
            kind = kind,
            wordCount = wordCount,
        )
    }

    private fun collectBooksFromNode(node: Any?, out: MutableList<Book>, seen: MutableSet<String>, limit: Int) {
        if (out.size >= limit || node == null || node == JSONObject.NULL) return
        when (node) {
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) return
                    collectBooksFromNode(node.opt(i), out, seen, limit)
                }
            }
            is JSONObject -> {
                val bid = node.str("book_id").ifBlank { node.str("bookId") }.trim()
                val bname = node.str("book_name").ifBlank { node.str("bookName") }.trim()
                if (bid.isNotBlank() && bname.isNotBlank() && bid.all { it.isDigit() }) {
                    if (seen.add(bid)) {
                        toBook(node)?.let { out.add(it) }
                    }
                    return
                }
                val preferredKeys = listOf("book_data", "search_book_data_list", "book_data_list", "cell_data", "data", "books", "list")
                for (k in preferredKeys) {
                    if (out.size >= limit) return
                    if (node.has(k)) {
                        collectBooksFromNode(node.opt(k), out, seen, limit)
                    }
                }
            }
        }
    }

    /** 解析番茄移动端搜索接口 JSON 响应 */
    internal fun parseSearchResponse(raw: String, limit: Int = 15): List<Book> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Book>(limit.coerceAtLeast(1))
        val seen = HashSet<String>()
        val tabs = root.optJSONArray("search_tabs")
            ?: root.optJSONObject("data")?.optJSONArray("search_tabs")
        if (tabs != null && tabs.length() > 0) {
            // 优先从 tab_type == 3（书城/小说）中提取
            var foundNovelTab = false
            for (i in 0 until tabs.length()) {
                val tab = tabs.optJSONObject(i) ?: continue
                if (tab.optInt("tab_type", -1) == 3) {
                    foundNovelTab = true
                    collectBooksFromNode(tab.opt("data"), out, seen, limit)
                }
            }
            if (!foundNovelTab && out.isEmpty()) {
                collectBooksFromNode(tabs, out, seen, limit)
            }
        }
        if (out.isEmpty()) {
            collectBooksFromNode(root, out, seen, limit)
        }
        return out
    }

    /**
     * 通过番茄移动端签名接口搜索书籍（纯 HTTP，不依赖 Android WebView）。
     */
    fun search(query: String, limit: Int = 15, tag: Any? = null): List<Book> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val tried = HashSet<String>()
        var lastErr: Exception? = null
        val maxSearchAttempts = 3
        var attempts = 0
        while (attempts < maxSearchAttempts) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("FanqieMobile search cancelled")
            }
            attempts++
            val dev = acquireOrRegister(tried, tag)
                ?: throw lastErr ?: ApiException("no_device", "番茄移动端设备注册失败（可能被限流）")
            tried.add(dev.deviceId)
            try {
                val raw = requestSearch(dev, q, limit, tag)
                val books = parseSearchResponse(raw, limit)
                markOk(dev)
                return books
            } catch (e: ApiException) {
                lastErr = e
                if (e.apiCode == "empty") {
                    markFail(dev, "搜索空包/限流", soft = true)
                } else {
                    markFail(dev, "搜索失败 code=${e.apiCode} ${e.message.orEmpty().take(30)}", soft = false)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: Exception) {
                lastErr = e
                markFail(dev, "搜索异常 ${e.javaClass.simpleName}: ${e.message.orEmpty().take(30)}", soft = true)
            }
        }
        throw lastErr ?: ApiException("exhausted", "番茄移动端搜索失败")
    }

    // ------------------------------------------------------------------
    //  评论（书评 / 章节评论 / 楼中楼）
    // ------------------------------------------------------------------

    private fun parseCommentJson(status: Int, raw: String): JSONObject {
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: throw ApiException("empty", "番茄评论返回空/非 JSON (status=$status)")
        val code = j.opt("code")
        if (code != null && code != JSONObject.NULL && code.toString() != "0") {
            throw ApiException(code.toString(), j.str("message").ifBlank { j.str("msg") })
        }
        return j.optJSONObject("data") ?: JSONObject()
    }

    /** 书评列表：返回 data = { comment[], comment_cnt, has_more, next_offset } */
    fun fetchBookComments(
        bookId: String,
        offset: Int = 0,
        count: Int = 20,
        tag: Any? = null,
    ): JSONObject {
        val dev = acquireOrRegister(emptySet(), tag)
            ?: throw ApiException("no_device", "番茄设备注册失败")
        val pairs = devicePairs(dev) + listOf(
            "book_id" to bookId,
            "aid" to AID,
            "offset" to offset.coerceAtLeast(0).toString(),
            "count" to count.coerceIn(1, 50).toString(),
        )
        val (status, raw) = send(
            "/reading/ugc/novel_comment/book/v2/",
            pairs,
            dev,
            null,
            "https://$API_HOST",
            tag,
        )
        val data = parseCommentJson(status, raw)
        markOk(dev)
        return data
    }

    /** 章节评论：返回结构同书评列表 */
    fun fetchItemComments(
        bookId: String,
        itemId: String,
        offset: Int = 0,
        count: Int = 20,
        tag: Any? = null,
    ): JSONObject {
        val dev = acquireOrRegister(emptySet(), tag)
            ?: throw ApiException("no_device", "番茄设备注册失败")
        val pairs = devicePairs(dev) + listOf(
            "book_id" to bookId,
            "item_id" to itemId,
            "aid" to AID,
            "offset" to offset.coerceAtLeast(0).toString(),
            "count" to count.coerceIn(1, 50).toString(),
        )
        val (status, raw) = send(
            "/reading/ugc/novel_comment/item/v2/",
            pairs,
            dev,
            null,
            "https://$API_HOST",
            tag,
        )
        val data = parseCommentJson(status, raw)
        markOk(dev)
        return data
    }

    /** 楼中楼回复：cursor 传上次返回的 data.comment_list_info.cursor（首次传 ""） */
    fun fetchCommentReplies(
        commentId: String,
        bookId: String,
        cursor: String = "",
        count: Int = 20,
        tag: Any? = null,
    ): JSONObject {
        val dev = acquireOrRegister(emptySet(), tag)
            ?: throw ApiException("no_device", "番茄设备注册失败")
        val safeCount = count.coerceIn(1, 50)
        val pairs = devicePairs(dev) + listOf(
            "comment_id" to commentId,
            "group_id" to bookId,
            "count" to safeCount.toString(),
            "book_id" to bookId,
            "offset" to "0",
            "aid" to AID,
        )
        // 紧凑 JSON（无空格），x-ss-stub = md5(body)，comment_source 必须为 5
        val body = ("{\"business_param\":{\"book_id\":" + jsonQuote(bookId) + "}," +
            "\"group_id\":" + jsonQuote(bookId) + ",\"comment_id\":" + jsonQuote(commentId) + "," +
            "\"count\":" + safeCount + ",\"cursor\":" + jsonQuote(cursor) + ",\"comment_source\":5}")
            .toByteArray(Charsets.UTF_8)
        val (status, raw) = send(
            "/novel/commentapi/reply/list/$commentId/v1/",
            pairs,
            dev,
            body,
            "https://$API_HOST_B",
            tag,
            contentType = JSON_MEDIA,
        )
        val data = parseCommentJson(status, raw)
        markOk(dev)
        return data
    }
}

/** JSONObject 取字符串：缺省 / JSON null 一律当空串（Android 与 JVM org.json 行为统一） */
private fun JSONObject.str(name: String): String {
    val v = opt(name) ?: return ""
    if (v == JSONObject.NULL) return ""
    return v.toString()
}
