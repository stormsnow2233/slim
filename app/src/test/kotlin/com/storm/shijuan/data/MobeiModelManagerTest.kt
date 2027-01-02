package com.storm.shijuan.data

import com.storm.shijuan.data.tts.MobeiModelManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MobeiModelManagerTest {

    private fun newTempRoot(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun writeSizedFile(file: File, sizeBytes: Int, marker: String = "x") {
        file.parentFile?.mkdirs()
        val header = "$marker\n".toByteArray(Charsets.UTF_8)
        val payload = ByteArray(maxOf(sizeBytes, header.size)) { 'a'.code.toByte() }
        System.arraycopy(header, 0, payload, 0, header.size)
        file.writeBytes(payload)
    }

    private fun createPiperStaging(
        rootDir: File,
        name: String,
        onnxName: String,
        tokensMarker: String,
        tokensSize: Int = 256,
        onnxSize: Int = 4096,
        withJson: Boolean = true,
    ): File {
        val dir = File(rootDir, "staging_$name").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        writeSizedFile(File(dir, onnxName), onnxSize, onnxName)
        if (withJson) {
            writeSizedFile(File(dir, "$onnxName.json"), 2048, "$onnxName.json")
        }
        writeSizedFile(File(dir, "tokens.txt"), tokensSize, tokensMarker)
        writeSizedFile(File(dir, "lexicon.txt"), 4096, "lexicon")
        return dir
    }

    private fun createKokoroStaging(rootDir: File, name: String): File {
        val dir = File(rootDir, "staging_$name").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        writeSizedFile(File(dir, "model.int8.onnx"), 8192, "kokoro-onnx")
        writeSizedFile(File(dir, "voices.bin"), 4096, "kokoro-voices")
        writeSizedFile(File(dir, "tokens.txt"), 512, "kokoro-tokens")
        writeSizedFile(File(dir, "lexicon-zh.txt"), 4096, "kokoro-lex-zh")
        return dir
    }

    @Test
    fun switchBetweenSuxinAndXiaoYaPreservesBothAndRetainsMaleAddon() {
        val root = newTempRoot("mobei_switch_")
        try {
            val active = MobeiModelManager.activeDir(root)

            // 1. 安装苏心女声（tokens.txt 较大）
            val suxinStaging = createPiperStaging(
                root,
                name = "suxin",
                onnxName = "zh_en-suxin-light.int8-excldec.onnx",
                tokensMarker = "SUXIN_TOKENS",
                tokensSize = 2048,
            )
            MobeiModelManager.installPiperStagingDirToCache(suxinStaging, root)

            assertTrue(MobeiModelManager.hasSuxinInDir(active))
            assertFalse(MobeiModelManager.hasXiaoYaInDir(active))
            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_SUXIN))
            assertFalse(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_XIAOYA))

            // 2. 叠加超文男声
            val maleStaging = createPiperStaging(
                root,
                name = "male",
                onnxName = "zh_CN-chaowen-medium.onnx",
                tokensMarker = "MALE_TOKENS",
                tokensSize = 512,
            )
            MobeiModelManager.installPiperStagingDirToCache(maleStaging, root)

            assertTrue(MobeiModelManager.hasSuxinInDir(active))
            assertTrue(MobeiModelManager.hasMaleInDir(active))
            assertTrue(File(active, "tokens.txt").readText().startsWith("SUXIN_TOKENS"))

            // 3. 安装小雅女声：苏心缓存应保留，超文男声继续共存
            val xiaoYaStaging = createPiperStaging(
                root,
                name = "xiaoya",
                onnxName = "zh_CN-xiao_ya-medium.onnx",
                tokensMarker = "XIAOYA_TOKENS",
                tokensSize = 512,
            )
            MobeiModelManager.installPiperStagingDirToCache(xiaoYaStaging, root)

            assertTrue(MobeiModelManager.hasXiaoYaInDir(active))
            assertFalse(MobeiModelManager.hasSuxinInDir(active))
            assertTrue(MobeiModelManager.hasMaleInDir(active))
            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_SUXIN))
            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_XIAOYA))
            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_MALE))
            assertTrue(File(active, "tokens.txt").readText().startsWith("XIAOYA_TOKENS"))

            // 4. 零下载切回苏心：苏心激活、超文男声保留、恢复苏心大 tokens.txt
            assertTrue(MobeiModelManager.activateFemalePackInRoot(root, MobeiModelManager.PACK_SUXIN))
            assertTrue(MobeiModelManager.hasSuxinInDir(active))
            assertFalse(MobeiModelManager.hasXiaoYaInDir(active))
            assertTrue(MobeiModelManager.hasMaleInDir(active))
            assertTrue(File(active, "tokens.txt").readText().startsWith("SUXIN_TOKENS"))

            // 5. 再切回小雅：依然瞬间切换成功
            assertTrue(MobeiModelManager.activateFemalePackInRoot(root, MobeiModelManager.PACK_XIAOYA))
            assertTrue(MobeiModelManager.hasXiaoYaInDir(active))
            assertTrue(MobeiModelManager.hasMaleInDir(active))
            assertTrue(File(active, "tokens.txt").readText().startsWith("XIAOYA_TOKENS"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyActiveDirectoryMigratesWithoutReDownload() {
        val root = newTempRoot("mobei_legacy_")
        try {
            val active = MobeiModelManager.activeDir(root).apply { mkdirs() }
            writeSizedFile(File(active, "zh_en-suxin-light.int8-excldec.onnx"), 4096, "suxin")
            writeSizedFile(File(active, "zh_en-suxin-light.int8-excldec.onnx.json"), 2048, "suxin-json")
            writeSizedFile(File(active, "zh_CN-chaowen-medium.onnx"), 4096, "chaowen")
            writeSizedFile(File(active, "tokens.txt"), 2048, "LEGACY_SUXIN_TOKENS")
            writeSizedFile(File(active, "lexicon.txt"), 4096, "LEGACY_LEX")

            MobeiModelManager.ensureLegacyActiveMigrated(root)

            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_SUXIN))
            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_MALE))
            assertFalse(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_XIAOYA))

            // 迁移后安装小雅，旧苏心依然保留可切回
            val xiaoYaStaging = createPiperStaging(
                root,
                name = "xiaoya",
                onnxName = "zh_CN-xiao_ya-medium.onnx",
                tokensMarker = "XIAOYA_TOKENS",
            )
            MobeiModelManager.installPiperStagingDirToCache(xiaoYaStaging, root)
            assertTrue(MobeiModelManager.hasXiaoYaInDir(active))

            assertTrue(MobeiModelManager.activateFemalePackInRoot(root, MobeiModelManager.PACK_SUXIN))
            assertTrue(MobeiModelManager.hasSuxinInDir(active))
            assertTrue(MobeiModelManager.hasMaleInDir(active))
            assertTrue(File(active, "tokens.txt").readText().startsWith("LEGACY_SUXIN_TOKENS"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun kokoroAndPiperPacksCoexistInCacheAndSwitchCleanly() {
        val root = newTempRoot("mobei_kokoro_")
        try {
            val active = MobeiModelManager.activeDir(root)

            val suxinStaging = createPiperStaging(
                root,
                name = "suxin",
                onnxName = "zh_en-suxin-light.int8-excldec.onnx",
                tokensMarker = "SUXIN_TOKENS",
                tokensSize = 2048,
            )
            MobeiModelManager.installPiperStagingDirToCache(suxinStaging, root)

            val kokoroStaging = createKokoroStaging(root, "kokoro")
            MobeiModelManager.installKokoroStagingDirToCache(kokoroStaging, root)

            assertTrue(MobeiModelManager.isKokoroDir(active))
            assertTrue(MobeiModelManager.isKokoroPackCached(root))
            assertTrue(MobeiModelManager.isPiperPackCached(root, MobeiModelManager.PACK_SUXIN))

            // 从 Kokoro 切回苏心
            assertTrue(MobeiModelManager.activateFemalePackInRoot(root, MobeiModelManager.PACK_SUXIN))
            assertTrue(MobeiModelManager.hasSuxinInDir(active))
            assertFalse(MobeiModelManager.isKokoroDir(active))

            // 再从苏心切回 Kokoro
            assertTrue(MobeiModelManager.activateKokoroPackInRoot(root))
            assertTrue(MobeiModelManager.isKokoroDir(active))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun installedSizeMbDoesNotDoubleCountHardLinkedActiveDir() {
        val root = newTempRoot("mobei_size_")
        try {
            val suxinStaging = createPiperStaging(
                root,
                name = "suxin",
                onnxName = "zh_en-suxin-light.int8-excldec.onnx",
                tokensMarker = "SUXIN_TOKENS",
                onnxSize = 2 * 1024 * 1024,
            )
            MobeiModelManager.installPiperStagingDirToCache(suxinStaging, root)

            // 仅一个 ~2MB 模型包，不应因为 active/ 里的硬链接算成 4MB
            assertEquals(2, MobeiModelManager.installedSizeMbInRoot(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
