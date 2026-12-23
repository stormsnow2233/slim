package com.storm.shijuan.data

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * 漠北本地 ONNX 模型包管理器：
 * - 默认主包：Piper VITS 中文女声 Weight-Only FP16（`vits-piper-zh_CN-xiao_ya-medium-wfp16.tar.bz2`, ~28MB，无损听感 SNR > 31dB / RTF=0.141）
 * - 可选增补男声包：Piper VITS 中文男声 Weight-Only FP16（`vits-piper-zh_CN-chaowen-medium-wfp16.tar.bz2`, ~28MB，叠加安装即可实现离线男女对白切换）
 * - 苏心极速女声：Weight-Only FP16 优化版（`zh_en-suxin-light.int8-excldec-wfp16.onnx`, ~38MB）
 * - 同时兼容导入 Piper FP32/INT8 或 Kokoro-82M `.tar.bz2` 本地语音包
 * - 下载内置 GitHub 多路加速镜像回退，国内直连同样稳定快速
 */
object MobeiModelManager {

    const val MODEL_NAME = "漠北离线语音（本地神经语音）"
    const val FEMALE_PACK_LABEL = "小雅女声（无损瘦身版 ~28 MB）"
    const val SUXIN_PACK_LABEL = "苏心轻语（极速瘦身版 ~38 MB）"
    const val MALE_PACK_LABEL = "超文男声（男女对白 +28 MB）"

    const val MODEL_DOWNLOAD_URL =
        "https://github.com/stormsnow2233/mobei-tts/releases/download/models-v1/vits-piper-zh_CN-xiao_ya-medium-wfp16.tar.bz2"
    const val MALE_ADDON_DOWNLOAD_URL =
        "https://github.com/stormsnow2233/mobei-tts/releases/download/models-v1/vits-piper-zh_CN-chaowen-medium-wfp16.tar.bz2"
    const val KOKORO_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_1.tar.bz2"
    const val SUXIN_ONNX_URL =
        "https://github.com/stormsnow2233/mobei-tts/releases/download/models-v1/zh_en-suxin-light.int8-excldec-wfp16.onnx"
    const val SUXIN_JSON_URL =
        "https://github.com/stormsnow2233/mobei-tts/releases/download/models-v1/zh_en-suxin-light.int8-excldec-wfp16.onnx.json"
    const val PIPER_ZH_LEXICON_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/lexicon-zh-g2pw.txt"

    private val STATIC_ALLOW_FILES = setOf(
        "tokens.txt",
        "lexicon.txt",
        "lexicon-zh.txt",
        "lexicon-us-en.txt",
        "voices.bin",
    )

    var isDownloading by mutableStateOf(false)
        private set
    var activeDownloadKind by mutableStateOf("")
        private set
    var downloadProgress by mutableFloatStateOf(0f)
        private set
    var statusText by mutableStateOf("")
        private set
    var modelRevision by mutableIntStateOf(0)
        private set
    var lastLoadError by mutableStateOf("")
        private set

    private val engineLock = Any()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var activeDownloadJob: Job? = null
    @Volatile
    private var activeDownloadCall: Call? = null
    @Volatile
    private var cachedEngine: MobeiLocalOnnxEngine? = null

    fun modelDir(context: Context): File =
        File(context.filesDir, "mobei_onnx/active")

    fun isModelReady(context: Context): Boolean {
        val dir = modelDir(context)
        return isPiperDir(dir) || isKokoroDir(dir)
    }

    fun hasSuxinVoice(context: Context): Boolean {
        val dir = modelDir(context)
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) && f.name.contains("suxin", true)
        } == true
    }

    fun hasXiaoYaVoice(context: Context): Boolean {
        val dir = modelDir(context)
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) &&
                !f.name.contains("suxin", true) &&
                !f.name.contains("chaowen", true) &&
                !f.name.contains("male", true)
        } == true
    }

    fun hasMaleVoice(context: Context): Boolean {
        val dir = modelDir(context)
        if (isKokoroDir(dir)) return true
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) &&
                (f.name.contains("chaowen", true) || f.name.contains("male", true))
        } == true
    }

    fun hasFemaleVoice(context: Context): Boolean {
        val dir = modelDir(context)
        if (isKokoroDir(dir)) return true
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) &&
                !f.name.contains("chaowen", true) &&
                !f.name.contains("male", true)
        } == true
    }

    fun availableLocalSpeakers(context: Context): List<MobeiLocalOnnxEngine.LocalSpeaker> {
        val dir = modelDir(context)
        if (isKokoroDir(dir)) return MobeiLocalOnnxEngine.CURATED_SPEAKERS
        if (!isPiperDir(dir)) return emptyList()
        val hasSuxin = hasSuxinVoice(context)
        val hasF = hasFemaleVoice(context)
        val hasM = hasMaleVoice(context)
        return buildList {
            if (hasSuxin) {
                add(MobeiLocalOnnxEngine.SUXIN_SPEAKER)
            } else if (hasF) {
                add(MobeiLocalOnnxEngine.PIPER_DUAL_SPEAKERS[0])
            }
            if (hasM) {
                add(
                    if (hasF) MobeiLocalOnnxEngine.PIPER_DUAL_SPEAKERS[1]
                    else MobeiLocalOnnxEngine.PIPER_DUAL_SPEAKERS[1].copy(sid = 0)
                )
            }
        }
    }

    fun installedSizeMb(context: Context): Int {
        val dir = modelDir(context)
        if (!dir.isDirectory) return 0
        val bytes = dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
        return (bytes / (1024L * 1024L)).toInt()
    }

    fun installedSummary(context: Context): String {
        val dir = modelDir(context)
        val sizeMb = installedSizeMb(context)
        if (isKokoroDir(dir)) return "Kokoro-82M 多音色版（$sizeMb MB）"
        if (!isPiperDir(dir)) return "未安装离线语音模型"
        val hasSuxin = hasSuxinVoice(context)
        val hasF = hasFemaleVoice(context)
        val hasM = hasMaleVoice(context)
        val fName = if (hasSuxin) "苏心轻语" else "小雅女声"
        return when {
            hasF && hasM -> "$fName + 超文男声（$sizeMb MB）"
            hasM -> "超文男声（$sizeMb MB）"
            hasF -> "$fName（$sizeMb MB）"
            else -> "Piper 中文语音（$sizeMb MB）"
        }
    }

    fun getOrLoadEngine(context: Context): MobeiLocalOnnxEngine? {
        if (!isModelReady(context)) {
            lastLoadError = "本地语音模型文件不完整或尚未安装"
            return null
        }
        cachedEngine?.let { return it }
        synchronized(engineLock) {
            cachedEngine?.let { return it }
            lastLoadError = ""
            return runCatching {
                MobeiLocalOnnxEngine.open(modelDir(context)).also { cachedEngine = it }
            }.onFailure {
                val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: it::class.java.simpleName
                lastLoadError = msg
                DevLog.e("MobeiOnnx", "加载本地 ONNX 引擎失败: $msg")
            }.getOrNull()
        }
    }

    fun unloadEngine() {
        synchronized(engineLock) {
            runCatching { cachedEngine?.close() }
            cachedEngine = null
            lastLoadError = ""
        }
    }

    fun deleteModel(context: Context) {
        if (isDownloading) cancelDownload()
        unloadEngine()
        runCatching { modelDir(context).deleteRecursively() }
        statusText = ""
        lastLoadError = ""
        downloadProgress = 0f
        modelRevision++
    }

    fun cancelDownload() {
        runCatching { activeDownloadCall?.cancel() }
        activeDownloadCall = null
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        isDownloading = false
        activeDownloadKind = ""
        downloadProgress = 0f
        statusText = "已取消下载"
    }

    fun startDownloadDefaultModel(
        context: Context,
        store: Store? = null,
        onComplete: ((Result<Unit>) -> Unit)? = null,
    ) {
        if (isDownloading) return
        val appCtx = context.applicationContext
        activeDownloadKind = "female"
        activeDownloadJob = bgScope.launch {
            val res = downloadDefaultModel(appCtx)
            if (res.isSuccess && store != null) {
                withContext(Dispatchers.Main.immediate) {
                    store.setTtsLocalSpeakerSid(-1)
                    store.setTtsEngineMode("local_onnx")
                    TtsPlayer.setLocalSpeakerSid(-1, store)
                    TtsPlayer.setEngineMode("local_onnx", store)
                }
            }
            if (onComplete != null) {
                withContext(Dispatchers.Main.immediate) { onComplete(res) }
            }
        }
    }

    fun startDownloadSuxinModel(
        context: Context,
        store: Store? = null,
        onComplete: ((Result<Unit>) -> Unit)? = null,
    ) {
        if (isDownloading) return
        val appCtx = context.applicationContext
        activeDownloadKind = "suxin"
        activeDownloadJob = bgScope.launch {
            val res = downloadSuxinModel(appCtx)
            if (res.isSuccess && store != null) {
                withContext(Dispatchers.Main.immediate) {
                    store.setTtsLocalSpeakerSid(-1)
                    store.setTtsEngineMode("local_onnx")
                    TtsPlayer.setLocalSpeakerSid(-1, store)
                    TtsPlayer.setEngineMode("local_onnx", store)
                }
            }
            if (onComplete != null) {
                withContext(Dispatchers.Main.immediate) { onComplete(res) }
            }
        }
    }

    fun startDownloadMaleAddon(
        context: Context,
        onComplete: ((Result<Unit>) -> Unit)? = null,
    ) {
        if (isDownloading) return
        val appCtx = context.applicationContext
        activeDownloadKind = "male"
        activeDownloadJob = bgScope.launch {
            val res = downloadMaleAddon(appCtx)
            if (onComplete != null) {
                withContext(Dispatchers.Main.immediate) { onComplete(res) }
            }
        }
    }

    fun startImportLocalArchive(
        context: Context,
        uri: Uri,
        store: Store? = null,
        onComplete: ((Result<Unit>) -> Unit)? = null,
    ) {
        if (isDownloading) return
        val appCtx = context.applicationContext
        activeDownloadKind = "import"
        activeDownloadJob = bgScope.launch {
            val res = importLocalArchive(appCtx, uri)
            if (res.isSuccess && store != null) {
                withContext(Dispatchers.Main.immediate) {
                    store.setTtsLocalSpeakerSid(-1)
                    store.setTtsEngineMode("local_onnx")
                    TtsPlayer.setLocalSpeakerSid(-1, store)
                    TtsPlayer.setEngineMode("local_onnx", store)
                }
            }
            if (onComplete != null) {
                withContext(Dispatchers.Main.immediate) { onComplete(res) }
            }
        }
    }

    suspend fun downloadDefaultModel(context: Context, customUrl: String = MODEL_DOWNLOAD_URL): Result<Unit> =
        downloadAndInstallPack(
            context = context,
            githubUrl = customUrl,
            label = "小雅女声包",
        )

    suspend fun downloadMaleAddon(context: Context, customUrl: String = MALE_ADDON_DOWNLOAD_URL): Result<Unit> =
        downloadAndInstallPack(
            context = context,
            githubUrl = customUrl,
            label = "超文男声包",
        )

    suspend fun downloadSuxinModel(context: Context): Result<Unit> {
        if (isDownloading) return Result.failure(IllegalStateException("正在下载中"))
        isDownloading = true
        downloadProgress = 0f
        statusText = "正在准备下载苏心极速女声…"

        return withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val finalDir = modelDir(appCtx)
            val stagingDir = File(finalDir.parentFile ?: finalDir, "${finalDir.name}_suxin_staging").apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }
            try {
                val client = createDownloadClient()
                val jsonFile = File(stagingDir, "zh_en-suxin-light.int8-excldec.onnx.json")
                downloadFileFromCandidates(
                    client = client,
                    candidates = buildUrlCandidates(SUXIN_JSON_URL),
                    destFile = jsonFile,
                    label = "苏心音素配置",
                    baseProgress = 0f,
                    progressWeight = 0.03f,
                    minBytes = 1024L,
                )
                val tokensText = MobeiLexicon.parseTokensFromPiperJson(jsonFile)
                    ?: error("无法解析苏心音素表")
                File(stagingDir, "tokens.txt").writeText(tokensText, Charsets.UTF_8)

                val onnxFile = File(stagingDir, "zh_en-suxin-light.int8-excldec.onnx")
                downloadFileFromCandidates(
                    client = client,
                    candidates = buildUrlCandidates(SUXIN_ONNX_URL),
                    destFile = onnxFile,
                    label = "苏心极速模型",
                    baseProgress = 0.03f,
                    progressWeight = 0.85f,
                    minBytes = 20L * 1024 * 1024,
                )

                val existingLexicon = File(finalDir, "lexicon.txt")
                val targetLexicon = File(stagingDir, "lexicon.txt")
                if (existingLexicon.isFile && existingLexicon.length() > 1024L && !isKokoroDir(finalDir)) {
                    downloadProgress = 0.94f
                    statusText = "正在复用本地中文词典…"
                    existingLexicon.copyTo(targetLexicon, overwrite = true)
                } else {
                    downloadFileFromCandidates(
                        client = client,
                        candidates = buildUrlCandidates(PIPER_ZH_LEXICON_URL),
                        destFile = targetLexicon,
                        label = "中文拼音词典",
                        baseProgress = 0.88f,
                        progressWeight = 0.10f,
                        minBytes = 512L * 1024,
                    )
                }

                coroutineContext.ensureActive()
                downloadProgress = 0.98f
                statusText = "正在初始化苏心模型…"
                unloadEngine()
                installPiperStagingDir(stagingDir, finalDir)
                downloadProgress = 1.0f
                statusText = "已就绪 ${installedSummary(appCtx)}"
                modelRevision++
                Result.success(Unit)
            } catch (_: CancellationException) {
                statusText = "已取消下载"
                Result.failure(CancellationException("已取消下载"))
            } catch (t: Throwable) {
                DevLog.e("MobeiOnnx", "下载苏心模型失败: ${t.message}")
                statusText = "失败：${t.message}"
                Result.failure(t)
            } finally {
                activeDownloadCall = null
                runCatching { stagingDir.deleteRecursively() }
                isDownloading = false
                activeDownloadKind = ""
            }
        }
    }

    private suspend fun downloadAndInstallPack(
        context: Context,
        githubUrl: String,
        label: String,
    ): Result<Unit> {
        if (isDownloading) return Result.failure(IllegalStateException("正在下载中"))
        isDownloading = true
        downloadProgress = 0f
        statusText = "正在准备下载 $label…"

        return withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val tmpArchive = File(appCtx.cacheDir, "mobei_onnx_dl.tar.bz2.tmp")
            val finalDir = modelDir(appCtx)
            try {
                val client = createDownloadClient()
                downloadFileFromCandidates(
                    client = client,
                    candidates = buildUrlCandidates(githubUrl),
                    destFile = tmpArchive,
                    label = label,
                    baseProgress = 0f,
                    progressWeight = 0.85f,
                    minBytes = 1024 * 1024L,
                )

                coroutineContext.ensureActive()
                downloadProgress = 0.88f
                statusText = "正在解压并初始化语音模型…"
                FileInputStream(tmpArchive).use { fis ->
                    extractArchiveSelectively(fis, finalDir)
                }
                downloadProgress = 1.0f
                statusText = "已就绪 ${installedSummary(appCtx)}"
                modelRevision++
                Result.success(Unit)
            } catch (_: CancellationException) {
                statusText = "已取消下载"
                Result.failure(CancellationException("已取消下载"))
            } catch (t: Throwable) {
                DevLog.e("MobeiOnnx", "下载/解压模型失败: ${t.message}")
                statusText = "失败：${t.message}"
                Result.failure(t)
            } finally {
                activeDownloadCall = null
                runCatching { tmpArchive.delete() }
                isDownloading = false
                activeDownloadKind = ""
            }
        }
    }

    private fun createDownloadClient(): okhttp3.OkHttpClient =
        okhttp3.OkHttpClient.Builder()
            .apply { Net.applyProxy(this) }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

    private suspend fun downloadFileFromCandidates(
        client: okhttp3.OkHttpClient,
        candidates: List<String>,
        destFile: File,
        label: String,
        baseProgress: Float,
        progressWeight: Float,
        minBytes: Long,
    ) {
        var downloadedOk = false
        var lastErr: Throwable? = null
        val tmpPart = File(destFile.parentFile, "${destFile.name}.part")

        for ((idx, url) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            try {
                statusText = if (idx == 0) {
                    "正在连接下载 $label…"
                } else {
                    "节点较慢，尝试镜像 #${idx}…"
                }
                runCatching { tmpPart.delete() }
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Shijuan/${com.storm.shijuan.BuildConfig.VERSION_NAME}")
                    .build()

                val call = client.newCall(req)
                activeDownloadCall = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: error("响应体为空")
                    val totalBytes = body.contentLength()
                    body.byteStream().use { inp ->
                        FileOutputStream(tmpPart).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var downloaded = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = inp.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0L) {
                                    val ratio = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    downloadProgress = (baseProgress + ratio * progressWeight).coerceIn(0f, 0.98f)
                                    if (totalBytes >= 512 * 1024L) {
                                        val mbDone = downloaded / (1024f * 1024f)
                                        val mbTotal = totalBytes / (1024f * 1024f)
                                        statusText = "正在下载 $label %.1f/%.1f MB".format(mbDone, mbTotal)
                                    }
                                } else if (downloaded >= 256 * 1024L) {
                                    val mbDone = downloaded / (1024f * 1024f)
                                    statusText = "正在下载 $label %.1f MB".format(mbDone)
                                }
                            }
                            out.flush()
                        }
                    }
                    if (tmpPart.length() < minBytes) {
                        error("下载文件不完整 (${tmpPart.length()}B)")
                    }
                    if (destFile.exists()) destFile.delete()
                    if (!tmpPart.renameTo(destFile)) {
                        tmpPart.copyTo(destFile, overwrite = true)
                        tmpPart.delete()
                    }
                    downloadedOk = true
                }
                activeDownloadCall = null
                if (downloadedOk) break
            } catch (ce: CancellationException) {
                runCatching { tmpPart.delete() }
                throw ce
            } catch (t: Throwable) {
                activeDownloadCall = null
                runCatching { tmpPart.delete() }
                lastErr = t
                DevLog.d("MobeiOnnx", "节点[$idx] 下载失败($url): ${t.message}")
            }
        }

        if (!downloadedOk) {
            throw (lastErr ?: IllegalStateException("所有下载节点均不可用"))
        }
    }

    suspend fun importLocalArchive(context: Context, uri: Uri): Result<Unit> {
        if (isDownloading) return Result.failure(IllegalStateException("正在处理中"))
        isDownloading = true
        downloadProgress = 0.25f
        statusText = "正在读取并解压本地语音包…"

        return withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            try {
                val input = appCtx.contentResolver.openInputStream(uri)
                    ?: error("无法打开所选文件")
                input.use { stream ->
                    extractArchiveSelectively(stream, modelDir(appCtx))
                }
                downloadProgress = 1.0f
                statusText = "导入成功 ${installedSummary(appCtx)}"
                modelRevision++
                Result.success(Unit)
            } catch (t: Throwable) {
                DevLog.e("MobeiOnnx", "导入离线模型失败: ${t.message}")
                statusText = "导入失败：${t.message}"
                Result.failure(t)
            } finally {
                isDownloading = false
                activeDownloadKind = ""
            }
        }
    }

    private fun buildUrlCandidates(rawUrl: String): List<String> = when {
        rawUrl.startsWith("https://github.com/") -> {
            val out = ArrayList<String>(1 + UpdateManager.GITHUB_PROXY_PREFIXES.size)
            out.add(rawUrl)
            for (prefix in UpdateManager.GITHUB_PROXY_PREFIXES) {
                out.add("$prefix$rawUrl")
            }
            out
        }
        rawUrl.startsWith("https://huggingface.co/") -> {
            listOf(
                rawUrl.replaceFirst("https://huggingface.co/", "https://hf-mirror.com/"),
                rawUrl,
            )
        }
        else -> listOf(rawUrl)
    }

    internal fun isPiperDir(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val tokensOk = File(dir, "tokens.txt").let { it.isFile && it.length() > 64L }
        val lexiconOk = File(dir, "lexicon.txt").let { it.isFile && it.length() > 1024L }
        val hasOnnx = dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) && f.length() > 1024L
        } == true
        return tokensOk && lexiconOk && hasOnnx
    }

    internal fun isKokoroDir(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val voicesOk = File(dir, "voices.bin").let { it.isFile && it.length() > 1024L }
        val tokensOk = File(dir, "tokens.txt").let { it.isFile && it.length() > 64L }
        val lexiconOk = File(dir, "lexicon-zh.txt").let { it.isFile && it.length() > 1024L }
        val onnxOk = File(dir, "model.int8.onnx").let { it.isFile && it.length() > 1024L } ||
            File(dir, "model.onnx").let { it.isFile && it.length() > 1024L }
        return voicesOk && tokensOk && lexiconOk && onnxOk
    }

    internal fun extractArchiveSelectively(rawStream: InputStream, targetDir: File) {
        unloadEngine()
        val stagingDir = File(targetDir.parentFile ?: targetDir, "${targetDir.name}_staging").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        try {
            val buffered = BufferedInputStream(rawStream, 64 * 1024)
            BZip2CompressorInputStream(buffered, true).use { bzIn ->
                TarArchiveInputStream(bzIn).use { tarIn ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val entry = tarIn.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val entryPath = entry.name.replace('\\', '/')
                        if (entryPath.contains("/espeak-ng-data/") || entryPath.contains("/dict/")) continue

                        val fileName = entryPath.substringAfterLast('/')
                        val wanted = fileName in STATIC_ALLOW_FILES ||
                            ((fileName.endsWith(".onnx", ignoreCase = true) || fileName.endsWith(".onnx.json", ignoreCase = true)) && !fileName.startsWith("."))
                        if (!wanted) continue

                        val outFile = File(stagingDir, fileName)
                        FileOutputStream(outFile).use { fos ->
                            var remaining = entry.size
                            while (remaining > 0L) {
                                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                                val r = tarIn.read(buf, 0, toRead)
                                if (r < 0) break
                                fos.write(buf, 0, r)
                                remaining -= r
                            }
                            fos.flush()
                        }
                    }
                }
            }

            val stagingIsPiper = isPiperDir(stagingDir)
            val stagingIsKokoro = isKokoroDir(stagingDir)
            if (!stagingIsPiper && !stagingIsKokoro) {
                error("语音包缺少必需文件（.onnx 模型、tokens.txt 或词典）")
            }

            if (stagingIsPiper) {
                installPiperStagingDir(stagingDir, targetDir)
            } else {
                if (targetDir.exists()) targetDir.deleteRecursively()
                targetDir.parentFile?.mkdirs()
                if (!stagingDir.renameTo(targetDir)) {
                    stagingDir.copyRecursively(targetDir, overwrite = true)
                    stagingDir.deleteRecursively()
                }
            }
        } catch (t: Throwable) {
            runCatching { stagingDir.deleteRecursively() }
            throw t
        }
    }

    private fun installPiperStagingDir(stagingDir: File, targetDir: File) {
        if (isPiperDir(targetDir)) {
            val stagingOnnx = stagingDir.listFiles { f ->
                f.isFile && f.name.endsWith(".onnx", ignoreCase = true)
            }.orEmpty()
            val stagingHasFemale = stagingOnnx.any { f ->
                !f.name.contains("chaowen", true) && !f.name.contains("male", true)
            }
            val stagingHasSuxin = stagingOnnx.any { it.name.contains("suxin", true) }
            val existingTokensOk = File(targetDir, "tokens.txt")

            File(targetDir, ".mobei_piper_lex_v1.bin").delete()
            File(targetDir, ".mobei_kokoro_lex_v1.bin").delete()

            // 同属女声槽位替换时移除旧的女声主模型，保留超文男声实现自由组合
            if (stagingHasFemale) {
                targetDir.listFiles()?.forEach { existing ->
                    val name = existing.name
                    val isFemaleModel = (name.endsWith(".onnx", true) || name.endsWith(".onnx.json", true)) &&
                        !name.contains("chaowen", true) && !name.contains("male", true)
                    if (isFemaleModel && name !in stagingOnnx.map { it.name }) {
                        existing.delete()
                    }
                }
            }

            val preserveLargerSuxinTokens = !stagingHasSuxin &&
                targetDir.listFiles()?.any { it.isFile && it.name.contains("suxin", true) && it.name.endsWith(".onnx", true) } == true &&
                existingTokensOk.isFile && existingTokensOk.length() > 1200L

            stagingDir.listFiles()?.forEach { src ->
                if (src.isFile) {
                    if (src.name == "tokens.txt" && preserveLargerSuxinTokens) return@forEach
                    src.copyTo(File(targetDir, src.name), overwrite = true)
                }
            }
            stagingDir.deleteRecursively()
        } else {
            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.parentFile?.mkdirs()
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
        }
    }
}
