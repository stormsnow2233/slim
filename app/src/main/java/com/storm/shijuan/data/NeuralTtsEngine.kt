package com.storm.shijuan.data

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 自研情感神经语音合成引擎（基于 Edge Neural TTS WebSocket + 情感韵律 SSML + 本地 MP3 预缓存）
 */
object NeuralTtsEngine {

    enum class NeuralVoice(
        val id: String,
        val displayName: String,
        val desc: String,
        val isMale: Boolean,
    ) {
        XIAOXIAO("zh-CN-XiaoxiaoNeural", "晓晓 温柔女声", "细腻自然有感情，适合小说旁白", false),
        YUNXI("zh-CN-YunxiNeural", "云希 阳光男声", "清朗有感情，适合青年男主对白", true),
        YUNJIAN("zh-CN-YunjianNeural", "云健 沉稳男声", "磁性厚重，适合玄幻悬疑叙事", true),
        XIAOYI("zh-CN-XiaoyiNeural", "晓伊 灵动少女", "甜美活泼，适合少女角色对白", false),
        XIAOMO("zh-CN-XiaomoNeural", "晓墨 知性情感", "温柔知性，适合细腻情感描写", false),
        YUNYANG("zh-CN-YunyangNeural", "云扬 专业播音", "吐字清晰稳健，适合长篇连听", true);

        companion object {
            fun fromId(id: String): NeuralVoice = entries.firstOrNull { it.id == id } ?: XIAOXIAO
        }
    }

    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val SEC_MS_GEC_VERSION = "1-131.0.2903.70"
    private const val MAX_CACHE_BYTES = 40L * 1024L * 1024L

    private val wsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    fun pickVoiceForGender(narratorId: String, gender: String): String {
        val narrator = NeuralVoice.fromId(narratorId)
        return when (gender) {
            "M" -> if (narrator.isMale) narrator.id else NeuralVoice.YUNXI.id
            "F" -> when {
                narrator == NeuralVoice.XIAOXIAO -> NeuralVoice.XIAOMO.id
                narrator.isMale -> NeuralVoice.XIAOXIAO.id
                else -> narrator.id
            }
            else -> narrator.id
        }
    }

    suspend fun synthesizeToFile(
        context: Context,
        text: String,
        gender: String,
        narratorVoiceId: String,
        speed: Float,
    ): File = withContext(Dispatchers.IO) {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "朗读文本为空" }

        val voiceName = pickVoiceForGender(narratorVoiceId, gender)
        val (rateStr, pitchStr) = computeExpressiveProsody(clean, gender, speed)
        val cacheDir = File(context.cacheDir, "tts_cache").apply { mkdirs() }
        val key = sha256Hex("$voiceName|$rateStr|$pitchStr|$clean").take(32)
        val outFile = File(cacheDir, "$key.mp3")
        if (outFile.exists() && outFile.length() > 256L) {
            outFile.setLastModified(System.currentTimeMillis())
            return@withContext outFile
        }

        val ssml = buildSsml(clean, voiceName, rateStr, pitchStr)
        val mp3Bytes = synthesizeViaWebSocket(ssml)
        if (mp3Bytes.size < 128) {
            error("合成音频为空")
        }

        val tmpFile = File(cacheDir, "$key.tmp")
        tmpFile.writeBytes(mp3Bytes)
        if (!tmpFile.renameTo(outFile)) {
            outFile.writeBytes(mp3Bytes)
            tmpFile.delete()
        }
        trimCacheIfNeeded(cacheDir)
        outFile
    }

    private suspend fun synthesizeViaWebSocket(ssml: String): ByteArray {
        val connId = UUID.randomUUID().toString().replace("-", "")
        val reqId = UUID.randomUUID().toString().replace("-", "")
        val gec = generateSecMsGec()
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$gec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$connId"

        val request = Request.Builder()
            .url(url)
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"
            )
            .build()

        val deferred = CompletableDeferred<ByteArray>()
        val audioOut = ByteArrayOutputStream()
        val timestamp = edgeTimestamp()

        val ws = wsClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val configMsg = "X-Timestamp:$timestamp\r\n" +
                        "Content-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                    webSocket.send(configMsg)

                    val ssmlMsg = "X-RequestId:$reqId\r\n" +
                        "Content-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:${timestamp}Z\r\n" +
                        "Path:ssml\r\n\r\n" +
                        ssml
                    webSocket.send(ssmlMsg)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("Path:turn.end")) {
                        if (!deferred.isCompleted) {
                            deferred.complete(audioOut.toByteArray())
                        }
                        webSocket.close(1000, "done")
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val raw = bytes.toByteArray()
                    if (raw.size < 2) return
                    val headerLen = ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF)
                    if (2 + headerLen > raw.size) return
                    val header = String(raw, 2, headerLen, Charsets.UTF_8)
                    if (header.contains("Path:audio")) {
                        val payloadStart = 2 + headerLen
                        if (payloadStart < raw.size) {
                            audioOut.write(raw, payloadStart, raw.size - payloadStart)
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!deferred.isCompleted) {
                        deferred.completeExceptionally(t)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!deferred.isCompleted) {
                        val bytes = audioOut.toByteArray()
                        if (bytes.isNotEmpty()) {
                            deferred.complete(bytes)
                        } else {
                            deferred.completeExceptionally(IllegalStateException("WebSocket closed ($code): $reason"))
                        }
                    }
                }
            }
        )

        return try {
            withTimeout(14_000L) {
                deferred.await()
            }
        } catch (t: Throwable) {
            runCatching { ws.cancel() }
            throw t
        }
    }

    internal fun computeExpressiveProsody(
        text: String,
        gender: String,
        speed: Float,
    ): Pair<String, String> {
        val trimmed = text.trimEnd()
        var ratePct = ((speed - 1.0f) * 100f).roundToInt()
        var pitchHz = 0

        if (gender != "N") {
            ratePct += 2
        }
        when {
            trimmed.endsWith("！") || trimmed.endsWith("!") -> {
                pitchHz += 1
                ratePct += 4
            }
            trimmed.endsWith("？") || trimmed.endsWith("?") -> {
                pitchHz += 2
                ratePct -= 2
            }
            trimmed.endsWith("…") || trimmed.endsWith("...") -> {
                pitchHz -= 1
                ratePct -= 6
            }
        }

        val clampedRate = ratePct.coerceIn(-45, 120)
        val clampedPitch = pitchHz.coerceIn(-12, 12)
        val rateStr = if (clampedRate >= 0) "+${clampedRate}%" else "${clampedRate}%"
        val pitchStr = if (clampedPitch >= 0) "+${clampedPitch}Hz" else "${clampedPitch}Hz"
        return rateStr to pitchStr
    }

    internal fun buildSsml(
        text: String,
        voiceName: String,
        rateStr: String,
        pitchStr: String,
    ): String {
        val escaped = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
        val withStammerPauses = STAMMER_PAUSE_REGEX.replace(escaped) { m ->
            "${m.groupValues[1]}<break time='220ms'/>"
        }
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='zh-CN'>" +
            "<voice name='$voiceName'>" +
            "<prosody pitch='$pitchStr' rate='$rateStr' volume='+0%'>$withStammerPauses</prosody>" +
            "</voice>" +
            "</speak>"
    }

    private val STAMMER_PAUSE_REGEX = Regex("""([\u4E00-\u9FFF]{1,2})[、,，]+(?=\1)""")

    internal fun generateSecMsGec(nowMillis: Long = System.currentTimeMillis()): String {
        val unixSec = nowMillis / 1000L
        var ticks = unixSec + 11_644_473_600L
        ticks -= ticks % 300L
        val ticks100ns = ticks * 10_000_000L
        return sha256Hex("${ticks100ns}$TRUSTED_CLIENT_TOKEN").uppercase(Locale.US)
    }

    private fun edgeTimestamp(): String {
        val fmt = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun trimCacheIfNeeded(dir: File) {
        runCatching {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_CACHE_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                val len = f.length()
                if (f.delete()) total -= len
                if (total <= MAX_CACHE_BYTES * 3 / 4) break
            }
        }
    }
}
