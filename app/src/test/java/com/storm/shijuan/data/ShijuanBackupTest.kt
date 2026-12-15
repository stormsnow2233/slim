package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShijuanBackupTest {
    @Test
    fun roundTripBinaryFormatPreservesDataAndIsNotPlaintext() {
        val sample = ShijuanBackup.BackupData(
            exportedAt = 1765780000123L,
            novels = listOf(
                ShelfItem(
                    book = Book(
                        name = "三体",
                        author = "刘慈欣",
                        cover = "https://example.com/cover.jpg",
                        intro = "文化大革命如火如荼进行的同时……",
                        latest = "第38章",
                        url = "https://example.com/book/1",
                        sourceId = "wenku8",
                        sourceName = "轻小说文库",
                    ),
                    chapterIndex = 12,
                    chapterName = "第13章",
                    progress = 0.42f,
                    pageIndex = 3,
                    addedAt = 1765000000000L,
                    lastReadAt = 1765700000000L,
                    totalChapters = 38,
                )
            ),
            comics = listOf(
                Comic(
                    name = "葬送的芙莉莲",
                    cover = "https://example.com/frieren.jpg",
                    author = "山田钟人",
                    intro = "打倒魔王之后的故事",
                    latest = "第130话",
                    url = "https://example.com/comic/1",
                    sourceId = "copymanga",
                    sourceName = "拷贝漫画",
                    status = "连载中",
                    pathWord = "zangsondelilian",
                    detailed = true,
                )
            ),
            progresses = mapOf(
                "https://example.com/book/1" to Store.BookProgress(chapterIndex = 12, page = 3, scrollY = 640)
            ),
        )

        val encoded = ShijuanBackup.encode(sample)
        // 验证私有二进制魔数头
        assertEquals('S'.code.toByte(), encoded[0])
        assertEquals('H'.code.toByte(), encoded[1])
        assertEquals('I'.code.toByte(), encoded[2])
        assertEquals(0x01.toByte(), encoded[7])

        // 验证不是明文 txt/json
        val asText = encoded.toString(Charsets.UTF_8)
        assertFalse(asText.contains("三体"))
        assertFalse(asText.contains("葬送的芙莉莲"))
        assertFalse(asText.contains("\"sourceId\""))

        val decoded = ShijuanBackup.parseFromBytes(encoded)
        assertEquals(sample.exportedAt, decoded.exportedAt)
        assertEquals(sample.novels.size, decoded.novels.size)
        assertEquals("三体", decoded.novels[0].book.name)
        assertEquals(12, decoded.novels[0].chapterIndex)
        assertEquals(0.42f, decoded.novels[0].progress, 0.0001f)
        assertEquals(1, decoded.comics.size)
        assertEquals("葬送的芙莉莲", decoded.comics[0].name)
        assertEquals("zangsondelilian", decoded.comics[0].pathWord)
        assertEquals(640, decoded.progresses["https://example.com/book/1"]?.scrollY)
    }

    @Test
    fun rejectsPlainTextAndCorruptedBackup() {
        val txtResult = runCatching {
            ShijuanBackup.parseFromBytes("""{"novels":[]}""".toByteArray())
        }
        assertTrue(txtResult.isFailure)

        val valid = ShijuanBackup.encode(
            ShijuanBackup.BackupData(
                exportedAt = 123456789L,
                novels = listOf(ShelfItem(book = Book(name = "测试", url = "u1", sourceId = "s1"))),
                comics = emptyList(),
                progresses = emptyMap(),
            )
        )
        valid[valid.lastIndex] = (valid[valid.lastIndex].toInt() xor 0xFF).toByte()
        val corruptResult = runCatching { ShijuanBackup.parseFromBytes(valid) }
        assertTrue(corruptResult.isFailure)
    }
}
