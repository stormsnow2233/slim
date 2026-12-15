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
 * - 默认主包：Piper VITS 中文女声 FP32（`vits-piper-zh_CN-xiao_ya-medium.tar.bz2`, ~57MB，实测 RTF=0.150 / 22050Hz）
 * - 可选增补男声包：Piper VITS 中文男声 FP32（`vits-piper-zh_CN-chaowen-medium.tar.bz2`, ~57MB，叠加安装即可实现离线男女对白切换）
 * - 同时兼容导入 Piper INT8 或 Kokoro-82M `.tar.bz2` 本地语音包
 * - 下载内置 GitHub 多路加速镜像回退，国内直连同样稳定快速
 */
object MobeiModelManager {

    const val MODEL_NAME = "漠北离线语音（Piper VITS 中文）"
    const val FEMALE_PACK_LABEL = "小雅女声（高速清晰版 · ~57 MB）"
    const val MALE_PACK_LABEL = "超文男声（男女对白双声道 · +57 MB）"

    const val MODEL_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-zh_CN-xiao_ya-medium.tar.bz2"
    const val MALE_ADDON_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-zh_CN-chaowen-medium.tar.bz2"
    const val KOKORO_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_1.tar.bz2"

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
                !f.name.contains("chaowen", true)
        } == true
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
        if (!isPiperDir(dir)) return "未安装离线语音模型（约 57 MB）"
        val hasF = hasFemaleVoice(context)
        val hasM = hasMaleVoice(context)
        return when {
            hasF && hasM -> "小雅女声 + 超文男声（$sizeMb MB）"
            hasM -> "超文男声（$sizeMb MB）"
            hasF -> "小雅女声（$sizeMb MB）"
            else -> "Piper 中文语音（$sizeMb MB）"
        }
    }

    fun getOrLoadEngine(context: Context): MobeiLocalOnnxEngine? {
        if (!isModelReady(context)) return null
        cachedEngine?.let { return it }
        synchronized(engineLock) {
            cachedEngine?.let { return it }
            return runCatching {
                MobeiLocalOnnxEngine.open(modelDir(context)).also { cachedEngine = it }
            }.onFailure {
                DevLog.e("MobeiOnnx", "加载本地 ONNX 引擎失败: ${it.message}")
            }.getOrNull()
        }
    }

    fun unloadEngine() {
        synchronized(engineLock) {
            runCatching { cachedEngine?.close() }
            cachedEngine = null
        }
    }

    fun deleteModel(context: Context) {
        if (isDownloading) cancelDownload()
        unloadEngine()
        runCatching { modelDir(context).deleteRecursively() }
        statusText = ""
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
            label = "主语音包（小雅女声）",
        )

    suspend fun downloadMaleAddon(context: Context, customUrl: String = MALE_ADDON_DOWNLOAD_URL): Result<Unit> =
        downloadAndInstallPack(
            context = context,
            githubUrl = customUrl,
            label = "男声增强包（超文男声）",
        )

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
                val client = okhttp3.OkHttpClient.Builder()
                    .apply { Net.applyProxy(this) }
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(180, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .build()

                val candidates = buildUrlCandidates(githubUrl)
                var downloadedOk = false
                var lastErr: Throwable? = null

                for ((idx, url) in candidates.withIndex()) {
                    coroutineContext.ensureActive()
                    try {
                        statusText = if (idx == 0) {
                            "正在连接下载 $label…"
                        } else {
                            "直连较慢，尝试镜像节点 #${idx}…"
                        }
                        runCatching { tmpArchive.delete() }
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
                                FileOutputStream(tmpArchive).use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    var downloaded = 0L
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = inp.read(buf)
                                        if (read < 0) break
                                        out.write(buf, 0, read)
                                        downloaded += read
                                        if (totalBytes > 0L) {
                                            downloadProgress = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.85f)
                                            val mbDone = downloaded / (1024f * 1024f)
                                            val mbTotal = totalBytes / (1024f * 1024f)
                                            statusText = "正在下载 $label (%.1f / %.1f MB)".format(mbDone, mbTotal)
                                        } else {
                                            val mbDone = downloaded / (1024f * 1024f)
                                            statusText = "正在下载 $label (%.1f MB)…".format(mbDone)
                                        }
                                    }
                                    out.flush()
                                }
                            }
                            if (tmpArchive.length() < 1024 * 1024L) {
                                error("下载文件不完整 (${tmpArchive.length()}B)")
                            }
                            downloadedOk = true
                        }
                        activeDownloadCall = null
                        if (downloadedOk) break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        activeDownloadCall = null
                        lastErr = t
                        DevLog.d("MobeiOnnx", "节点[$idx] 下载失败($url): ${t.message}")
                    }
                }

                if (!downloadedOk) {
                    throw (lastErr ?: IllegalStateException("所有下载节点均不可用"))
                }

                coroutineContext.ensureActive()
                downloadProgress = 0.88f
                statusText = "正在解压并初始化语音模型…"
                FileInputStream(tmpArchive).use { fis ->
                    extractArchiveSelectively(fis, finalDir)
                }
                downloadProgress = 1.0f
                statusText = "已就绪 · ${installedSummary(appCtx)}"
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
                statusText = "导入成功 · ${installedSummary(appCtx)}"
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

    private fun buildUrlCandidates(rawUrl: String): List<String> {
        if (!rawUrl.startsWith("https://github.com/")) return listOf(rawUrl)
        val out = ArrayList<String>(1 + UpdateManager.GITHUB_PROXY_PREFIXES.size)
        out.add(rawUrl)
        for (prefix in UpdateManager.GITHUB_PROXY_PREFIXES) {
            out.add("$prefix$rawUrl")
        }
        return out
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
                            (fileName.endsWith(".onnx", ignoreCase = true) && !fileName.startsWith("."))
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

            if (stagingIsPiper && isPiperDir(targetDir)) {
                // 同为 Piper 架构时合并写入，实现「小雅女声 + 超文男声」叠加共存
                stagingDir.listFiles()?.forEach { src ->
                    if (src.isFile) {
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
        } catch (t: Throwable) {
            runCatching { stagingDir.deleteRecursively() }
            throw t
        }
    }
}
