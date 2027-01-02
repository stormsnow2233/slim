package com.storm.shijuan.data.tts

import android.content.Context
import android.net.Uri
import android.os.Build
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
import com.storm.shijuan.data.core.DevLog
import com.storm.shijuan.data.core.UpdateManager
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.storage.Store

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

    const val PACK_SUXIN = "suxin"
    const val PACK_XIAOYA = "xiaoya"
    const val PACK_MALE = "male"
    const val PACK_KOKORO = "kokoro"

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

    internal fun modelRootDir(context: Context): File =
        File(context.filesDir, "mobei_onnx")

    fun modelDir(context: Context): File =
        activeDir(modelRootDir(context))

    internal fun activeDir(rootDir: File): File =
        File(rootDir, "active")

    internal fun packsRootDir(rootDir: File): File =
        File(rootDir, "packs")

    internal fun packDir(rootDir: File, packId: String): File =
        File(packsRootDir(rootDir), packId)

    internal fun sharedDir(rootDir: File): File =
        File(rootDir, "shared")

    internal fun sharedLexiconFile(rootDir: File): File =
        File(sharedDir(rootDir), "lexicon.txt")

    fun isModelReady(context: Context): Boolean {
        val dir = modelDir(context)
        return isPiperDir(dir) || isKokoroDir(dir)
    }

    private fun isSuxinModelFile(name: String): Boolean =
        (name.endsWith(".onnx", true) || name.endsWith(".onnx.json", true)) &&
            name.contains("suxin", true)

    private fun isMaleModelFile(name: String): Boolean =
        (name.endsWith(".onnx", true) || name.endsWith(".onnx.json", true)) &&
            (name.contains("chaowen", true) || name.contains("male", true))

    private fun isXiaoYaModelFile(name: String): Boolean =
        (name.endsWith(".onnx", true) || name.endsWith(".onnx.json", true)) &&
            !name.contains("suxin", true) &&
            !name.contains("chaowen", true) &&
            !name.contains("male", true)

    internal fun hasSuxinInDir(dir: File): Boolean {
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) && f.name.contains("suxin", true)
        } == true
    }

    internal fun hasXiaoYaInDir(dir: File): Boolean {
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) &&
                !f.name.contains("suxin", true) &&
                !f.name.contains("chaowen", true) &&
                !f.name.contains("male", true)
        } == true
    }

    internal fun hasMaleInDir(dir: File): Boolean {
        if (isKokoroDir(dir)) return true
        if (!isPiperDir(dir)) return false
        return dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) &&
                (f.name.contains("chaowen", true) || f.name.contains("male", true))
        } == true
    }

    fun hasSuxinVoice(context: Context): Boolean = hasSuxinInDir(modelDir(context))

    fun hasXiaoYaVoice(context: Context): Boolean = hasXiaoYaInDir(modelDir(context))

    fun hasMaleVoice(context: Context): Boolean = hasMaleInDir(modelDir(context))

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

    fun hasSuxinCached(context: Context): Boolean {
        val root = modelRootDir(context)
        ensureLegacyActiveMigrated(root)
        return isPiperPackCached(root, PACK_SUXIN)
    }

    fun hasXiaoYaCached(context: Context): Boolean {
        val root = modelRootDir(context)
        ensureLegacyActiveMigrated(root)
        return isPiperPackCached(root, PACK_XIAOYA)
    }

    fun hasMaleCached(context: Context): Boolean {
        val root = modelRootDir(context)
        ensureLegacyActiveMigrated(root)
        return isPiperPackCached(root, PACK_MALE)
    }

    fun hasKokoroCached(context: Context): Boolean {
        val root = modelRootDir(context)
        ensureLegacyActiveMigrated(root)
        return isKokoroPackCached(root)
    }

    internal fun isPiperPackCached(rootDir: File, packId: String): Boolean {
        val lex = sharedLexiconFile(rootDir)
        if (!lex.isFile || lex.length() <= 1024L) return false
        val dir = packDir(rootDir, packId)
        if (!dir.isDirectory) return false
        val tokensOk = File(dir, "tokens.txt").let { it.isFile && it.length() > 64L }
        val hasOnnx = dir.listFiles()?.any { f ->
            f.isFile && f.name.endsWith(".onnx", true) && f.length() > 1024L
        } == true
        return tokensOk && hasOnnx
    }

    internal fun isKokoroPackCached(rootDir: File): Boolean =
        isKokoroDir(packDir(rootDir, PACK_KOKORO))

    /**
     * 将旧版本仅存放在 `mobei_onnx/active/` 的语音包无痛迁移备份到 `packs/` + `shared/`。
     * 使用硬链接（失败时退化为复制），几乎不占额外存储且幂等。
     */
    internal fun ensureLegacyActiveMigrated(rootDir: File) {
        val active = activeDir(rootDir)
        if (!active.isDirectory) return

        if (isKokoroDir(active)) {
            if (!isKokoroPackCached(rootDir)) {
                val dst = packDir(rootDir, PACK_KOKORO).apply { mkdirs() }
                active.listFiles()?.forEach { f ->
                    if (f.isFile && !f.name.startsWith(".")) {
                        linkOrCopy(f, File(dst, f.name))
                    }
                }
            }
            return
        }

        if (!isPiperDir(active)) return

        val activeLex = File(active, "lexicon.txt")
        val sharedLex = sharedLexiconFile(rootDir)
        if (activeLex.isFile && activeLex.length() > 1024L && (!sharedLex.isFile || sharedLex.length() <= 1024L)) {
            linkOrCopy(activeLex, sharedLex)
        }

        val activeTokens = File(active, "tokens.txt")
        if (!activeTokens.isFile || activeTokens.length() <= 64L) return

        if (hasSuxinInDir(active) && !isPiperPackCached(rootDir, PACK_SUXIN)) {
            val dst = packDir(rootDir, PACK_SUXIN).apply { mkdirs() }
            active.listFiles()?.forEach { f ->
                if (f.isFile && isSuxinModelFile(f.name)) linkOrCopy(f, File(dst, f.name))
            }
            linkOrCopy(activeTokens, File(dst, "tokens.txt"))
        }

        if (hasXiaoYaInDir(active) && !isPiperPackCached(rootDir, PACK_XIAOYA)) {
            val dst = packDir(rootDir, PACK_XIAOYA).apply { mkdirs() }
            active.listFiles()?.forEach { f ->
                if (f.isFile && isXiaoYaModelFile(f.name)) linkOrCopy(f, File(dst, f.name))
            }
            linkOrCopy(activeTokens, File(dst, "tokens.txt"))
        }

        if (hasMaleInDir(active) && !isPiperPackCached(rootDir, PACK_MALE)) {
            val dst = packDir(rootDir, PACK_MALE).apply { mkdirs() }
            active.listFiles()?.forEach { f ->
                if (f.isFile && isMaleModelFile(f.name)) linkOrCopy(f, File(dst, f.name))
            }
            linkOrCopy(activeTokens, File(dst, "tokens.txt"))
        }
    }

    internal fun activateFemalePackInRoot(rootDir: File, packId: String): Boolean {
        if (packId != PACK_SUXIN && packId != PACK_XIAOYA) return false
        ensureLegacyActiveMigrated(rootDir)
        if (!isPiperPackCached(rootDir, packId)) return false

        val active = activeDir(rootDir)
        val keepMale = if (isPiperDir(active)) {
            hasMaleInDir(active) && isPiperPackCached(rootDir, PACK_MALE)
        } else {
            isPiperPackCached(rootDir, PACK_MALE)
        }
        return rebuildActivePiper(rootDir, femalePackId = packId, includeMale = keepMale)
    }

    internal fun activateMalePackInRoot(rootDir: File): Boolean {
        ensureLegacyActiveMigrated(rootDir)
        if (!isPiperPackCached(rootDir, PACK_MALE)) return false

        val active = activeDir(rootDir)
        val currentFemale = when {
            isPiperDir(active) && hasSuxinInDir(active) && isPiperPackCached(rootDir, PACK_SUXIN) -> PACK_SUXIN
            isPiperDir(active) && hasXiaoYaInDir(active) && isPiperPackCached(rootDir, PACK_XIAOYA) -> PACK_XIAOYA
            else -> null
        }
        return rebuildActivePiper(rootDir, femalePackId = currentFemale, includeMale = true)
    }

    internal fun activateKokoroPackInRoot(rootDir: File): Boolean {
        ensureLegacyActiveMigrated(rootDir)
        if (!isKokoroPackCached(rootDir)) return false
        return rebuildActiveKokoro(rootDir)
    }

    /**
     * 零下载即时切换本地已缓存的女声包（苏心 / 小雅），保留已启用的超文男声对白共存。
     */
    fun activateFemalePack(context: Context, packId: String, store: Store? = null): Boolean {
        if (isDownloading) return false
        val appCtx = context.applicationContext
        val root = modelRootDir(appCtx)
        unloadEngine()
        val ok = activateFemalePackInRoot(root, packId)
        if (ok) {
            if (store != null) {
                store.setTtsLocalSpeakerSid(-1)
                store.setTtsEngineMode("local_onnx")
                TtsPlayer.setLocalSpeakerSid(-1, store)
                TtsPlayer.setEngineMode("local_onnx", store)
            }
            statusText = "已切换 ${installedSummary(appCtx)}"
            modelRevision++
        }
        return ok
    }

    /**
     * 零下载即时启用本地已缓存的超文男声包。
     */
    fun activateMalePack(context: Context, store: Store? = null): Boolean {
        if (isDownloading) return false
        val appCtx = context.applicationContext
        val root = modelRootDir(appCtx)
        val hadFemale = hasFemaleVoice(appCtx) && !isKokoroDir(modelDir(appCtx))
        unloadEngine()
        val ok = activateMalePackInRoot(root)
        if (ok) {
            if (store != null && !hadFemale) {
                store.setTtsLocalSpeakerSid(-1)
                store.setTtsEngineMode("local_onnx")
                TtsPlayer.setLocalSpeakerSid(-1, store)
                TtsPlayer.setEngineMode("local_onnx", store)
            }
            statusText = "已启用超文男声"
            modelRevision++
        }
        return ok
    }

    /**
     * 零下载即时切换回本地已缓存的 Kokoro-82M 多音色包。
     */
    fun activateKokoroPack(context: Context, store: Store? = null): Boolean {
        if (isDownloading) return false
        val appCtx = context.applicationContext
        val root = modelRootDir(appCtx)
        unloadEngine()
        val ok = activateKokoroPackInRoot(root)
        if (ok) {
            if (store != null) {
                store.setTtsLocalSpeakerSid(-1)
                store.setTtsEngineMode("local_onnx")
                TtsPlayer.setLocalSpeakerSid(-1, store)
                TtsPlayer.setEngineMode("local_onnx", store)
            }
            statusText = "已切换 ${installedSummary(appCtx)}"
            modelRevision++
        }
        return ok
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

    internal fun installedSizeMbInRoot(rootDir: File): Int {
        ensureLegacyActiveMigrated(rootDir)
        val packs = packsRootDir(rootDir)
        val shared = sharedDir(rootDir)
        val bytes = if (packs.isDirectory || shared.isDirectory) {
            sumDirBytes(packs) + sumDirBytes(shared)
        } else {
            sumDirBytes(activeDir(rootDir))
        }
        return (bytes / (1024L * 1024L)).toInt()
    }

    private fun sumDirBytes(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var total = 0L
        dir.listFiles()?.forEach { f ->
            total += if (f.isDirectory) sumDirBytes(f) else if (f.isFile) f.length() else 0L
        }
        return total
    }

    fun installedSizeMb(context: Context): Int =
        installedSizeMbInRoot(modelRootDir(context))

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
        runCatching { modelRootDir(context).deleteRecursively() }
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
            val rootDir = modelRootDir(appCtx)
            val finalDir = activeDir(rootDir)
            ensureLegacyActiveMigrated(rootDir)
            val stagingDir = File(rootDir, "active_suxin_staging").apply {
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

                val sharedLex = sharedLexiconFile(rootDir)
                val activeLex = File(finalDir, "lexicon.txt")
                val reusableLex = when {
                    sharedLex.isFile && sharedLex.length() > 1024L -> sharedLex
                    activeLex.isFile && activeLex.length() > 1024L && !isKokoroDir(finalDir) -> activeLex
                    else -> null
                }
                val targetLexicon = File(stagingDir, "lexicon.txt")
                if (reusableLex != null) {
                    downloadProgress = 0.94f
                    statusText = "正在复用本地中文词典…"
                    reusableLex.copyTo(targetLexicon, overwrite = true)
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
                installPiperStagingDirToCache(stagingDir, rootDir)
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
            val rootDir = modelRootDir(appCtx)
            val finalDir = activeDir(rootDir)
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
                    extractArchiveSelectively(fis, finalDir, cacheRoot = rootDir)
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
            val rootDir = modelRootDir(appCtx)
            try {
                val input = appCtx.contentResolver.openInputStream(uri)
                    ?: error("无法打开所选文件")
                input.use { stream ->
                    extractArchiveSelectively(stream, activeDir(rootDir), cacheRoot = rootDir)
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

    internal fun extractArchiveSelectively(
        rawStream: InputStream,
        targetDir: File,
        cacheRoot: File? = null,
    ) {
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

            if (cacheRoot != null) {
                if (stagingIsPiper) {
                    installPiperStagingDirToCache(stagingDir, cacheRoot)
                } else {
                    installKokoroStagingDirToCache(stagingDir, cacheRoot)
                }
            } else if (stagingIsPiper) {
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

    internal fun installPiperStagingDirToCache(stagingDir: File, rootDir: File) {
        ensureLegacyActiveMigrated(rootDir)

        val stagingLex = File(stagingDir, "lexicon.txt")
        if (stagingLex.isFile && stagingLex.length() > 1024L) {
            val sharedLex = sharedLexiconFile(rootDir)
            sharedLex.parentFile?.mkdirs()
            stagingLex.copyTo(sharedLex, overwrite = true)
        }

        val stagingTokens = File(stagingDir, "tokens.txt")
        val stagingHasSuxin = hasSuxinInDir(stagingDir)
        val stagingHasXiaoYa = hasXiaoYaInDir(stagingDir)
        val stagingHasMale = hasMaleInDir(stagingDir)

        fun savePackFiles(packId: String, predicate: (String) -> Boolean) {
            val dst = packDir(rootDir, packId)
            if (dst.exists()) dst.deleteRecursively()
            dst.mkdirs()
            stagingDir.listFiles()?.forEach { f ->
                if (f.isFile && predicate(f.name)) {
                    f.copyTo(File(dst, f.name), overwrite = true)
                }
            }
            if (stagingTokens.isFile) {
                stagingTokens.copyTo(File(dst, "tokens.txt"), overwrite = true)
            }
        }

        if (stagingHasSuxin) savePackFiles(PACK_SUXIN, ::isSuxinModelFile)
        if (stagingHasXiaoYa) savePackFiles(PACK_XIAOYA, ::isXiaoYaModelFile)
        if (stagingHasMale) savePackFiles(PACK_MALE, ::isMaleModelFile)

        val active = activeDir(rootDir)
        val prevActivePiper = isPiperDir(active)
        val prevHadMale = prevActivePiper && hasMaleInDir(active)

        val femalePackId = when {
            stagingHasSuxin -> PACK_SUXIN
            stagingHasXiaoYa -> PACK_XIAOYA
            prevActivePiper && hasSuxinInDir(active) && isPiperPackCached(rootDir, PACK_SUXIN) -> PACK_SUXIN
            prevActivePiper && hasXiaoYaInDir(active) && isPiperPackCached(rootDir, PACK_XIAOYA) -> PACK_XIAOYA
            else -> null
        }
        val includeMale = stagingHasMale || (prevHadMale && isPiperPackCached(rootDir, PACK_MALE))

        rebuildActivePiper(rootDir, femalePackId = femalePackId, includeMale = includeMale)
        stagingDir.deleteRecursively()
    }

    internal fun installKokoroStagingDirToCache(stagingDir: File, rootDir: File) {
        ensureLegacyActiveMigrated(rootDir)
        val dst = packDir(rootDir, PACK_KOKORO)
        if (dst.exists()) dst.deleteRecursively()
        dst.parentFile?.mkdirs()
        if (!stagingDir.renameTo(dst)) {
            stagingDir.copyRecursively(dst, overwrite = true)
            stagingDir.deleteRecursively()
        }
        rebuildActiveKokoro(rootDir)
    }

    private fun rebuildActivePiper(
        rootDir: File,
        femalePackId: String?,
        includeMale: Boolean,
    ): Boolean {
        val sharedLex = sharedLexiconFile(rootDir)
        if (!sharedLex.isFile || sharedLex.length() <= 1024L) return false
        val resolvedFemalePackId = femalePackId?.takeIf { isPiperPackCached(rootDir, it) }
        val useMale = includeMale && isPiperPackCached(rootDir, PACK_MALE)
        if (resolvedFemalePackId == null && !useMale) return false

        val active = activeDir(rootDir)
        if (active.exists()) active.deleteRecursively()
        active.mkdirs()

        linkOrCopy(sharedLex, File(active, "lexicon.txt"))

        if (useMale) {
            val maleDir = packDir(rootDir, PACK_MALE)
            maleDir.listFiles()?.forEach { f ->
                if (f.isFile && (isMaleModelFile(f.name) || (resolvedFemalePackId == null && f.name == "tokens.txt"))) {
                    linkOrCopy(f, File(active, f.name))
                }
            }
        }

        if (resolvedFemalePackId != null) {
            val fDir = packDir(rootDir, resolvedFemalePackId)
            fDir.listFiles()?.forEach { f ->
                if (f.isFile && !f.name.startsWith(".")) {
                    linkOrCopy(f, File(active, f.name))
                }
            }
        }

        return isPiperDir(active)
    }

    private fun rebuildActiveKokoro(rootDir: File): Boolean {
        if (!isKokoroPackCached(rootDir)) return false
        val active = activeDir(rootDir)
        if (active.exists()) active.deleteRecursively()
        active.mkdirs()
        packDir(rootDir, PACK_KOKORO).listFiles()?.forEach { f ->
            if (f.isFile && !f.name.startsWith(".")) {
                linkOrCopy(f, File(active, f.name))
            }
        }
        return isKokoroDir(active)
    }

    internal fun linkOrCopy(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        if (dst.exists()) dst.delete()
        val linked = runCatching {
            android.system.Os.link(src.absolutePath, dst.absolutePath)
            dst.exists()
        }.getOrDefault(false) || (
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || Build.VERSION.SDK_INT == 0) &&
                runCatching {
                    java.nio.file.Files.createLink(dst.toPath(), src.toPath())
                    dst.exists()
                }.getOrDefault(false)
            )
        if (!linked) {
            src.copyTo(dst, overwrite = true)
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
