package com.storm.shijuan.data

import android.content.Context
import android.content.SharedPreferences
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
    private const val READING_HOST = "reading.snssdk.com"
    private const val REGISTER_PATH = "/reading/crypt/registerkey"
    private const val FULL_PATH = "/reading/reader/full/v"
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

    private const val REG_HEADER_ORDER =
        "display_name,update_version_code,manifest_version_code,app_version_minor,aid,channel,package,app_version," +
            "version_code,os,os_version,os_api,device_model,device_brand,device_manufacturer,cpu_abi,language,timezone," +
            "access,region,tz_name,tz_offset,cdid,openudid,clientudid,ipv6_list,sim_serial_number,oaid,oaid_may_support," +
            "req_id,device_platform,guest_mode,is_system_app,sdk_flavor,device_id,install_id"

    private const val PREFS_NAME = "fanqie_mobile"
    private const val PREFS_KEY = "devices"

    private const val BASE_COOLDOWN_SEC = 30L
    private const val MAX_COOLDOWN_SEC = 1800L
    private const val MAX_FAILS = 4
    private const val MAX_SPAWN_TOTAL = 24
    private const val MAX_ATTEMPTS = 8

    private const val NO_PERMISSION_CODE = "101009"

    private val lock = Any()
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
        val deviceId: String get() = data.str("device_id")
        val installId: String get() = data.str("install_id")
        val identity: Identity get() = Identity.fromJson(data.optJSONObject("identity") ?: JSONObject())

        var fails: Int
            get() = data.optInt("fails", 0)
            set(v) { data.put("fails", v) }

        var retired: Boolean
            get() = data.optBoolean("retired", false)
            set(v) { data.put("retired", v) }

        var cooldownUntil: Long
            get() = data.optLong("cooldown_until", 0L)
            set(v) { data.put("cooldown_until", v) }

        val createdAt: Long get() = data.optLong("created_at", 0L)

        var keyHex: String
            get() = data.str("key_hex")
            set(v) { data.put("key_hex", v) }

        var keyVer: Int
            get() = data.optInt("keyver", 0)
            set(v) { data.put("keyver", v) }

        fun cooldownLeft(): Long = cooldownUntil - System.currentTimeMillis() / 1000L

        fun available(): Boolean = !retired && cooldownLeft() <= 0L
    }

    private fun ensureLoaded(): MutableList<Device> {
        devices?.let { return it }
        val list = ArrayList<Device>()
        val raw = runCatching { prefs?.getString(PREFS_KEY, null) }.getOrNull()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.str("device_id").isNotBlank() && o.str("install_id").isNotBlank()) {
                        list.add(Device(o))
                    }
                }
            }
        }
        devices = list
        return list
    }

    private fun save() {
        val p = prefs ?: return
        val arr = JSONArray()
        devices?.forEach { arr.put(it.data) }
        runCatching { p.edit().putString(PREFS_KEY, arr.toString()).apply() }
    }

    private fun acquire(exclude: Set<String>): Device? {
        val list = ensureLoaded()
        val nowSec = System.currentTimeMillis() / 1000L
        return list.filter { !it.retired && it.cooldownUntil <= nowSec && it.deviceId !in exclude }
            .sortedWith(compareBy({ it.fails }, { it.createdAt }))
            .firstOrNull()
    }

    private fun markOk(dev: Device) {
        dev.fails = maxOf(0, dev.fails - 1)
        dev.cooldownUntil = 0L
        save()
    }

    private fun markFail(dev: Device, reason: String, soft: Boolean) {
        if (!soft) {
            dev.fails = dev.fails + 1
            if (dev.fails >= MAX_FAILS) {
                dev.retired = true
                DevLog.d("Fanqie", "移动端设备 ${dev.deviceId.takeLast(6)} 累计失败 ${dev.fails} 次，已弃用（$reason）")
                save()
                return
            }
        } else {
            dev.fails = minOf(dev.fails + 1, MAX_FAILS - 1)
        }
        val cd = minOf(BASE_COOLDOWN_SEC shl (dev.fails - 1).coerceAtLeast(0), MAX_COOLDOWN_SEC)
        dev.cooldownUntil = System.currentTimeMillis() / 1000L + cd
        DevLog.d("Fanqie", "移动端设备 ${dev.deviceId.takeLast(6)} 冷却 ${cd}s（$reason）")
        save()
    }

    // ------------------------------------------------------------------
    //  HTTP
    // ------------------------------------------------------------------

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
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
            runCatching { Net.applyProxy(b, cfg) }
            val built = b.build()
            client = built
            clientProxy = cfg
            return built
        }
    }

    private fun userAgent(): String =
        "$PKG/$VERSION_CODE (Linux; U; Android $OS_VERSION; zh_CN; $MODEL; Build/$BUILD; " +
            "Cronet/TTNetVersion:8d40f833 2026-03-03 QuicVersion:21ac1950 2025-11-18)"

    private fun regUserAgent(): String = userAgent()

    private fun devicePairs(dev: Device): List<Pair<String, String>> {
        val ident = dev.identity
        return listOf(
            "iid" to dev.installId,
            "device_id" to dev.deviceId,
            "ac" to "wifi",
            "channel" to CHANNEL,
            "aid" to AID,
            "app_name" to APP_NAME,
            "cdid" to ident.cdid,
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
            "openudid" to ident.openudid,
        )
    }

    private fun cookie(dev: Device): String =
        "store-region=; store-region-src=; install_id=${dev.installId}; ttreq="

    private fun send(
        path: String,
        pairs: List<Pair<String, String>>,
        dev: Device,
        body: ByteArray?,
        host: String,
        tag: Any?,
    ): Pair<Int, String> {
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
        b.header("x-reading-request", "$nowMs-${System.currentTimeMillis() * 997L % 2147483647L}")
        if (body != null) b.post(body.toRequestBody(null)) else b.get()
        val call = httpClient().newCall(b.build())
        if (tag != null) runCatching { Net.registerCall(tag, call) }
        try {
            call.execute().use { resp ->
                return resp.code to (resp.body?.string() ?: "")
            }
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
        val fields = LinkedHashMap<String, String>()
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

        val order = REG_HEADER_ORDER.split(",")
        val header = StringBuilder()
        for ((idx, k) in order.withIndex()) {
            if (idx > 0) header.append(',')
            header.append(jsonQuote(k)).append(':').append(fields[k] ?: "null")
        }
        val plain = "{\"magic_tag\":\"ss_app_log\",\"header\":{$header},\"_gen_time\":$nowMs}"
        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(plain.toByteArray(Charsets.UTF_8)) }
        return FanqieSign.ttEncrypt(gzOut.toByteArray())
    }

    private fun registerDevice(tag: Any?): Device? {
        if (spawned >= MAX_SPAWN_TOTAL) return null
        spawned++
        for (attempt in 0 until 2) {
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
            } catch (e: Exception) {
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
                    ensureLoaded().add(d)
                    save()
                    DevLog.d("Fanqie", "移动端设备已注册 ${did.takeLast(6)}（池 ${devices?.size ?: 0} 台）")
                    return d
                }
            }
            if (attempt == 0) runCatching { Thread.sleep(800L) }
        }
        return null
    }

    // ------------------------------------------------------------------
    //  接口
    // ------------------------------------------------------------------

    private fun registerKey(dev: Device, keyVersion: Int, tag: Any?): String {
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
        dev.keyHex = keyHex
        dev.keyVer = data.optInt("keyver", keyVersion)
        save()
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
    fun fetchChapter(itemId: String, fallbackTitle: String, tag: Any? = null): Content = synchronized(lock) {
        val tried = HashSet<String>()
        var lastErr: Exception? = null
        var attempts = 0
        while (attempts < MAX_ATTEMPTS) {
            attempts++
            var dev = acquire(tried)
            if (dev == null) {
                val fresh = registerDevice(tag)
                if (fresh == null) {
                    throw lastErr ?: ApiException("no_device", "番茄移动端设备注册失败（可能被限流）")
                }
                dev = fresh
            }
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
            } catch (e: Exception) {
                if (e is InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
                lastErr = e
                // 密钥协商失败 / 网络异常：设备冷却，换设备
                markFail(dev, "${e.javaClass.simpleName} ${e.message.orEmpty().take(30)}", soft = e !is IllegalStateException)
            }
        }
        throw lastErr ?: ApiException("exhausted", "番茄移动端取正文失败")
    }
}

/** JSONObject 取字符串：缺省 / JSON null 一律当空串（Android 与 JVM org.json 行为统一） */
private fun JSONObject.str(name: String): String {
    val v = opt(name) ?: return ""
    if (v == JSONObject.NULL) return ""
    return v.toString()
}
