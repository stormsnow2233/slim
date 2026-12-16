package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MobeiLocalOnnxEngineTest {

    @Test
    fun normalizesChineseNovelsNumbersAndPunctuations() {
        val text = "2026年12月15日，第128章《拾卷》更新率达到98.5%！1.25x倍速“开始吧”……"
        val norm = MobeiTextNormalizer.normalizeForKokoro(text)
        assertTrue(norm.contains("二零二六年十二月十五日"))
        assertTrue(norm.contains("第一百二十八章"))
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
}
