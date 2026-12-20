package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MobeiLocalOnnxEngineTest {

    @Test
    fun normalizesChineseNovelsNumbersAndPunctuations() {
        val text = "2026年12月15日 08:05，第128章《拾卷》体温38.5℃，更新率达到98.5%！1.25x倍速“开始吧”……"
        val norm = MobeiTextNormalizer.normalizeForKokoro(text)
        assertTrue(norm.contains("二零二六年十二月十五日"))
        assertTrue(norm.contains("八点零五分"))
        assertTrue(norm.contains("第一百二十八章"))
        assertTrue(norm.contains("三十八点五摄氏度"))
        assertTrue(norm.contains("百分之九十八点五"))
        assertTrue(norm.contains("一点二五倍"))
        assertTrue(norm.contains("!"))
        assertTrue(norm.contains("..."))
    }

    @Test
    fun synthesizesRealChineseNovelAudioWithKokoroOnnx() {
        val modelDir = File("/tmp/kokoro11/kokoro-int8-multi-lang-v1_1")
        assumeTrue("需要本地预下载的 kokoro11 模型来跑端到端 ONNX 推理测试", File(modelDir, "model.int8.onnx").exists())

        val tOpen0 = System.nanoTime()
        MobeiLocalOnnxEngine.open(modelDir, threads = 4).use { engine ->
            val openMs = (System.nanoTime() - tOpen0) / 1_000_000L
            assertEquals(24000, engine.sampleRate)
            assertTrue(engine.numSpeakers >= 8)

            val sampleSentence = "为了守护住我的尊严，我必须展现出我的从容。话、话说回来，你想好之后去哪儿了吗？"
            val femaleRes = engine.synthesizePcm16(sampleSentence, sid = MobeiLocalOnnxEngine.DEFAULT_FEMALE_SID, speed = 1.0f)
            assertTrue("女声输出采样不能为空", femaleRes.samples.isNotEmpty())
            assertTrue("音频时长应大于 1 秒", femaleRes.durationSec > 1.0f)

            val maleRes = engine.synthesizePcm16("好好好……还请手下留情！", sid = MobeiLocalOnnxEngine.DEFAULT_MALE_SID, speed = 1.0f)
            assertTrue("男声输出采样不能为空", maleRes.samples.isNotEmpty())

            // 验证确有非静音人声能量且无溢出
            var peak = 0
            for (s in femaleRes.samples) {
                val a = kotlin.math.abs(s.toInt())
                if (a > peak) peak = a
            }
            assertTrue("峰值振幅过低，可能未正确合成音频: $peak", peak > 1000)

            val wavBytes = MobeiLocalOnnxEngine.encodeWavBytes(femaleRes.samples, femaleRes.sampleRate)
            assertEquals('R'.code.toByte(), wavBytes[0])
            assertEquals('I'.code.toByte(), wavBytes[1])
            assertEquals('F'.code.toByte(), wavBytes[2])
            assertEquals('F'.code.toByte(), wavBytes[3])

            val rtfFemale = femaleRes.inferenceMs / (femaleRes.durationSec * 1000f)
            val rtfMale = maleRes.inferenceMs / (maleRes.durationSec * 1000f)
            println(
                "[MobeiLocalOnnxBenchmark] open=${openMs}ms | " +
                    "female: duration=${"%.2f".format(femaleRes.durationSec)}s, infer=${femaleRes.inferenceMs}ms, RTF=${"%.3f".format(rtfFemale)}, peak=$peak | " +
                    "male: duration=${"%.2f".format(maleRes.durationSec)}s, infer=${maleRes.inferenceMs}ms, RTF=${"%.3f".format(rtfMale)}"
            )
        }
    }

    @Test
    fun synthesizesRealChineseAudioWithPiperXiaoYaAndChaowen() {
        val xiaoyaDir = File("/tmp/xiaoya_int8/vits-piper-zh_CN-xiao_ya-medium-int8")
        val chaowenDir = File("/tmp/chaowen_int8/vits-piper-zh_CN-chaowen-medium-int8")
        assumeTrue(
            "需要本地 Piper int8 预下载模型来跑端到端 benchmark",
            File(xiaoyaDir, "zh_CN-xiao_ya-medium.onnx").exists() &&
                File(chaowenDir, "zh_CN-chaowen-medium.onnx").exists()
        )

        val dualDir = File("/tmp/piper_dual_test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            File(xiaoyaDir, "tokens.txt").copyTo(File(dualDir, "tokens.txt"), overwrite = true)
            File(xiaoyaDir, "lexicon.txt").copyTo(File(dualDir, "lexicon.txt"), overwrite = true)
            File(xiaoyaDir, "zh_CN-xiao_ya-medium.onnx").copyTo(File(dualDir, "zh_CN-xiao_ya-medium.onnx"), overwrite = true)
            File(chaowenDir, "zh_CN-chaowen-medium.onnx").copyTo(File(dualDir, "zh_CN-chaowen-medium.onnx"), overwrite = true)

            val tOpen0 = System.nanoTime()
            MobeiLocalOnnxEngine.open(dualDir, threads = 4).use { engine ->
                val openMs = (System.nanoTime() - tOpen0) / 1_000_000L
                assertEquals(MobeiLocalOnnxEngine.ModelArchitecture.PIPER_VITS, engine.architecture)
                assertEquals(22050, engine.sampleRate)
                assertEquals(2, engine.numSpeakers)
                assertTrue(engine.isDualGenderCapable)

                val sampleSentence = "为了守护住我的尊严，我必须展现出我的从容。话、话说回来，你想好之后去哪儿了吗？"
                // 预热一次消除首帧 JIT 抖动
                engine.synthesizePcm16("你好，开始听书。", sid = MobeiLocalOnnxEngine.PIPER_FEMALE_SID, speed = 1.0f)

                val femaleRes = engine.synthesizePcm16(sampleSentence, sid = MobeiLocalOnnxEngine.PIPER_FEMALE_SID, speed = 1.0f)
                assertTrue("Piper 女声输出不能为空", femaleRes.samples.isNotEmpty())
                assertTrue("Piper 女声音频时长过短: ${femaleRes.durationSec}", femaleRes.durationSec > 1.0f)

                val femaleFast = engine.synthesizePcm16(sampleSentence, sid = MobeiLocalOnnxEngine.PIPER_FEMALE_SID, speed = 1.5f)
                assertTrue(
                    "倍速 1.5x 时长(${femaleFast.durationSec}) 应明显短于 1.0x (${femaleRes.durationSec})",
                    femaleFast.durationSec < femaleRes.durationSec * 0.85f
                )

                val maleRes = engine.synthesizePcm16("好好好……还请手下留情！", sid = MobeiLocalOnnxEngine.PIPER_MALE_SID, speed = 1.0f)
                assertTrue("Piper 男声输出不能为空", maleRes.samples.isNotEmpty())
                assertTrue("Piper 男声音频时长过短", maleRes.durationSec > 0.8f)

                var peakFemale = 0
                for (s in femaleRes.samples) {
                    val a = kotlin.math.abs(s.toInt())
                    if (a > peakFemale) peakFemale = a
                }
                var peakMale = 0
                for (s in maleRes.samples) {
                    val a = kotlin.math.abs(s.toInt())
                    if (a > peakMale) peakMale = a
                }
                assertTrue("Piper 女声振幅异常: $peakFemale", peakFemale > 1500)
                assertTrue("Piper 男声振幅异常: $peakMale", peakMale > 1500)

                val rtfFemale = femaleRes.inferenceMs / (femaleRes.durationSec * 1000f)
                val rtfMale = maleRes.inferenceMs / (maleRes.durationSec * 1000f)
                println(
                    "[MobeiPiperBenchmark] int8(t=4) open=${openMs}ms | " +
                        "female: duration=${"%.2f".format(femaleRes.durationSec)}s, infer=${femaleRes.inferenceMs}ms, RTF=${"%.3f".format(rtfFemale)}, peak=$peakFemale | " +
                        "male: duration=${"%.2f".format(maleRes.durationSec)}s, infer=${maleRes.inferenceMs}ms, RTF=${"%.3f".format(rtfMale)}, peak=$peakMale"
                )
            }

            // 对比单模型 2 线程 (匹配 2 vCPU) INT8 vs FP32
            MobeiLocalOnnxEngine.open(xiaoyaDir, threads = 2).use { int8Engine ->
                int8Engine.synthesizePcm16("你好", sid = 0)
                val t = int8Engine.synthesizePcm16(
                    "为了守护住我的尊严，我必须展现出我的从容。话、话说回来，你想好之后去哪儿了吗？",
                    sid = 0,
                )
                val rtf = t.inferenceMs / (t.durationSec * 1000f)
                println("[MobeiPiperBenchmark] int8(t=2) dur=${"%.2f".format(t.durationSec)}s, infer=${t.inferenceMs}ms, RTF=${"%.3f".format(rtf)}")
            }

            val fp32Dir = File("/tmp/xiaoya_fp32/vits-piper-zh_CN-xiao_ya-medium")
            if (File(fp32Dir, "zh_CN-xiao_ya-medium.onnx").exists()) {
                val tFp0 = System.nanoTime()
                MobeiLocalOnnxEngine.open(fp32Dir, threads = 2).use { fp32Engine ->
                    val openFpMs = (System.nanoTime() - tFp0) / 1_000_000L
                    fp32Engine.synthesizePcm16("你好", sid = 0)
                    val t = fp32Engine.synthesizePcm16(
                        "为了守护住我的尊严，我必须展现出我的从容。话、话说回来，你想好之后去哪儿了吗？",
                        sid = 0,
                    )
                    val rtf = t.inferenceMs / (t.durationSec * 1000f)
                    println("[MobeiPiperBenchmark] fp32(t=2) open=${openFpMs}ms, dur=${"%.2f".format(t.durationSec)}s, infer=${t.inferenceMs}ms, RTF=${"%.3f".format(rtf)}")
                    assertTrue("FP32 Piper RTF 应远小于实时阈值 0.5，实测: $rtf", rtf < 0.50f)

                    fun longestQuietMs(pcm: ShortArray, sr: Int, fromSec: Float, toSec: Float): Int {
                        val s0 = (fromSec * sr).toInt().coerceIn(0, pcm.size)
                        val s1 = (toSec * sr).toInt().coerceIn(s0, pcm.size)
                        var cur = 0
                        var best = 0
                        for (i in s0 until s1) {
                            if (kotlin.math.abs(pcm[i].toInt()) < 350) {
                                cur++
                                if (cur > best) best = cur
                            } else {
                                cur = 0
                            }
                        }
                        return (best * 1000f / sr).toInt()
                    }
                    val pStammer = fp32Engine.synthesizePcm16("才、才没这回事！？", sid = 0, speed = 1.0f)
                    val pStammerFast = fp32Engine.synthesizePcm16("才、才没这回事！？", sid = 0, speed = 1.25f)
                    val gapNormal = longestQuietMs(pStammer.samples, pStammer.sampleRate, 0.08f, 1.0f)
                    val gapFast = longestQuietMs(pStammerFast.samples, pStammerFast.sampleRate, 0.08f, 0.9f)
                    println("[PauseTest] stammer(1.0x): dur=${"%.2f".format(pStammer.durationSec)}s, quietGap=${gapNormal}ms | stammer(1.25x): dur=${"%.2f".format(pStammerFast.durationSec)}s, quietGap=${gapFast}ms")
                    assertTrue("才、才停顿间隙应稳定加长 (>=200ms)，实测: ${gapNormal}ms", gapNormal >= 200)
                    assertTrue("1.25x 倍速下 才、才仍应保留清晰停顿 (>=160ms)，实测: ${gapFast}ms", gapFast >= 160)
                }
            }
        } finally {
            dualDir.deleteRecursively()
        }
    }

    @Test
    fun extractsAndMergesPiperDualVoicePackSelectively() {
        val femaleArchive = File("/tmp/xiaoya-int8.tar.bz2")
        val maleArchive = File("/tmp/chaowen-int8.tar.bz2")
        assumeTrue("需要本地 .tar.bz2 归档测试选择性解压与双音色合并", femaleArchive.exists() && maleArchive.exists())

        val targetDir = File("/tmp/piper_merge_test").apply {
            deleteRecursively()
        }
        try {
            femaleArchive.inputStream().use {
                MobeiModelManager.extractArchiveSelectively(it, targetDir)
            }
            assertTrue(MobeiModelManager.isPiperDir(targetDir))
            assertTrue(File(targetDir, "zh_CN-xiao_ya-medium.onnx").exists())
            assertTrue(File(targetDir, "tokens.txt").exists())
            assertTrue(File(targetDir, "lexicon.txt").exists())
            // 不需要的 .fst 文件不应占据磁盘
            assertTrue(!File(targetDir, "phone.fst").exists())
            assertTrue(!File(targetDir, "date.fst").exists())

            maleArchive.inputStream().use {
                MobeiModelManager.extractArchiveSelectively(it, targetDir)
            }
            assertTrue(MobeiModelManager.isPiperDir(targetDir))
            assertTrue("女声模型应保留共存", File(targetDir, "zh_CN-xiao_ya-medium.onnx").exists())
            assertTrue("男声模型应合并到位", File(targetDir, "zh_CN-chaowen-medium.onnx").exists())
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun splitsStammerPhrasesWithoutAffectingNormalLists() {
        assertEquals(
            listOf("才,", "才没这回事！？"),
            MobeiLocalOnnxEngine.splitStammerPieces("才、才没这回事！？")
        )
        assertEquals(
            listOf("他停了一下，话,", "话说回来。"),
            MobeiLocalOnnxEngine.splitStammerPieces("他停了一下，话、话说回来。")
        )
        assertEquals(
            listOf("苹果、香蕉、橘子"),
            MobeiLocalOnnxEngine.splitStammerPieces("苹果、香蕉、橘子")
        )
    }

    @Test
    fun cachesBinaryLexiconAndProducesIdenticalTokens() {
        val dir = java.nio.file.Files.createTempDirectory("mobei_lex_bincache").toFile()
        try {
            val realDir = File("/tmp/xiaoya_fp32/vits-piper-zh_CN-xiao_ya-medium")
            val tokSrc = if (File(realDir, "tokens.txt").exists()) File(realDir, "tokens.txt") else null
            val lexSrc = if (File(realDir, "lexicon.txt").exists()) File(realDir, "lexicon.txt") else null
            val tokensFile = File(dir, "tokens.txt").apply {
                if (tokSrc != null) tokSrc.copyTo(this, overwrite = true)
                else writeText("^ 1\n$ 2\n, 72\n. 69\nh 10\na 11\no 12\nn 13\ni 14\n")
            }
            val lexFile = File(dir, "lexicon.txt").apply {
                if (lexSrc != null) lexSrc.copyTo(this, overwrite = true)
                else writeText("你好 n i h a o\n世界 h a o\n")
            }
            val cacheFile = File(dir, ".mobei_piper_lex_v2.bin")
            assertTrue(!cacheFile.exists())

            val t0 = System.nanoTime()
            val first = MobeiLexicon.load(tokensFile, lexFile, isPiper = true)
            val uncachedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("应自动生成二进制词典缓存", cacheFile.exists() && cacheFile.length() > 64L)

            val t1 = System.nanoTime()
            val second = MobeiLexicon.load(tokensFile, lexFile, isPiper = true)
            val cachedMs = (System.nanoTime() - t1) / 1_000_000L

            val sample = if (tokSrc != null) "为了守护住我的尊严，你好世界！" else "你好世界"
            val c1 = first.tokenizeToChunks(sample)
            val c2 = second.tokenizeToChunks(sample)
            assertEquals(c1.size, c2.size)
            for (i in c1.indices) {
                assertTrue(c1[i].contentEquals(c2[i]))
            }
            println("[MobeiLexiconCache] uncached=${uncachedMs}ms -> cached=${cachedMs}ms (size=${cacheFile.length()} bytes)")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun benchmarksCpuVsXnnpackAcrossModels() {
        val fp32Dir = File("/tmp/xiaoya_fp32/vits-piper-zh_CN-xiao_ya-medium")
        val int8Dir = File("/tmp/xiaoya_int8/vits-piper-zh_CN-xiao_ya-medium-int8")
        assumeTrue(
            "需要本地 xiaoya-fp32 模型进行 CPU vs XNNPACK 对比",
            File(fp32Dir, "zh_CN-xiao_ya-medium.onnx").exists()
        )
        val sentence = "为了守护住我的尊严，我必须展现出我的从容。话、话说回来，你想好之后去哪儿了吗？"
        val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        val lex = MobeiLexicon.load(File(fp32Dir, "tokens.txt"), File(fp32Dir, "lexicon.txt"), isPiper = true)
        val tok = lex.tokenizeToChunks(sentence)[0]

        val targets = buildList {
            add("Piper-FP32" to File(fp32Dir, "zh_CN-xiao_ya-medium.onnx"))
            if (File(int8Dir, "zh_CN-xiao_ya-medium.onnx").exists()) {
                add("Piper-INT8" to File(int8Dir, "zh_CN-xiao_ya-medium.onnx"))
            }
        }
        for ((label, modelFile) in targets) {
            for (useXnn in listOf(false, true)) {
                val opts = ai.onnxruntime.OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setInterOpNumThreads(1)
                    setOptimizationLevel(ai.onnxruntime.OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    if (useXnn) {
                        runCatching { addXnnpack(mapOf("intra_op_num_threads" to "2")) }
                            .onFailure { println("[MobeiExplore] $label addXnnpack failed: ${it.message}") }
                    }
                }
                val tOpen = System.nanoTime()
                env.createSession(modelFile.absolutePath, opts).use { sess ->
                    val openMs = (System.nanoTime() - tOpen) / 1_000_000L
                    fun runOnce(): Long {
                        val t0 = System.nanoTime()
                        ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(tok), longArrayOf(1L, tok.size.toLong())).use { tx ->
                            ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(longArrayOf(tok.size.toLong())), longArrayOf(1L)).use { tl ->
                                ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(0.667f, 1.0f, 0.8f)), longArrayOf(3L)).use { ts ->
                                    sess.run(mapOf("input" to tx, "input_lengths" to tl, "scales" to ts)).use { }
                                }
                            }
                        }
                        return (System.nanoTime() - t0) / 1_000_000L
                    }
                    runOnce()
                    val infMs = runOnce()
                    println("[MobeiExplore] $label XNNPACK=$useXnn: open=${openMs}ms, chunk0Infer=${infMs}ms")
                    assertTrue(infMs >= 0L)
                }
                opts.close()
            }
        }

        val suxinFile = File("/tmp/tts_probe/suxin/zh_en-suxin-light.int8-excldec.onnx")
        if (suxinFile.exists()) {
            val paddedTokens = ArrayList<Long>(tok.size * 2)
            paddedTokens.add(tok[0]) // BOS = 1
            for (i in 1 until tok.size - 1) {
                val id = tok[i]
                paddedTokens.add(id)
                if (id in 64L..72L) {
                    paddedTokens.add(0L)
                }
            }
            paddedTokens.add(tok.last()) // EOS = 2
            val suxinTok = paddedTokens.toLongArray()

            val opts = ai.onnxruntime.OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(ai.onnxruntime.OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val tOpen = System.nanoTime()
            env.createSession(suxinFile.absolutePath, opts).use { sess ->
                val openMs = (System.nanoTime() - tOpen) / 1_000_000L
                fun runSuxin(): Pair<Long, FloatArray> {
                    val t0 = System.nanoTime()
                    ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(suxinTok), longArrayOf(1L, suxinTok.size.toLong())).use { tx ->
                        ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(longArrayOf(suxinTok.size.toLong())), longArrayOf(1L)).use { tl ->
                            ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(0.0f, 1.0f, 0.0f)), longArrayOf(3L)).use { ts ->
                                sess.run(mapOf("input" to tx, "input_lengths" to tl, "scales" to ts)).use { res ->
                                    val fb = (res[0] as ai.onnxruntime.OnnxTensor).floatBuffer
                                    val out = FloatArray(fb.remaining())
                                    fb.get(out)
                                    val elapsed = (System.nanoTime() - t0) / 1_000_000L
                                    return elapsed to out
                                }
                            }
                        }
                    }
                }
                runSuxin()
                val (infMs, audio) = runSuxin()
                val dur = audio.size / 22050f
                val rtf = infMs / (dur * 1000f)
                val pcm = MobeiLocalOnnxEngine.postProcessToPcm16(audio, 22050)
                val peak = pcm.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
                println("[MobeiExplore] Suxin-Light(t=2): open=${openMs}ms, dur=${"%.2f".format(dur)}s, infer=${infMs}ms, RTF=${"%.3f".format(rtf)}, peak=$peak")
                assertTrue("Suxin-Light 输出应包含有效音频能量: peak=$peak", peak > 1000)
            }
            opts.close()
        }
    }

    @Test
    fun streamsFirstClauseEarlyAndSupportsSuxinGroupPadding() {
        val dir = java.nio.file.Files.createTempDirectory("mobei_suxin_pad").toFile()
        try {
            val tokensFile = File(dir, "tokens.txt").apply {
                writeText("^ 1\n$ 2\n_ 0\n, 72\n. 69\n1 64\n2 65\n3 66\n4 67\n5 68\nn 10\ni 39\nh 14\nao 32\nd 8\ny 25\nb 4\nu 49\nk 13\nan 34\n")
            }
            val lexFile = File(dir, "lexicon.txt").apply {
                writeText("你 n i 3 _\n好 h ao 3 _\n第 d i 4 _\n一 y i 4 _\n不 b u 4 _\n看 k an 4 _\n")
            }
            val lex = MobeiLexicon.load(tokensFile, lexFile, isPiper = true, groupPadZero = true)
            val chunks = lex.tokenizeToChunks("你好")
            assertEquals(1, chunks.size)
            assertTrue(
                "Suxin 分组补零应在声调后单次插 0 而不重复 0,0（你好触发三声变调 66->65）: ${chunks[0].toList()}",
                chunks[0].contentEquals(longArrayOf(1L, 10L, 39L, 65L, 0L, 14L, 32L, 66L, 0L, 2L))
            )
            // 第一 -> dì yī (64)，不看 -> bú kàn (65)
            val sandhiChunks = lex.tokenizeToChunks("第一不看")
            assertEquals(1, sandhiChunks.size)
            val sList = sandhiChunks[0].toList()
            assertTrue("第一应读阴平 64: $sList", sList.contains(64L))
            assertTrue("不看应触发上声变调 65: $sList", sList.contains(65L))
        } finally {
            dir.deleteRecursively()
        }

        val fp32Dir = File("/tmp/xiaoya_fp32/vits-piper-zh_CN-xiao_ya-medium")
        if (File(fp32Dir, "zh_CN-xiao_ya-medium.onnx").exists()) {
            MobeiLocalOnnxEngine.open(fp32Dir, threads = 2).use { eng ->
                eng.synthesizePcm16("你好", sid = 0)
                val longText = "说实话，如果那个时候没有及时赶到的话，今天的事情恐怕真的要一发不可收拾了。"
                val tStart = System.nanoTime()
                var firstChunkMs = -1L
                var chunkCount = 0
                kotlinx.coroutines.runBlocking {
                    eng.synthesizePcm16Streaming(longText, sid = 0) { _, _ ->
                        if (firstChunkMs < 0L) {
                            firstChunkMs = (System.nanoTime() - tStart) / 1_000_000L
                        }
                        chunkCount++
                    }
                }
                val totalMs = (System.nanoTime() - tStart) / 1_000_000L
                println("[MobeiStream] chunks=$chunkCount, firstChunk=${firstChunkMs}ms, total=${totalMs}ms")
                assertTrue("长句应按自然意群流式输出 (chunks=$chunkCount)", chunkCount >= 2)
                assertTrue("首块出声延迟应明显早于整句总耗时 ($firstChunkMs vs $totalMs)", firstChunkMs < totalMs)
            }
        }

        val suxinOnnx = File("/tmp/tts_probe/suxin/zh_en-suxin-light.int8-excldec.onnx")
        val suxinJson = File("/tmp/tts_probe/suxin/zh_en-suxin-light.int8-excldec.onnx.json")
        val chaowenOnnx = File("/tmp/chaowen_int8/vits-piper-zh_CN-chaowen-medium-int8/zh_CN-chaowen-medium.onnx")
        if (suxinOnnx.exists() && suxinJson.exists() && File(fp32Dir, "lexicon.txt").exists()) {
            val sxDir = File("/tmp/tts_probe/suxin_engine_test").apply {
                deleteRecursively()
                mkdirs()
            }
            try {
                // 不预先提供 tokens.txt，验证自动从 .onnx.json 生成全量 236 音素表（含英文 IPA 73..172）
                File(fp32Dir, "lexicon.txt").copyTo(File(sxDir, "lexicon.txt"), overwrite = true)
                suxinOnnx.copyTo(File(sxDir, "zh_en-suxin-light.int8-excldec.onnx"), overwrite = true)
                suxinJson.copyTo(File(sxDir, "zh_en-suxin-light.int8-excldec.onnx.json"), overwrite = true)
                if (chaowenOnnx.exists()) {
                    chaowenOnnx.copyTo(File(sxDir, "zh_CN-chaowen-medium.onnx"), overwrite = true)
                }

                val parsedTokens = MobeiLexicon.parseTokensFromPiperJson(suxinJson)
                assertTrue("应成功解析 200+ Suxin 音素条目", (parsedTokens?.lines()?.size ?: 0) >= 160)

                val t0 = System.nanoTime()
                MobeiLocalOnnxEngine.open(sxDir, threads = 2).use { sxEng ->
                    val openMs = (System.nanoTime() - t0) / 1_000_000L
                    assertEquals("苏心轻语 极速", sxEng.availableSpeakers.first().displayName)
                    if (chaowenOnnx.exists()) {
                        assertTrue("Suxin+Chaowen 共存应支持男女对白", sxEng.isDualGenderCapable)
                        assertEquals("超文男声 朗润", sxEng.availableSpeakers[1].displayName)
                    }
                    sxEng.synthesizePcm16("你好", sid = 0)
                    val res = sxEng.synthesizePcm16("上午08:05打开AI和VIP功能，OPPO体温38.5℃！话、话说回来，good night。", sid = 0)
                    val rtf = res.inferenceMs / (res.durationSec * 1000f)
                    val peak = res.samples.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
                    println("[MobeiSuxinEngine] open=${openMs}ms, dur=${"%.2f".format(res.durationSec)}s, infer=${res.inferenceMs}ms, RTF=${"%.3f".format(rtf)}, peak=$peak")
                    assertTrue("Suxin 引擎峰值异常: $peak", peak > 1000)
                    assertTrue("Suxin RTF 应极快 (<0.15): $rtf", rtf < 0.15f)

                    if (chaowenOnnx.exists()) {
                        val maleRes = sxEng.synthesizePcm16("嗯，我知道了！", sid = MobeiLocalOnnxEngine.PIPER_MALE_SID)
                        val malePeak = maleRes.samples.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
                        assertTrue("共存模式超文男声输出峰值异常: $malePeak", malePeak > 1000)
                    }
                }
            } finally {
                sxDir.deleteRecursively()
            }
        }
    }

    @Test
    fun computesAlignedPcm16AudioTrackBufferSizeAcrossAllSampleRates() {
        val sampleRates = listOf(16000, 22050, 24000, 44100, 48000)
        val hwMins = listOf(-2, -1, 0, 1792, 3584, 4095, 11025, 22051, 32768)
        for (sr in sampleRates) {
            for (hw in hwMins) {
                val buf = MobeiLocalOnnxEngine.computePcm16MonoBufferBytes(sr, hw)
                assertTrue("AudioTrack 缓冲区必须 > 0 (sr=$sr, hw=$hw -> $buf)", buf > 0)
                assertTrue("AudioTrack 缓冲区必须按 PCM16 mono 帧大小(2B)及 4B 对齐 (sr=$sr, hw=$hw -> $buf)", buf % 4 == 0)
                assertTrue("AudioTrack 缓冲区不能小于硬件最小缓冲 (sr=$sr, hw=$hw -> $buf)", hw <= 0 || buf >= hw)
                assertTrue("AudioTrack 缓冲区至少保证 0.5 秒语音缓冲 (sr=$sr -> $buf)", buf >= sr)
            }
        }
        // 重点回归验证：22050Hz 下旧逻辑 sampleRate/2 = 11025（奇数），会触发 IllegalArgumentException
        assertEquals(22052, MobeiLocalOnnxEngine.computePcm16MonoBufferBytes(22050, 3584))
        assertEquals(24000, MobeiLocalOnnxEngine.computePcm16MonoBufferBytes(24000, 4096))
    }

    @Test
    fun streamsRealSuxinAudioWithFreshDownloadedG2pwLexiconLayout() {
        val suxinProbeDir = File("/tmp/tts_probe/suxin")
        assumeTrue(
            "需要 /tmp/tts_probe/suxin 中的 Suxin 模型与 lexicon.txt",
            File(suxinProbeDir, "zh_en-suxin-light.int8-excldec.onnx").exists() &&
                File(suxinProbeDir, "zh_en-suxin-light.int8-excldec.onnx.json").exists() &&
                File(suxinProbeDir, "lexicon.txt").exists()
        )
        val workDir = java.nio.file.Files.createTempDirectory("suxin_fresh_layout").toFile()
        try {
            File(suxinProbeDir, "zh_en-suxin-light.int8-excldec.onnx").copyTo(File(workDir, "zh_en-suxin-light.int8-excldec.onnx"))
            File(suxinProbeDir, "zh_en-suxin-light.int8-excldec.onnx.json").copyTo(File(workDir, "zh_en-suxin-light.int8-excldec.onnx.json"))
            File(suxinProbeDir, "lexicon.txt").copyTo(File(workDir, "lexicon.txt"))

            MobeiLocalOnnxEngine.open(workDir, threads = 2).use { eng ->
                assertEquals(22050, eng.sampleRate)
                assertTrue(File(workDir, "tokens.txt").exists())
                val lines = listOf(
                    "为了守护住我的尊严，我必须展现出我的从容。",
                    "「话、话说回来，你想好之后去哪儿了吗？」",
                    "「呃……先去看一看衣服吧。」",
                    "第12章 08:05，室外温度38.5℃！",
                )
                for (line in lines) {
                    val chunks = ArrayList<ShortArray>()
                    kotlinx.coroutines.runBlocking {
                        eng.synthesizePcm16Streaming(line, sid = eng.defaultFemaleSid()) { piece, _ ->
                            chunks.add(piece)
                        }
                    }
                    assertTrue("文本应产出非空音频流: $line", chunks.isNotEmpty() && chunks.sumOf { it.size } > 2000)
                }
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun softKneeLimiterProducesContinuousWaveformWithout092Cliff() {
        val sr = 22050
        val raw = FloatArray(sr / 2) { idx ->
            (1.18 * kotlin.math.sin(2.0 * kotlin.math.PI * 220.0 * idx / sr)).toFloat()
        }
        val pcm = MobeiLocalOnnxEngine.postProcessToPcm16(raw, sr)
        assertTrue(pcm.isNotEmpty())
        var maxStep = 0
        for (i in 1 until pcm.size) {
            val step = kotlin.math.abs(pcm[i] - pcm[i - 1])
            if (step > maxStep) maxStep = step
        }
        // 正弦波每样本理论最大步长约为 amplitude * 2*pi*220/22050 ≈ 2055；旧版 0.92->tanh 阶跃曾高达 ~6400
        assertTrue("连续软膝限幅器不应出现瞬态台阶跳变: maxStep=$maxStep", maxStep < 3000)
    }

    @Test
    fun resolvesChineseNovelContextualPolyphonesAndCohesiveCommaChunks() {
        val suxinDir = File("/tmp/tts_probe/suxin")
        assumeTrue(
            "需要 /tmp/tts_probe/suxin 真实词典",
            File(suxinDir, "lexicon.txt").exists() && File(suxinDir, "zh_en-suxin-light.int8-excldec.onnx.json").exists()
        )
        val dir = java.nio.file.Files.createTempDirectory("mobei_novel_lex").toFile()
        try {
            val tokFile = File(dir, "tokens.txt")
            val parsed = MobeiLexicon.parseTokensFromPiperJson(File(suxinDir, "zh_en-suxin-light.int8-excldec.onnx.json"))!!
            tokFile.writeText(parsed)
            val lexFile = File(dir, "lexicon.txt")
            File(suxinDir, "lexicon.txt").copyTo(lexFile)

            val lex = MobeiLexicon.load(tokFile, lexFile, isPiper = true, groupPadZero = true)
            // “冷冷地看着” 应读轻声 de5 (68)，不能错读成地面 dì (67)
            val leng = lex.tokenizeToChunks("冷冷地")[0].toList()
            assertEquals(68L, leng.last { it in 64L..68L })

            // “留在原地” 保留名词读音 dì (67)
            val yuandi = lex.tokenizeToChunks("原地")[0].toList()
            assertEquals(67L, yuandi.last { it in 64L..68L })

            // “我得先走了” 中的“得”读 děi (ei=31, 3声=66)；“跑得飞快” 读轻声 de5 (68)
            val deiIds = lex.tokenizeToChunks("我得先走了")[0].toList()
            assertTrue("我得先走了 应识别为 děi (ei=31): $deiIds", deiIds.contains(31L))
            val paoIds = lex.tokenizeToChunks("跑得飞快")[0].toList()
            assertTrue("跑得飞快 的“得”应读轻声 [d, e, 5]: $paoIds", paoIds.windowed(3).any { it == listOf(8L, 29L, 68L) })

            // “传出” 应读 chuán (19+54+65)，不能回退为单字 zhuàn (18+54+67)
            val chuanIds = lex.tokenizeToChunks("传出")[0].toList()
            assertTrue("传出 应读 chuan2: $chuanIds", chuanIds[1] == 19L && chuanIds[3] == 65L)

            // 正常 25 字多逗号叙述句应保持整句连续推理，不在短逗号处切碎语调
            val coherent = lex.tokenizeToChunks("她微微一怔，抬头看向窗外，雪花正悄无声息地飘落下来。")
            assertEquals(1, coherent.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun splitsInternalEllipsisPausesAndMarksParagraphEnds() {
        val pieces = MobeiLocalOnnxEngine.splitPausePieces("他停了一下……慢慢地说道。")
        assertEquals(2, pieces.size)
        assertEquals(2, pieces[0].second)

        val segs = TtsRoleSplitter.splitByRules(listOf("她轻声说道：“今晚风雪很大。”", "第二段开始。"))
        assertTrue(segs.count { it.isParagraphEnd } == 2)
        assertTrue(segs.last().isParagraphEnd)
    }

    @Test
    fun createsSuxinSessionUnderBothAllOptAndBasicOptFallback() {
        val suxinProbeDir = File("/tmp/tts_probe/suxin")
        val modelFile = File(suxinProbeDir, "zh_en-suxin-light.int8-excldec.onnx")
        assumeTrue("需要本地 Suxin ONNX 模型验证 OptLevel 会话创建", modelFile.exists())
        val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        MobeiLocalOnnxEngine.createSessionWithOptLevel(
            env = env,
            modelPath = modelFile.absolutePath,
            threads = 2,
            optLevel = ai.onnxruntime.OrtSession.SessionOptions.OptLevel.BASIC_OPT,
        ).use { basicSess ->
            assertTrue(basicSess.inputNames.contains("input"))
        }
        MobeiLocalOnnxEngine.createSessionWithFallback(
            env = env,
            modelPath = modelFile.absolutePath,
            threads = 2,
        ).use { fallbackSess ->
            assertTrue(fallbackSess.inputNames.contains("input"))
        }
    }
}


