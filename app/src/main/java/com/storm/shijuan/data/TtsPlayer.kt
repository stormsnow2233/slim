package com.storm.shijuan.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * 听书播放器：
 * - 支持两种离线引擎：`local_onnx`（漠北自研纯本地 ONNX 离线推理 + AudioTrack 零间隙播报）、`system`（手机系统 TTS）
 * - 本地 ONNX 引擎内置后台预推演（lookahead）缓存与单核互斥锁，避免并发抢占 CPU
 * - 接入系统级 AudioFocus、耳机拔出暂停与 MediaSession 锁屏/通知栏控制
 * - 支持语速调节、音色切换、上/下一句、定时关闭与读完自动切章
 */
object TtsPlayer {

    var isActive by mutableStateOf(false)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(false)
        private set
    var currentIndex by mutableIntStateOf(0)
        private set
    var totalCount by mutableIntStateOf(0)
        private set
    var currentGender by mutableStateOf("N")
        private set
    var currentText by mutableStateOf("")
        private set
    var bookTitle by mutableStateOf("")
        private set
    var chapterTitle by mutableStateOf("")
        private set
    var speed by mutableFloatStateOf(1.0f)
        private set
    var sleepRemainingMin by mutableIntStateOf(0)
        private set
    var voiceCount by mutableIntStateOf(0)
        private set
    var errorMsg by mutableStateOf("")
        private set
    var autoNextChapter by mutableStateOf(true)
        private set
    var engineMode by mutableStateOf("system")
        private set
    var localSpeakerSid by mutableIntStateOf(-1)
        private set
    var segmentList by mutableStateOf<List<TtsSegment>>(emptyList())
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile
    private var audioTrack: AudioTrack? = null
    private var pcmPlayJob: Job? = null
    private val onnxMutex = Mutex()
    private val localPcmLock = Any()
    private val localPcmCache = object : LinkedHashMap<String, MobeiLocalOnnxEngine.PcmResult>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MobeiLocalOnnxEngine.PcmResult>?): Boolean = size > 8
    }
    private var segments: List<TtsSegment> = emptyList()
    private var activeChapterKey: String = ""
    private var activeStore: Store? = null
    private var activeUtteranceId: String = ""
    private var speakGeneration: Long = 0L
    private var consecutiveEmptyLocalSegments = 0
    private var failedLocalRevision: Int = -1
    private var onChapterFinished: (() -> Unit)? = null
    private var loadJob: Job? = null
    private var synthJob: Job? = null
    private var prefetchJob: Job? = null
    private var sleepJob: Job? = null
    private var statsTickerJob: Job? = null
    private var watchdogRunnable: Runnable? = null

    private fun ensureBackgroundStatsTicker(ctx: Context) {
        if (statsTickerJob?.isActive == true) return
        val appCtx = ctx.applicationContext
        statsTickerJob = scope.launch(Dispatchers.IO) {
            while (this@TtsPlayer.isActive) {
                delay(15_000L)
                if (isPlaying && !ReadingStatsStore.isReaderForeground.get()) {
                    ReadingStatsStore.recordReadingSeconds(
                        context = appCtx,
                        deltaSeconds = 15L,
                        bookId = bookTitle,
                        bookTitle = bookTitle,
                        isComic = false,
                        forceWidgetRefresh = false,
                    )
                }
            }
        }
    }
    @Volatile private var utteranceStarted = false

    private var narratorVoice: Voice? = null
    private var maleVoice: Voice? = null
    private var femaleVoice: Voice? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var pausedByAudioFocus = false
    private var noisyReceiverRegistered = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    pausedByAudioFocus = false
                    if (isPlaying) pauseFromMediaSession()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    if (isPlaying) {
                        pausedByAudioFocus = true
                        pauseFromMediaSession()
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (pausedByAudioFocus && isActive && !isPlaying) {
                        pausedByAudioFocus = false
                        resumeFromMediaSession()
                    }
                }
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlaying) {
                pauseFromMediaSession()
            }
        }
    }

    private fun requestSystemAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
                .build()
                .also { audioFocusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
        if (!noisyReceiverRegistered) {
            runCatching {
                ctx.registerReceiver(becomingNoisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
                noisyReceiverRegistered = true
            }
        }
    }

    private fun abandonSystemAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
            } else {
                @Suppress("DEPRECATION")
                runCatching { am.abandonAudioFocus(audioFocusListener) }
            }
        }
        if (noisyReceiverRegistered) {
            runCatching { ctx.unregisterReceiver(becomingNoisyReceiver) }
            noisyReceiverRegistered = false
        }
        pausedByAudioFocus = false
    }

    fun startChapter(
        context: Context,
        chapterKey: String,
        paragraphs: List<String>,
        store: Store,
        bookTitle: String = "",
        chapterTitle: String = "",
        onFinished: () -> Unit,
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        loadJob?.cancel()
        stopSpeakingOnly()
        isActive = true
        isLoading = true
        isBuffering = false
        isPlaying = false
        errorMsg = ""
        consecutiveEmptyLocalSegments = 0
        failedLocalRevision = -1
        this.bookTitle = bookTitle
        this.chapterTitle = chapterTitle
        speed = store.ttsSpeed()
        engineMode = store.ttsEngineMode()
        localSpeakerSid = store.ttsLocalSpeakerSid()
        activeChapterKey = chapterKey
        activeStore = store
        onChapterFinished = onFinished
        ensureBackgroundStatsTicker(appCtx)

        loadJob = scope.launch {
            val split = withContext(Dispatchers.IO) {
                TtsRoleSplitter.splitByRules(paragraphs)
            }
            if (split.isEmpty()) {
                isLoading = false
                errorMsg = "本章暂无可朗读文本"
                return@launch
            }
            segments = split
            segmentList = split
            totalCount = split.size
            currentIndex = store.loadTtsProgress(chapterKey).coerceIn(0, split.lastIndex)
            DevLog.d("TTS", "startChapter key=$chapterKey mode=$engineMode localSid=$localSpeakerSid segments=${split.size} resumeIndex=$currentIndex")
            if (engineMode == "local_onnx") {
                isLoading = false
                isPlaying = true
                speakCurrent()
            } else {
                ensureTts(appCtx) { ok ->
                    isLoading = false
                    if (!ok) {
                        errorMsg = "系统语音引擎初始化失败，请检查手机 TTS 设置"
                        isPlaying = false
                    } else {
                        isPlaying = true
                        speakCurrent()
                    }
                }
            }
        }
    }

    fun setEngineMode(mode: String, store: Store) {
        val normalized = if (mode == "local_onnx") "local_onnx" else "system"
        MobeiLocalOnnxEngine.toneStyle = store.ttsToneStyle()
        failedLocalRevision = -1
        if (engineMode == normalized) return
        engineMode = normalized
        store.setTtsEngineMode(normalized)
        if (isPlaying && segments.isNotEmpty()) {
            speakCurrent()
        }
    }

    fun setLocalSpeakerSid(sid: Int, store: Store) {
        failedLocalRevision = -1
        if (localSpeakerSid == sid) return
        localSpeakerSid = sid
        store.setTtsLocalSpeakerSid(sid)
        synchronized(localPcmLock) { localPcmCache.clear() }
        if (isPlaying && segments.isNotEmpty() && engineMode == "local_onnx") {
            speakCurrent()
        }
    }

    fun setToneStyle(style: String, store: Store) {
        val normalized = when (style) {
            "calm", "expressive" -> style
            else -> "natural"
        }
        store.setTtsToneStyle(normalized)
        MobeiLocalOnnxEngine.toneStyle = normalized
        synchronized(localPcmLock) { localPcmCache.clear() }
        if (isPlaying && segments.isNotEmpty() && engineMode == "local_onnx") {
            speakCurrent()
        }
    }

    fun previewLocalVoice(
        context: Context,
        sid: Int,
        store: Store,
        sampleText: String = "春风拂过书页，拾卷伴你静心阅读。",
        onDone: (Result<Unit>) -> Unit,
    ) {
        val appCtx = context.applicationContext
        MobeiLocalOnnxEngine.toneStyle = store.ttsToneStyle()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val engine = MobeiModelManager.getOrLoadEngine(appCtx) ?: error("本地 ONNX 引擎未就绪")
                    val pcm = onnxMutex.withLock {
                        engine.synthesizePcm16(sampleText, sid = sid, speed = store.ttsSpeed().coerceIn(0.6f, 2.0f))
                    }
                    check(pcm.samples.isNotEmpty()) { "试听合成结果为空" }
                    val minBuf = AudioTrack.getMinBufferSize(
                        pcm.sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    ).coerceAtLeast(4096)
                    val byteLen = pcm.samples.size * 2
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(pcm.sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .setBufferSizeInBytes(maxOf(minBuf, byteLen))
                        .build()
                    try {
                        track.write(pcm.samples, 0, pcm.samples.size)
                        track.play()
                        val durationMs = (pcm.samples.size * 1000L / pcm.sampleRate.coerceAtLeast(8000)) + 160L
                        kotlinx.coroutines.delay(durationMs)
                    } finally {
                        runCatching { track.stop() }
                        runCatching { track.release() }
                    }
                }
            }
            onDone(result)
        }
    }

    private fun ensureTts(context: Context, onReady: (Boolean) -> Unit) {
        if (tts != null && ttsReady) {
            onReady(true)
            return
        }
        runCatching { tts?.shutdown() }
        ttsReady = false
        tts = TextToSpeech(context) { status ->
            mainHandler.post {
                if (status != TextToSpeech.SUCCESS) {
                    ttsReady = false
                    onReady(false)
                    return@post
                }
                val engine = tts ?: run { onReady(false); return@post }
                val langRes = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                val finalLangRes = if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale.CHINESE)
                } else {
                    langRes
                }
                if (finalLangRes == TextToSpeech.LANG_MISSING_DATA || finalLangRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    ttsReady = false
                    errorMsg = "系统 TTS 引擎缺少中文语音包，请在系统「无障碍/文字转语音」设置中下载中文语音"
                    DevLog.e("TTS", "缺少中文语音包 langRes=$finalLangRes")
                    onReady(false)
                    return@post
                }
                assignVoices(engine)
                DevLog.d("TTS", "引擎就绪 zhVoices=$voiceCount narrator=${narratorVoice?.name} male=${maleVoice?.name} female=${femaleVoice?.name}")
                runCatching {
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId == null || !utteranceId.startsWith(activeUtteranceId) || activeUtteranceId.isEmpty()) return
                        utteranceStarted = true
                        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                    }
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != activeUtteranceId) return
                        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                        mainHandler.post {
                            if (!isPlaying) return@post
                            if (currentIndex + 1 < segments.size) {
                                currentIndex++
                                speakCurrent()
                            } else {
                                activeStore?.saveTtsProgress(activeChapterKey, 0)
                                isPlaying = false
                                if (autoNextChapter) {
                                    onChapterFinished?.invoke()
                                }
                            }
                        }
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId != activeUtteranceId) return
                        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                        mainHandler.post {
                            if (!isPlaying) return@post
                            if (currentIndex + 1 < segments.size) {
                                currentIndex++
                                speakCurrent()
                            } else {
                                isPlaying = false
                            }
                        }
                    }
                })
                ttsReady = true
                onReady(true)
            }
        }
    }

    private fun assignVoices(engine: TextToSpeech) {
        val zhVoices = runCatching {
            engine.voices
                ?.filter { it.locale?.language?.startsWith("zh", ignoreCase = true) == true }
                .orEmpty()
        }.getOrDefault(emptyList())
        voiceCount = zhVoices.size
        if (zhVoices.size >= 2) {
            val females = zhVoices.filter {
                val n = it.name.lowercase()
                n.contains("female") || n.contains("xiaoxiao") || n.contains("xiaoyi") ||
                    n.contains("woman") || n.contains("girl") || n.contains("-f") || n.contains("_f")
            }
            val males = zhVoices.filter {
                val n = it.name.lowercase()
                n.contains("male") && !n.contains("female") || n.contains("yunxi") ||
                    n.contains("yunjian") || n.contains("man") || n.contains("-m") || n.contains("_m")
            }
            narratorVoice = zhVoices.firstOrNull()
            femaleVoice = females.firstOrNull() ?: zhVoices.getOrNull(1) ?: narratorVoice
            maleVoice = males.firstOrNull() ?: zhVoices.firstOrNull { it != femaleVoice } ?: narratorVoice
        } else {
            narratorVoice = zhVoices.firstOrNull()
            maleVoice = narratorVoice
            femaleVoice = narratorVoice
        }
    }

    private fun formatLocalLoadFallbackMessage(): String {
        val raw = MobeiModelManager.lastLoadError.trim()
        if (raw.isBlank()) return "本地 ONNX 语音模型未就绪，已自动回退系统语音"
        val brief = raw.replace('\n', ' ').trim().take(72)
        return "本地语音加载失败（$brief），已自动回退系统语音"
    }

    private fun speakCurrent() {
        val seg = segments.getOrNull(currentIndex) ?: return
        currentGender = seg.gender
        currentText = seg.text
        val localRevision = MobeiModelManager.modelRevision
        val reuseLocalFallbackNotice = engineMode == "local_onnx" && failedLocalRevision == localRevision
        if (!reuseLocalFallbackNotice) {
            errorMsg = ""
        }
        activeStore?.saveTtsProgress(activeChapterKey, currentIndex)
        requestSystemAudioFocus()
        TtsMediaService.sync(appContext)
        val gen = ++speakGeneration
        synthJob?.cancel()
        prefetchJob?.cancel()
        releaseAudioTrack()
        runCatching { tts?.stop() }

        if (engineMode == "local_onnx") {
            if (reuseLocalFallbackNotice) {
                if (errorMsg.isBlank()) errorMsg = formatLocalLoadFallbackMessage()
                speakWithSystemTts(seg)
                return
            }
            val ctx = appContext
            if (ctx != null) {
                speakWithLocalOnnx(ctx, seg, gen, localRevision)
                return
            }
        }
        speakWithSystemTts(seg)
    }

    private fun speakWithLocalOnnx(ctx: Context, seg: TtsSegment, gen: Long, revisionSnapshot: Int) {
        isBuffering = true
        synthJob = scope.launch {
            val engine = withContext(Dispatchers.IO) {
                MobeiModelManager.getOrLoadEngine(ctx)
            }
            if (!isPlaying || gen != speakGeneration) return@launch
            if (engine == null) {
                isBuffering = false
                failedLocalRevision = revisionSnapshot
                errorMsg = formatLocalLoadFallbackMessage()
                speakWithSystemTts(seg)
                return@launch
            }
            failedLocalRevision = -1

            val baseSid = if (localSpeakerSid >= 0) localSpeakerSid else engine.defaultFemaleSid()
            val targetSid = engine.pickSpeakerForGender(baseSid, seg.gender)
            val effectiveSpeed = expressiveSpeedForSegment(speed, seg)
            val nextSeg = segments.getOrNull(currentIndex + 1)
            val tailPauseMs = computeTailPauseMs(seg, nextSeg, speed)
            val cacheKey = localPcmCacheKey(seg.text, targetSid, effectiveSpeed)
            val cached = synchronized(localPcmLock) { localPcmCache[cacheKey] }

            if (cached != null) {
                isBuffering = false
                if (cached.samples.isEmpty()) {
                    handleEmptyLocalSegment(seg)
                } else {
                    consecutiveEmptyLocalSegments = 0
                    playPcm16(cached, gen, tailPauseMs)
                    prefetchLocalUpcoming(ctx, currentIndex + 1, gen)
                }
                return@launch
            }

            val channel = Channel<Pair<ShortArray, Int>>(Channel.UNLIMITED)
            var playStarted = false
            val allPieces = ArrayList<ShortArray>()
            val allGaps = ArrayList<Int>()
            var totalSamples = 0
            val tStart = System.nanoTime()

            val res = withContext(Dispatchers.IO) {
                runCatching {
                    onnxMutex.withLock {
                        if (!isPlaying || gen != speakGeneration) {
                            throw CancellationException("playback cancelled")
                        }
                        engine.synthesizePcm16Streaming(
                            text = seg.text,
                            sid = targetSid,
                            speed = effectiveSpeed,
                            shouldContinue = { isPlaying && gen == speakGeneration },
                        ) { piece, gapBefore ->
                            allPieces.add(piece)
                            allGaps.add(gapBefore)
                            totalSamples += gapBefore + piece.size
                            channel.trySend(piece to gapBefore)
                            if (!playStarted) {
                                playStarted = true
                                engine.warmupSecondaryMaleSessionAsync()
                                withContext(Dispatchers.Main.immediate) {
                                    if (isPlaying && gen == speakGeneration) {
                                        isBuffering = false
                                        playPcm16Stream(channel, engine.sampleRate, gen, tailPauseMs)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val synthErr = res.exceptionOrNull()
            channel.close(synthErr?.let { it as? CancellationException ?: CancellationException("synth failed: ${it.message}") })
            if (!isPlaying || gen != speakGeneration) return@launch
            isBuffering = false

            res.onSuccess {
                if (allPieces.isEmpty()) {
                    handleEmptyLocalSegment(seg)
                } else {
                    consecutiveEmptyLocalSegments = 0
                    val combined = if (allPieces.size == 1 && allGaps[0] == 0) {
                        allPieces[0]
                    } else {
                        ShortArray(totalSamples).also { out ->
                            var off = 0
                            for (i in allPieces.indices) {
                                off += allGaps[i]
                                System.arraycopy(allPieces[i], 0, out, off, allPieces[i].size)
                                off += allPieces[i].size
                            }
                        }
                    }
                    val elapsedMs = (System.nanoTime() - tStart) / 1_000_000L
                    synchronized(localPcmLock) {
                        localPcmCache[cacheKey] = MobeiLocalOnnxEngine.PcmResult(combined, engine.sampleRate, elapsedMs)
                    }
                    prefetchLocalUpcoming(ctx, currentIndex + 1, gen)
                }
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                releaseAudioTrack()
                DevLog.e("MobeiOnnx", "本地 ONNX 合成失败，回退系统语音: ${err.message}")
                errorMsg = "本地推理异常，已切回系统语音"
                speakWithSystemTts(seg)
            }
        }
    }

    private fun expressiveSpeedForSegment(baseSpeed: Float, seg: TtsSegment): Float =
        MobeiLocalOnnxEngine.expressiveSpeed(baseSpeed, seg)

    private fun computeTailPauseMs(curr: TtsSegment, next: TtsSegment?, baseSpeed: Float): Int =
        MobeiLocalOnnxEngine.recommendedPauseMs(curr, next, baseSpeed)

    private fun handleEmptyLocalSegment(seg: TtsSegment) {
        if (seg.text.any { it.isLetterOrDigit() }) {
            consecutiveEmptyLocalSegments++
        }
        if (consecutiveEmptyLocalSegments >= 3) {
            DevLog.e("MobeiOnnx", "连续 $consecutiveEmptyLocalSegments 句本地推理输出为空，回退系统语音")
            errorMsg = "本地语音未能合成有效音频，已自动切回系统语音"
            speakWithSystemTts(seg)
        } else {
            advanceToNextSegment()
        }
    }

    private fun localPcmCacheKey(text: String, sid: Int, speedVal: Float): String =
        "$sid|${"%.3f".format(Locale.US, speedVal)}|${MobeiModelManager.modelRevision}|${text.hashCode()}|${text.length}"

    private fun synthesizeLocalSegmentCached(
        text: String,
        sid: Int,
        speedVal: Float,
        engine: MobeiLocalOnnxEngine,
    ): MobeiLocalOnnxEngine.PcmResult {
        val key = localPcmCacheKey(text, sid, speedVal)
        synchronized(localPcmLock) {
            localPcmCache[key]?.let { return it }
        }
        val out = engine.synthesizePcm16(text, sid = sid, speed = speedVal)
        synchronized(localPcmLock) {
            localPcmCache[key] = out
        }
        return out
    }

    private fun playPcm16(pcm: MobeiLocalOnnxEngine.PcmResult, gen: Long, tailPauseMs: Int = 120) {
        val ch = Channel<Pair<ShortArray, Int>>(1)
        ch.trySend(pcm.samples to 0)
        ch.close()
        playPcm16Stream(ch, pcm.sampleRate, gen, tailPauseMs)
    }

    private fun playPcm16Stream(
        channel: Channel<Pair<ShortArray, Int>>,
        sampleRate: Int,
        gen: Long,
        tailPauseMs: Int = 120,
    ) {
        releaseAudioTrack()
        pcmPlayJob = scope.launch(Dispatchers.IO) {
            var track: AudioTrack? = null
            try {
                val rawMin = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                val minBuf = MobeiLocalOnnxEngine.computePcm16MonoBufferBytes(sampleRate, rawMin)
                val built = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (built.state != AudioTrack.STATE_INITIALIZED) {
                    runCatching { built.release() }
                    throw IllegalStateException("AudioTrack 未初始化 (state=${built.state}, buf=$minBuf, sr=$sampleRate)")
                }

                synchronized(localPcmLock) {
                    if (!isPlaying || gen != speakGeneration) {
                        runCatching { built.release() }
                        return@launch
                    }
                    audioTrack = built
                    track = built
                }

                built.play()
                var writtenFrames = 0
                val chunkSize = 2048
                var aborted = false

                for ((piece, gapBefore) in channel) {
                    if (!isActive || !isPlaying || gen != speakGeneration) {
                        aborted = true
                        break
                    }
                    if (gapBefore > 0) {
                        val silence = ShortArray(gapBefore)
                        val sw = built.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING)
                        if (sw < 0) {
                            throw IllegalStateException("AudioTrack.write(gap) 失败 ($sw)")
                        }
                        if (sw > 0) writtenFrames += sw
                    }
                    var offset = 0
                    while (offset < piece.size && isActive && isPlaying && gen == speakGeneration) {
                        val count = minOf(chunkSize, piece.size - offset)
                        val written = built.write(piece, offset, count, AudioTrack.WRITE_BLOCKING)
                        if (written < 0) {
                            throw IllegalStateException("AudioTrack.write 失败 ($written)")
                        }
                        if (written == 0) {
                            aborted = true
                            break
                        }
                        offset += written
                        writtenFrames += written
                    }
                    if (aborted) break
                }

                // 按句末语气、段尾与对话切换写入自然呼吸停顿并等待播放指针走完总帧数
                if (!aborted && writtenFrames > 0 && isActive && isPlaying && gen == speakGeneration) {
                    val tailSamples = ((sampleRate * tailPauseMs) / 1000).coerceAtLeast(256)
                    val tailZero = ShortArray(tailSamples)
                    val tw = runCatching { built.write(tailZero, 0, tailZero.size, AudioTrack.WRITE_BLOCKING) }.getOrDefault(0)
                    if (tw > 0) writtenFrames += tw
                    val deadlineMs = System.currentTimeMillis() + tailPauseMs + 600L
                    while (isActive && isPlaying && gen == speakGeneration &&
                        runCatching { built.playbackHeadPosition }.getOrDefault(writtenFrames) < writtenFrames &&
                        System.currentTimeMillis() < deadlineMs
                    ) {
                        delay(15L)
                    }
                }

                val finishedNormally = !aborted && isActive && isPlaying && gen == speakGeneration
                if (finishedNormally) {
                    withContext(Dispatchers.Main.immediate) {
                        if (isPlaying && gen == speakGeneration) {
                            advanceToNextSegment()
                        }
                    }
                }
            } catch (_: CancellationException) {
                // 正常取消不推进章节
            } catch (t: Throwable) {
                DevLog.e("MobeiOnnx", "AudioTrack 播放异常: ${t.message}")
                withContext(Dispatchers.Main.immediate) {
                    if (isPlaying && gen == speakGeneration) {
                        isBuffering = false
                        synthJob?.cancel()
                        prefetchJob?.cancel()
                        val failedSeg = segments.getOrNull(currentIndex)
                        if (failedSeg != null) {
                            errorMsg = "本地音频播放失败，已切回系统语音"
                            speakWithSystemTts(failedSeg)
                        } else {
                            errorMsg = "本地音频播放异常：${t.message ?: "未知错误"}"
                            isPlaying = false
                            TtsMediaService.sync(appContext)
                        }
                    }
                }
            } finally {
                val toRelease = track
                if (toRelease != null) {
                    synchronized(localPcmLock) {
                        if (audioTrack === toRelease) audioTrack = null
                    }
                    runCatching { toRelease.pause() }
                    runCatching { toRelease.flush() }
                    runCatching { toRelease.release() }
                }
            }
        }
    }

    private fun prefetchLocalUpcoming(ctx: Context, startIdx: Int, gen: Long) {
        prefetchJob?.cancel()
        prefetchJob = scope.launch(Dispatchers.IO) {
            val engine = MobeiModelManager.getOrLoadEngine(ctx) ?: return@launch
            val baseSid = if (localSpeakerSid >= 0) localSpeakerSid else engine.defaultFemaleSid()
            for (offset in 0..1) {
                if (!isActive || !isPlaying || gen != speakGeneration) break
                val nextSeg = segments.getOrNull(startIdx + offset) ?: break
                val targetSid = engine.pickSpeakerForGender(baseSid, nextSeg.gender)
                val effectiveSpeed = expressiveSpeedForSegment(speed, nextSeg)
                val key = localPcmCacheKey(nextSeg.text, targetSid, effectiveSpeed)
                val hit = synchronized(localPcmLock) { localPcmCache.containsKey(key) }
                if (!hit) {
                    runCatching {
                        onnxMutex.withLock {
                            if (isActive && isPlaying && gen == speakGeneration) {
                                synthesizeLocalSegmentCached(nextSeg.text, targetSid, effectiveSpeed, engine)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun advanceToNextSegment() {
        if (!isPlaying) return
        if (currentIndex + 1 < segments.size) {
            currentIndex++
            speakCurrent()
        } else {
            activeStore?.saveTtsProgress(activeChapterKey, 0)
            isPlaying = false
            if (autoNextChapter) {
                onChapterFinished?.invoke()
            }
        }
    }

    private fun speakWithSystemTts(seg: TtsSegment) {
        val ctx = appContext
        val engine = tts
        if (engine == null || !ttsReady) {
            if (ctx != null) {
                ensureTts(ctx) { ok ->
                    if (ok && isPlaying) {
                        speakWithSystemTts(seg)
                    } else if (!ok) {
                        isPlaying = false
                        errorMsg = "本地系统语音不可用，请检查手机 TTS 设置"
                    }
                }
            }
            return
        }
        engine.setSpeechRate(speed)

        val targetVoice = when (seg.gender) {
            "M" -> maleVoice
            "F" -> femaleVoice
            else -> narratorVoice
        }
        val hasDistinctVoices = voiceCount >= 2 && maleVoice != femaleVoice
        if (targetVoice != null) {
            runCatching { engine.voice = targetVoice }
        }
        val basePitch = if (hasDistinctVoices) {
            when (seg.gender) {
                "M" -> 0.96f
                "F" -> 1.05f
                else -> 1.00f
            }
        } else {
            when (seg.gender) {
                "M" -> 0.86f
                "F" -> 1.15f
                else -> 1.00f
            }
        }

        val clauses = splitExpressiveClauses(seg.text)
        val id = UUID.randomUUID().toString()
        activeUtteranceId = id
        utteranceStarted = false
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        val wd = Runnable {
            if (isPlaying && activeUtteranceId == id && !utteranceStarted) {
                isPlaying = false
                errorMsg = if (voiceCount == 0) {
                    "系统 TTS 未提供中文音色（可用中文音色 0 个），请安装中文语音引擎或语音包"
                } else {
                    "系统 TTS 引擎无响应，请检查系统语音设置"
                }
                DevLog.e("TTS", "起播看门狗超时: $errorMsg")
            }
        }
        watchdogRunnable = wd
        mainHandler.postDelayed(wd, 4000L)

        var speakOk = true
        clauses.forEachIndexed { idx, clause ->
            val isFirst = idx == 0
            val isLast = idx == clauses.lastIndex
            val (pitchDelta, rateMul, pauseMs) = prosodyForClause(clause, seg.gender != "N")
            engine.setPitch((basePitch + pitchDelta).coerceIn(0.65f, 1.45f))
            engine.setSpeechRate((speed * rateMul).coerceIn(0.5f, 2.5f))
            val queueMode = if (isFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uttId = if (isLast) id else "${id}_p$idx"
            val res = engine.speak(clause, queueMode, null, uttId)
            if (res != TextToSpeech.SUCCESS) {
                speakOk = false
                return@forEachIndexed
            }
            if (!isLast && pauseMs > 0L) {
                engine.playSilentUtterance(pauseMs, TextToSpeech.QUEUE_ADD, "${id}_s$idx")
            }
        }
        if (!speakOk) {
            mainHandler.removeCallbacks(wd)
            isPlaying = false
            errorMsg = "系统语音播报失败，请检查系统 TTS 设置"
        }
    }

    fun togglePause() {
        if (!isActive || segments.isEmpty()) return
        if (isPlaying) {
            pauseFromMediaSession()
        } else {
            resumeFromMediaSession()
        }
    }

    fun pauseFromMediaSession() {
        if (!isActive) return
        if (isPlaying) {
            isPlaying = false
            stopSpeakingOnly()
            TtsMediaService.sync(appContext)
        }
    }

    fun resumeFromMediaSession() {
        if (!isActive || segments.isEmpty()) return
        if (!isPlaying) {
            pausedByAudioFocus = false
            isPlaying = true
            speakCurrent()
        }
    }

    fun prevSegment() {
        if (segments.isEmpty()) return
        consecutiveEmptyLocalSegments = 0
        currentIndex = (currentIndex - 1).coerceAtLeast(0)
        if (isPlaying) speakCurrent() else {
            currentGender = segments[currentIndex].gender
            currentText = segments[currentIndex].text
            TtsMediaService.sync(appContext)
        }
    }

    fun nextSegment() {
        if (segments.isEmpty()) return
        consecutiveEmptyLocalSegments = 0
        if (currentIndex + 1 < segments.size) {
            currentIndex++
            if (isPlaying) speakCurrent() else {
                currentGender = segments[currentIndex].gender
                currentText = segments[currentIndex].text
                TtsMediaService.sync(appContext)
            }
        } else {
            isPlaying = false
            TtsMediaService.sync(appContext)
            onChapterFinished?.invoke()
        }
    }

    fun seekTo(index: Int) {
        if (segments.isEmpty()) return
        consecutiveEmptyLocalSegments = 0
        currentIndex = index.coerceIn(0, segments.lastIndex)
        if (!isPlaying) isPlaying = true
        speakCurrent()
    }

    fun cycleSpeed(store: Store) {
        val steps = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.85f)
        val idx = steps.indexOfFirst { kotlin.math.abs(it - speed) < 0.05f }
        speed = steps[(idx + 1) % steps.size]
        store.setTtsSpeed(speed)
        if (isPlaying) speakCurrent()
    }

    fun toggleReadOrder() {
        autoNextChapter = !autoNextChapter
    }

    fun cycleSleepTimer() {
        val options = listOf(0, 15, 30, 60)
        val idx = options.indexOf(sleepRemainingMin)
        val next = options[(idx + 1) % options.size]
        sleepRemainingMin = next
        sleepJob?.cancel()
        if (next > 0) {
            sleepJob = scope.launch {
                while (sleepRemainingMin > 0) {
                    delay(60_000L)
                    sleepRemainingMin = (sleepRemainingMin - 1).coerceAtLeast(0)
                    if (sleepRemainingMin == 0) {
                        if (isPlaying) togglePause()
                    }
                }
            }
        }
    }

    fun activeVoiceLabel(context: Context): String = when (engineMode) {
        "local_onnx" -> {
            val speakers = MobeiModelManager.availableLocalSpeakers(context)
            if (localSpeakerSid >= 0) {
                speakers.firstOrNull { it.sid == localSpeakerSid }?.displayName?.substringBefore(" ")
                    ?: MobeiLocalOnnxEngine.speakerDisplayName(localSpeakerSid).substringBefore(" ")
            } else {
                val dir = MobeiModelManager.modelDir(context)
                when {
                    MobeiModelManager.isKokoroDir(dir) -> "清荷女声"
                    MobeiModelManager.hasSuxinVoice(context) -> "苏心轻语"
                    MobeiModelManager.hasMaleVoice(context) && !MobeiModelManager.hasFemaleVoice(context) -> "超文男声"
                    MobeiModelManager.isModelReady(context) -> "小雅女声"
                    else -> "离线模型"
                }
            }
        }
        else -> "系统语音"
    }

    private fun releaseAudioTrack() {
        pcmPlayJob?.cancel()
        pcmPlayJob = null
        val at = synchronized(localPcmLock) {
            val prev = audioTrack
            audioTrack = null
            prev
        }
        if (at != null) {
            runCatching { at.pause() }
            runCatching { at.flush() }
            runCatching { at.release() }
        }
    }

    private fun stopSpeakingOnly() {
        speakGeneration++
        synthJob?.cancel()
        prefetchJob?.cancel()
        isBuffering = false
        releaseAudioTrack()
        activeUtteranceId = ""
        utteranceStarted = false
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        runCatching { tts?.stop() }
    }

    private fun splitExpressiveClauses(text: String): List<String> {
        val raw = text.trim()
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in raw) {
            sb.append(ch)
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '；' || ch == ';') {
                val part = sb.toString().trim()
                if (part.isNotEmpty()) out.add(part)
                sb.setLength(0)
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out.ifEmpty { listOf(raw) }
    }

    private fun prosodyForClause(clause: String, isDialogue: Boolean): Triple<Float, Float, Long> {
        val t = clause.trimEnd()
        val baseRate = if (isDialogue) 1.03f else 1.00f
        return when {
            t.endsWith("！") || t.endsWith("!") -> Triple(0.08f, baseRate * 1.05f, 180L)
            t.endsWith("？") || t.endsWith("?") -> Triple(0.06f, baseRate * 0.98f, 200L)
            t.endsWith("…") || t.endsWith("...") -> Triple(-0.04f, baseRate * 0.88f, 260L)
            t.endsWith("；") || t.endsWith(";") -> Triple(0.00f, baseRate, 120L)
            else -> Triple(0.00f, baseRate, 150L)
        }
    }

    fun stop() {
        if (activeChapterKey.isNotBlank() && segments.isNotEmpty()) {
            activeStore?.saveTtsProgress(activeChapterKey, currentIndex)
        }
        loadJob?.cancel()
        sleepJob?.cancel()
        sleepRemainingMin = 0
        stopSpeakingOnly()
        synchronized(localPcmLock) { localPcmCache.clear() }
        abandonSystemAudioFocus()
        TtsMediaService.stopService(appContext)
        isPlaying = false
        isLoading = false
        isActive = false
        segments = emptyList()
        segmentList = emptyList()
        currentIndex = 0
        totalCount = 0
        consecutiveEmptyLocalSegments = 0
        currentText = ""
        bookTitle = ""
        chapterTitle = ""
        errorMsg = ""
        onChapterFinished = null
    }
}
