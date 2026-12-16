package com.storm.shijuan.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * 漠北本地 ONNX 神经语音推理引擎（自研纯 Kotlin + ONNX Runtime，无 C++ sherpa-onnx 体积开销）：
 *
 * 相比通用推理封装的针对性优化：
 * 1. 按需从 `voices.bin` 随机读取单条 1KB 风格向量并做小容量 LRU 缓存，避免常驻 52MB 内存；
 * 2. 专为手机端中大核调优线程数 + `ALL_OPT` 图优化；
 * 3. 输出音频自动做直流偏置消除、首尾静音裁剪、防爆音柔限幅与 5ms 淡入淡出，直接产出 16-bit PCM 流供 AudioTrack 零间隙播报。
 */
class MobeiLocalOnnxEngine private constructor(
    private val modelDir: File,
    val architecture: ModelArchitecture,
    private val env: OrtEnvironment,
    private val primarySession: OrtSession,
    private val secondaryMaleFile: File?,
    private val threads: Int,
    private val lexicon: MobeiLexicon,
    private val maleLexicon: MobeiLexicon,
    val sampleRate: Int,
    val availableSpeakers: List<LocalSpeaker>,
    // Kokoro params
    private val kokoroSpeakerCount: Int,
    private val styleDim0: Int,
    private val styleDim2: Int,
    private val voicesFile: File?,
    // Piper params
    private val piperNoiseScale: Float,
    private val piperLengthScale: Float,
    private val piperNoiseW: Float,
    private val maleNoiseScale: Float,
    private val maleNoiseW: Float,
    private val primarySessionNumSpeakers: Int,
) : AutoCloseable {

    enum class ModelArchitecture { PIPER_VITS, KOKORO }

    private val maleSessionLock = Any()
    @Volatile
    private var secondaryMaleSession: OrtSession? = null
    @Volatile
    private var closed = false

    val numSpeakers: Int
        get() = availableSpeakers.size

    val isDualGenderCapable: Boolean
        get() = if (architecture == ModelArchitecture.KOKORO) {
            kokoroSpeakerCount >= 60
        } else {
            secondaryMaleFile != null
        }

    data class LocalSpeaker(
        val sid: Int,
        val code: String,
        val displayName: String,
        val desc: String,
        val isMale: Boolean,
    )

    data class PcmResult(
        val samples: ShortArray,
        val sampleRate: Int,
        val inferenceMs: Long,
    ) {
        val durationSec: Float
            get() = if (sampleRate > 0) samples.size.toFloat() / sampleRate.toFloat() else 0f
    }

    private val styleCacheLock = Any()
    private val styleCache = object : LinkedHashMap<Long, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, FloatArray>?): Boolean = size > 96
    }

    fun defaultFemaleSid(): Int =
        availableSpeakers.firstOrNull { !it.isMale }?.sid ?: availableSpeakers.firstOrNull()?.sid ?: 0

    fun defaultMaleSid(): Int =
        availableSpeakers.firstOrNull { it.isMale }?.sid ?: availableSpeakers.firstOrNull()?.sid ?: 0

    fun pickSpeakerForGender(narratorSid: Int, gender: String): Int {
        if (architecture == ModelArchitecture.KOKORO) {
            return pickKokoroSpeakerForGender(narratorSid, gender)
        }
        if (availableSpeakers.size <= 1) {
            return availableSpeakers.firstOrNull()?.sid ?: 0
        }
        return when (gender) {
            "M" -> defaultMaleSid()
            "F" -> defaultFemaleSid()
            else -> if (availableSpeakers.any { it.sid == narratorSid }) narratorSid else defaultFemaleSid()
        }
    }

    fun speakerDisplayName(sid: Int): String =
        availableSpeakers.firstOrNull { it.sid == sid }?.displayName ?: Companion.speakerDisplayName(sid)

    fun synthesizePcm16(
        text: String,
        sid: Int = defaultFemaleSid(),
        speed: Float = 1.0f,
    ): PcmResult {
        val t0 = System.nanoTime()
        val pieces = ArrayList<ShortArray>()
        val gaps = ArrayList<Int>()
        var totalSamples = 0
        runSynthesizeStreaming(text = text, sid = sid, speed = speed) { piece, gapBefore ->
            pieces.add(piece)
            gaps.add(gapBefore)
            totalSamples += gapBefore + piece.size
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        if (pieces.isEmpty()) {
            return PcmResult(ShortArray(0), sampleRate, elapsedMs)
        }
        if (pieces.size == 1 && gaps[0] == 0) {
            return PcmResult(pieces[0], sampleRate, elapsedMs)
        }
        val combined = ShortArray(totalSamples)
        var offset = 0
        for (i in pieces.indices) {
            offset += gaps[i]
            val piece = pieces[i]
            System.arraycopy(piece, 0, combined, offset, piece.size)
            offset += piece.size
        }
        return PcmResult(combined, sampleRate, elapsedMs)
    }

    suspend fun synthesizePcm16Streaming(
        text: String,
        sid: Int = defaultFemaleSid(),
        speed: Float = 1.0f,
        shouldContinue: () -> Boolean = { true },
        onChunkReady: suspend (samples: ShortArray, gapBeforeSamples: Int) -> Unit,
    ) {
        val safeSpeed = speed.coerceIn(0.5f, 2.5f)
        val maxTokens = if (architecture == ModelArchitecture.KOKORO) {
            (styleDim0 - 2).coerceIn(64, 480)
        } else {
            420
        }
        val stammerPieces = splitStammerPieces(text)
        val normalGapSamples = (sampleRate * 0.055f).toInt() // 句块间 55ms 自然呼吸停顿
        val stammerGapSamples = (sampleRate * (0.180f / safeSpeed.coerceIn(0.85f, 1.35f))).toInt()
        var emittedAny = false
        var pendingStammerGap = false
        val firstClauseMin = if (architecture == ModelArchitecture.PIPER_VITS && stammerPieces.size == 1 && text.length > 14) 3 else if (architecture == ModelArchitecture.PIPER_VITS) 6 else 5
        val useMale = architecture == ModelArchitecture.PIPER_VITS && sid == PIPER_MALE_SID && secondaryMaleFile != null
        val activeLex = if (useMale) maleLexicon else lexicon

        for ((pIdx, pieceText) in stammerPieces.withIndex()) {
            if (!shouldContinue()) return
            val chunks = activeLex.tokenizeToChunks(
                rawText = pieceText,
                maxInnerTokens = maxTokens,
                firstClauseMinWords = if (pIdx == 0) firstClauseMin else 6,
            )
            for (chunk in chunks) {
                if (!shouldContinue()) return
                val rawFloat = when (architecture) {
                    ModelArchitecture.KOKORO -> runKokoroChunk(
                        tokens = chunk,
                        sid = sid.coerceIn(0, (kokoroSpeakerCount - 1).coerceAtLeast(0)),
                        speed = safeSpeed,
                    )
                    ModelArchitecture.PIPER_VITS -> runPiperChunk(
                        tokens = chunk,
                        logicalSid = sid,
                        speed = safeSpeed,
                    )
                }
                if (rawFloat.isNotEmpty()) {
                    val processed = postProcessToPcm16(rawFloat, sampleRate)
                    if (processed.isNotEmpty()) {
                        val gap = when {
                            !emittedAny -> 0
                            pendingStammerGap -> stammerGapSamples
                            else -> normalGapSamples
                        }
                        pendingStammerGap = false
                        emittedAny = true
                        onChunkReady(processed, gap)
                    }
                }
            }
            if (pIdx < stammerPieces.lastIndex && emittedAny) {
                pendingStammerGap = true
            }
        }
    }

    private inline fun runSynthesizeStreaming(
        text: String,
        sid: Int,
        speed: Float,
        onChunkReady: (samples: ShortArray, gapBeforeSamples: Int) -> Unit,
    ) {
        val safeSpeed = speed.coerceIn(0.5f, 2.5f)
        val maxTokens = if (architecture == ModelArchitecture.KOKORO) {
            (styleDim0 - 2).coerceIn(64, 480)
        } else {
            420
        }
        val stammerPieces = splitStammerPieces(text)
        val normalGapSamples = (sampleRate * 0.055f).toInt()
        val stammerGapSamples = (sampleRate * (0.180f / safeSpeed.coerceIn(0.85f, 1.35f))).toInt()
        var emittedAny = false
        var pendingStammerGap = false
        val firstClauseMin = if (architecture == ModelArchitecture.PIPER_VITS && stammerPieces.size == 1 && text.length > 14) 3 else if (architecture == ModelArchitecture.PIPER_VITS) 6 else 5
        val useMale = architecture == ModelArchitecture.PIPER_VITS && sid == PIPER_MALE_SID && secondaryMaleFile != null
        val activeLex = if (useMale) maleLexicon else lexicon

        for ((pIdx, pieceText) in stammerPieces.withIndex()) {
            val chunks = activeLex.tokenizeToChunks(
                rawText = pieceText,
                maxInnerTokens = maxTokens,
                firstClauseMinWords = if (pIdx == 0) firstClauseMin else 6,
            )
            for (chunk in chunks) {
                val rawFloat = when (architecture) {
                    ModelArchitecture.KOKORO -> runKokoroChunk(
                        tokens = chunk,
                        sid = sid.coerceIn(0, (kokoroSpeakerCount - 1).coerceAtLeast(0)),
                        speed = safeSpeed,
                    )
                    ModelArchitecture.PIPER_VITS -> runPiperChunk(
                        tokens = chunk,
                        logicalSid = sid,
                        speed = safeSpeed,
                    )
                }
                if (rawFloat.isNotEmpty()) {
                    val processed = postProcessToPcm16(rawFloat, sampleRate)
                    if (processed.isNotEmpty()) {
                        val gap = when {
                            !emittedAny -> 0
                            pendingStammerGap -> stammerGapSamples
                            else -> normalGapSamples
                        }
                        pendingStammerGap = false
                        emittedAny = true
                        onChunkReady(processed, gap)
                    }
                }
            }
            if (pIdx < stammerPieces.lastIndex && emittedAny) {
                pendingStammerGap = true
            }
        }
    }

    private fun getOrLoadMaleSession(): OrtSession? {
        if (closed || secondaryMaleFile == null) return null
        secondaryMaleSession?.let { return it }
        synchronized(maleSessionLock) {
            if (closed) return null
            secondaryMaleSession?.let { return it }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads.coerceIn(1, 6))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            return try {
                env.createSession(secondaryMaleFile.absolutePath, opts).also {
                    secondaryMaleSession = it
                }
            } finally {
                opts.close()
            }
        }
    }

    private fun runPiperChunk(tokens: LongArray, logicalSid: Int, speed: Float): FloatArray {
        val maleSession = if (logicalSid == PIPER_MALE_SID) getOrLoadMaleSession() else null
        val useMaleSession = maleSession != null
        val activeSession = maleSession ?: primarySession
        val inputNames = activeSession.inputNames.toList()
        val xName = inputNames.firstOrNull { it == "input" || it == "x" } ?: inputNames.getOrElse(0) { "input" }
        val lenName = inputNames.firstOrNull { it.contains("length", true) } ?: inputNames.getOrElse(1) { "input_lengths" }
        val scalesName = inputNames.firstOrNull { it.contains("scale", true) } ?: inputNames.getOrElse(2) { "scales" }
        val sidName = inputNames.firstOrNull { it == "sid" }
        val langIdName = inputNames.firstOrNull { it == "langid" }

        val lengthScale = (piperLengthScale / speed).coerceIn(0.35f, 2.5f)
        val activeNoiseScale = if (useMaleSession) maleNoiseScale else piperNoiseScale
        val activeNoiseW = if (useMaleSession) maleNoiseW else piperNoiseW
        val scalesArr = floatArrayOf(activeNoiseScale, lengthScale, activeNoiseW)
        val lenArr = longArrayOf(tokens.size.toLong())
        val modelSid = if (!useMaleSession && primarySessionNumSpeakers > 1) {
            logicalSid.coerceIn(0, primarySessionNumSpeakers - 1).toLong()
        } else {
            0L
        }

        val tX = OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), longArrayOf(1L, tokens.size.toLong()))
        val tLen = OnnxTensor.createTensor(env, LongBuffer.wrap(lenArr), longArrayOf(1L))
        val tScales = OnnxTensor.createTensor(env, FloatBuffer.wrap(scalesArr), longArrayOf(3L))
        var tSid: OnnxTensor? = null
        var tLang: OnnxTensor? = null
        try {
            val inputs = LinkedHashMap<String, OnnxTensor>(5)
            inputs[xName] = tX
            inputs[lenName] = tLen
            inputs[scalesName] = tScales
            if (sidName != null) {
                tSid = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(modelSid)), longArrayOf(1L))
                inputs[sidName] = tSid
            }
            if (langIdName != null) {
                tLang = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1L))
                inputs[langIdName] = tLang
            }
            activeSession.run(inputs).use { results ->
                val outTensor = results[0] as? OnnxTensor ?: return FloatArray(0)
                val fb = outTensor.floatBuffer ?: return FloatArray(0)
                val out = FloatArray(fb.remaining())
                fb.get(out)
                return out
            }
        } finally {
            runCatching { tX.close() }
            runCatching { tLen.close() }
            runCatching { tScales.close() }
            runCatching { tSid?.close() }
            runCatching { tLang?.close() }
        }
    }

    private fun runKokoroChunk(tokens: LongArray, sid: Int, speed: Float): FloatArray {
        val inputNames = primarySession.inputNames.toList()
        val tokenInputName = inputNames.firstOrNull { it.contains("token", true) || it == "x" }
            ?: inputNames.getOrElse(0) { "tokens" }
        val styleInputName = inputNames.firstOrNull { it.contains("style", true) }
            ?: inputNames.getOrElse(1) { "style" }
        val speedInputName = inputNames.firstOrNull { it.contains("speed", true) }
            ?: inputNames.getOrElse(2) { "speed" }

        val innerLen = (tokens.size - 2).coerceIn(0, styleDim0 - 1)
        val styleVec = loadStyleVector(sid, innerLen)
        val speedArr = floatArrayOf(speed)

        OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), longArrayOf(1L, tokens.size.toLong())).use { tTokens ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(styleVec), longArrayOf(1L, styleDim2.toLong())).use { tStyle ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(speedArr), longArrayOf(1L)).use { tSpeed ->
                    val inputs = mapOf(
                        tokenInputName to tTokens,
                        styleInputName to tStyle,
                        speedInputName to tSpeed,
                    )
                    primarySession.run(inputs).use { results ->
                        val outTensor = results[0] as? OnnxTensor ?: return FloatArray(0)
                        val fb = outTensor.floatBuffer ?: return FloatArray(0)
                        val out = FloatArray(fb.remaining())
                        fb.get(out)
                        return out
                    }
                }
            }
        }
    }

    private fun loadStyleVector(sid: Int, innerLen: Int): FloatArray {
        val file = voicesFile ?: error("voices.bin 不存在")
        val cacheKey = (sid.toLong() shl 20) or innerLen.toLong()
        synchronized(styleCacheLock) {
            styleCache[cacheKey]?.let { return it }
        }

        val floatOffset = (sid.toLong() * styleDim0.toLong() + innerLen.toLong()) * styleDim2.toLong()
        val byteOffset = floatOffset * 4L
        val rawBytes = ByteArray(styleDim2 * 4)
        RandomAccessFile(file, "r").use { raf ->
            if (byteOffset + rawBytes.size <= raf.length()) {
                raf.seek(byteOffset)
                raf.readFully(rawBytes)
            }
        }
        val fb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val vec = FloatArray(styleDim2)
        fb.get(vec)

        synchronized(styleCacheLock) {
            styleCache[cacheKey] = vec
        }
        return vec
    }

    override fun close() {
        closed = true
        runCatching { primarySession.close() }
        synchronized(maleSessionLock) {
            runCatching { secondaryMaleSession?.close() }
            secondaryMaleSession = null
        }
    }

    companion object {
        const val PIPER_FEMALE_SID = 0
        const val PIPER_MALE_SID = 1

        const val DEFAULT_FEMALE_SID = 3  // Kokoro zf_001
        const val DEFAULT_FEMALE_DIALOG_SID = 14 // Kokoro zf_021
        const val DEFAULT_MALE_SID = 58   // Kokoro zm_009

        private val STAMMER_SPLIT_REGEX = Regex("""([\u4E00-\u9FFF]{1,2})[、,，]+(?=\1)""")

        internal fun splitStammerPieces(text: String): List<String> {
            val matches = STAMMER_SPLIT_REGEX.findAll(text).toList()
            if (matches.isEmpty()) return listOf(text)
            val out = ArrayList<String>(matches.size + 1)
            var cursor = 0
            for (m in matches) {
                val headWithComma = text.substring(cursor, m.range.first) + m.groupValues[1] + ","
                if (headWithComma.any { MobeiTextNormalizer.isCjk(it) || it.isLetterOrDigit() }) {
                    out.add(headWithComma)
                }
                cursor = m.range.last + 1
            }
            val tail = text.substring(cursor)
            if (tail.isNotBlank()) out.add(tail)
            return out.ifEmpty { listOf(text) }
        }

        val CURATED_SPEAKERS = listOf(
            LocalSpeaker(3, "zf_001", "清荷女声 001", "清晰自然耐听，适合小说旁白", isMale = false),
            LocalSpeaker(14, "zf_021", "温婉女声 021", "温柔柔润，适合言情女生对白", isMale = false),
            LocalSpeaker(22, "zf_036", "明朗女声 036", "清脆有活力，适合轻小说对话", isMale = false),
            LocalSpeaker(37, "zf_070", "知性女声 070", "声线沉稳自然，适合长篇连听", isMale = false),
            LocalSpeaker(58, "zm_009", "朗润男声 009", "清朗流畅，适合青年男主声线", isMale = true),
            LocalSpeaker(60, "zm_011", "沉稳男声 011", "低沉稳健，适合玄幻悬疑叙事", isMale = true),
            LocalSpeaker(77, "zm_050", "播音男声 050", "吐字饱满扎实，适合旁白播音", isMale = true),
            LocalSpeaker(102, "zm_100", "磁性男声 100", "厚实有质感，适合深沉角色", isMale = true),
        )

        val SUXIN_SPEAKER = LocalSpeaker(
            PIPER_FEMALE_SID,
            "zh_en-suxin-light",
            "苏心轻语 极速",
            "CosyVoice3 蒸馏极速女声",
            isMale = false,
        )

        val PIPER_DUAL_SPEAKERS = listOf(
            LocalSpeaker(PIPER_FEMALE_SID, "zh_CN-xiao_ya", "小雅女声 轻亮", "本地高响应女声，适合小说旁白", isMale = false),
            LocalSpeaker(PIPER_MALE_SID, "zh_CN-chaowen", "超文男声 朗润", "本地高响应男声，适合男生对白", isMale = true),
        )

        fun pickSpeakerForGender(narratorSid: Int, gender: String): Int =
            pickKokoroSpeakerForGender(narratorSid, gender)

        private fun pickKokoroSpeakerForGender(narratorSid: Int, gender: String): Int {
            val isNarratorMale = narratorSid in 58..102
            return when (gender) {
                "M" -> if (isNarratorMale) narratorSid else DEFAULT_MALE_SID
                "F" -> when {
                    isNarratorMale -> DEFAULT_FEMALE_SID
                    narratorSid == DEFAULT_FEMALE_SID -> DEFAULT_FEMALE_DIALOG_SID
                    else -> narratorSid
                }
                else -> narratorSid
            }
        }

        fun speakerDisplayName(sid: Int): String =
            CURATED_SPEAKERS.firstOrNull { it.sid == sid }?.displayName
                ?: PIPER_DUAL_SPEAKERS.firstOrNull { it.sid == sid }?.displayName
                ?: "离线音色 #$sid"

        fun open(modelDir: File, threads: Int = defaultThreadCount()): MobeiLocalOnnxEngine {
            val voicesFile = File(modelDir, "voices.bin")
            val tokensFile = File(modelDir, "tokens.txt")

            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads.coerceIn(1, 6))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }

            return if (voicesFile.exists()) {
                require(tokensFile.exists()) { "缺少音素表 tokens.txt" }
                val modelFile = resolveKokoroModelFile(modelDir)
                val zhLexiconFile = File(modelDir, "lexicon-zh.txt")
                val enLexiconFile = File(modelDir, "lexicon-us-en.txt").takeIf { it.exists() }
                require(modelFile.exists()) { "缺少 Kokoro ONNX 模型文件" }
                require(zhLexiconFile.exists()) { "缺少中文词典 lexicon-zh.txt" }

                val lexicon = MobeiLexicon.load(tokensFile, zhLexiconFile, enLexiconFile, isPiper = false)
                val session = env.createSession(modelFile.absolutePath, opts)
                opts.close()

                val meta = session.metadata.customMetadata
                val sampleRate = meta["sample_rate"]?.toIntOrNull() ?: 24000
                val numSpeakers = meta["n_speakers"]?.toIntOrNull() ?: 103
                val styleDims = (meta["style_dim"] ?: "510,1,256")
                    .split(',')
                    .mapNotNull { it.trim().toIntOrNull() }
                val styleDim0 = styleDims.getOrElse(0) { 510 }
                val styleDim2 = styleDims.getOrElse(2) { 256 }

                MobeiLocalOnnxEngine(
                    modelDir = modelDir,
                    architecture = ModelArchitecture.KOKORO,
                    env = env,
                    primarySession = session,
                    secondaryMaleFile = null,
                    threads = threads,
                    lexicon = lexicon,
                    maleLexicon = lexicon,
                    sampleRate = sampleRate,
                    availableSpeakers = CURATED_SPEAKERS,
                    kokoroSpeakerCount = numSpeakers,
                    styleDim0 = styleDim0,
                    styleDim2 = styleDim2,
                    voicesFile = voicesFile,
                    piperNoiseScale = 0f,
                    piperLengthScale = 1f,
                    piperNoiseW = 0f,
                    maleNoiseScale = 0f,
                    maleNoiseW = 0f,
                    primarySessionNumSpeakers = numSpeakers,
                )
            } else {
                val onnxFiles = modelDir.listFiles { f ->
                    f.isFile && f.name.endsWith(".onnx", ignoreCase = true)
                }?.sortedBy { it.name }.orEmpty()
                require(onnxFiles.isNotEmpty()) { "缺少 Piper ONNX 模型文件" }

                val suxinFile = onnxFiles.firstOrNull { it.name.contains("suxin", true) }
                val femaleFile = suxinFile ?: onnxFiles.firstOrNull {
                    it.name.contains("xiao_ya", true) || it.name.contains("female", true) || it.name.contains("huayan", true)
                }
                val maleFile = onnxFiles.firstOrNull {
                    it.name.contains("chaowen", true) || it.name.contains("male", true)
                }

                val primaryFile = femaleFile ?: maleFile ?: onnxFiles.first()
                val secondaryFile = if (femaleFile != null && maleFile != null && maleFile != primaryFile) {
                    maleFile
                } else {
                    null
                }
                val isPrimarySuxin = primaryFile.name.contains("suxin", true)
                val isMaleSuxin = secondaryFile?.name?.contains("suxin", true) == true

                if (isPrimarySuxin && (!tokensFile.exists() || tokensFile.length() < 1200L)) {
                    val suxinJson = File(modelDir, "${primaryFile.name}.json")
                    val generated = MobeiLexicon.parseTokensFromPiperJson(suxinJson)
                    if (generated != null) {
                        tokensFile.writeText(generated, Charsets.UTF_8)
                    }
                }
                require(tokensFile.exists()) { "缺少音素表 tokens.txt" }

                val lexiconFile = File(modelDir, "lexicon.txt")
                require(lexiconFile.exists()) { "缺少中文词典 lexicon.txt" }
                val lexicon = MobeiLexicon.load(
                    tokensFile = tokensFile,
                    zhLexiconFile = lexiconFile,
                    enLexiconFile = null,
                    isPiper = true,
                    groupPadZero = isPrimarySuxin,
                )
                val maleLexicon = lexicon.withGroupPadZero(isMaleSuxin)

                val primarySession = env.createSession(primaryFile.absolutePath, opts)
                opts.close()

                val meta = primarySession.metadata.customMetadata
                val sampleRate = meta["sample_rate"]?.toIntOrNull() ?: 22050
                val nSpeakersMeta = meta["n_speakers"]?.toIntOrNull() ?: 1
                val noiseScale = if (isPrimarySuxin) 0f else (meta["noise_scale"]?.toFloatOrNull() ?: 0.667f)
                val lengthScale = meta["length_scale"]?.toFloatOrNull() ?: 1.0f
                val noiseW = if (isPrimarySuxin) 0f else (meta["noise_w"]?.toFloatOrNull() ?: 0.8f)
                val maleNoiseScale = if (isMaleSuxin) 0f else 0.667f
                val maleNoiseW = if (isMaleSuxin) 0f else 0.8f

                val speakers = when {
                    secondaryFile != null && isPrimarySuxin -> listOf(
                        SUXIN_SPEAKER,
                        PIPER_DUAL_SPEAKERS[1],
                    )
                    secondaryFile != null -> PIPER_DUAL_SPEAKERS
                    isPrimarySuxin -> listOf(SUXIN_SPEAKER)
                    maleFile == primaryFile -> listOf(
                        LocalSpeaker(0, "zh_CN-chaowen", "超文男声 朗润", "本地高响应男声，适合小说朗读", isMale = true)
                    )
                    else -> listOf(
                        LocalSpeaker(0, "zh_CN-xiao_ya", "小雅女声 轻亮", "本地高响应女声，适合小说朗读", isMale = false)
                    )
                }

                MobeiLocalOnnxEngine(
                    modelDir = modelDir,
                    architecture = ModelArchitecture.PIPER_VITS,
                    env = env,
                    primarySession = primarySession,
                    secondaryMaleFile = secondaryFile,
                    threads = threads,
                    lexicon = lexicon,
                    maleLexicon = maleLexicon,
                    sampleRate = sampleRate,
                    availableSpeakers = speakers,
                    kokoroSpeakerCount = 0,
                    styleDim0 = 0,
                    styleDim2 = 0,
                    voicesFile = null,
                    piperNoiseScale = noiseScale,
                    piperLengthScale = lengthScale,
                    piperNoiseW = noiseW,
                    maleNoiseScale = maleNoiseScale,
                    maleNoiseW = maleNoiseW,
                    primarySessionNumSpeakers = nSpeakersMeta,
                )
            }
        }

        private fun resolveKokoroModelFile(dir: File): File {
            val int8 = File(dir, "model.int8.onnx")
            if (int8.exists()) return int8
            return File(dir, "model.onnx")
        }

        private fun defaultThreadCount(): Int {
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
            return minOf(4, maxOf(2, cores / 2))
        }

        internal fun postProcessToPcm16(raw: FloatArray, sampleRate: Int): ShortArray {
            if (raw.isEmpty()) return ShortArray(0)
            // 1. 裁剪首尾多余空白（仅保留约 35ms 缓冲静音，提升连续听书衔接速度）
            val threshold = 0.002f
            val padSamples = (sampleRate * 0.035f).toInt()
            var start = 0
            while (start < raw.size && abs(raw[start]) < threshold) start++
            var end = raw.size - 1
            while (end > start && abs(raw[end]) < threshold) end--

            if (start >= end) return ShortArray(0)
            val sIdx = (start - padSamples).coerceAtLeast(0)
            val eIdx = (end + padSamples).coerceAtMost(raw.size - 1)
            val len = eIdx - sIdx + 1

            // 2. 直流偏置消除
            var sum = 0.0
            for (i in sIdx..eIdx) sum += raw[i]
            val mean = (sum / len).toFloat()

            // 3. 柔限幅 + 5ms 首尾淡入淡出防爆音 -> 转 16-bit PCM
            val fadeSamples = minOf((sampleRate * 0.005f).toInt().coerceAtLeast(1), len / 4)
            val out = ShortArray(len)
            for (i in 0 until len) {
                var v = raw[sIdx + i] - mean
                if (abs(v) > 0.92f) {
                    v = tanh(v.toDouble()).toFloat()
                }
                if (i < fadeSamples) {
                    v *= (i.toFloat() / fadeSamples.toFloat())
                } else if (i >= len - fadeSamples) {
                    v *= ((len - 1 - i).toFloat() / fadeSamples.toFloat())
                }
                val scaled = (v * 32767f).roundToInt().coerceIn(-32768, 32767)
                out[i] = scaled.toShort()
            }
            return out
        }

        fun encodeWavBytes(pcm: ShortArray, sampleRate: Int): ByteArray {
            val dataLen = pcm.size * 2
            val out = ByteArrayOutputStream(44 + dataLen)
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
            hdr.putInt(36 + dataLen)
            hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
            hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
            hdr.putInt(16) // PCM chunk size
            hdr.putShort(1) // PCM format
            hdr.putShort(1) // Mono
            hdr.putInt(sampleRate)
            hdr.putInt(sampleRate * 2) // ByteRate
            hdr.putShort(2) // BlockAlign
            hdr.putShort(16) // BitsPerSample
            hdr.put("data".toByteArray(Charsets.US_ASCII))
            hdr.putInt(dataLen)
            out.write(hdr.array())

            val pcmBuf = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN)
            for (s in pcm) pcmBuf.putShort(s)
            out.write(pcmBuf.array())
            return out.toByteArray()
        }

        fun computePcm16MonoBufferBytes(sampleRate: Int, hwMinBytes: Int): Int {
            val safeRate = sampleRate.coerceAtLeast(8000)
            // 16-bit mono PCM 每帧 2 字节，至少保证 0.5 秒缓冲（= safeRate 字节），并严格按 4 字节边界向上对齐，避免 22050/2=11025 奇数引发 Invalid audio buffer size
            val minHalfSecBytes = safeRate
            val base = if (hwMinBytes > 0) maxOf(hwMinBytes, minHalfSecBytes) else minHalfSecBytes
            return (base + 3) and 3.inv()
        }
    }
}
