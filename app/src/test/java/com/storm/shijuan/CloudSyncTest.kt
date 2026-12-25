package com.storm.shijuan

import com.storm.shijuan.data.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class CloudSyncTest {

    @Test
    fun syncCodeGenerationNormalizationAndFormatting() {
        val code = CloudSyncCrypto.generateSyncCode()
        assertEquals(19, code.length)
        assertTrue(code.matches(Regex("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}")))
        val raw = code.lowercase().replace("-", " ")
        assertEquals(code, CloudSyncCrypto.formatSyncCode(raw))
        assertEquals(16, CloudSyncCrypto.normalizeSyncCode(raw).length)
    }

    @Test
    fun syncCryptoRoundtripAndWrongKeyRejection() {
        val code = "SJ4K-9M2P-X7QT-8W3R"
        val plain = "拾卷云同步端到端加密测试数据".toByteArray(Charsets.UTF_8)
        val encrypted = CloudSyncCrypto.encrypt(plain, code)
        assertTrue(encrypted.size > plain.size + 20)
        assertArrayEquals(plain, CloudSyncCrypto.decrypt(encrypted, code))
        assertArrayEquals(plain, CloudSyncCrypto.decrypt(encrypted, "sj4k 9m2p x7qt 8w3r"))

        // 错误同步码必须解密失败
        val wrong = runCatching { CloudSyncCrypto.decrypt(encrypted, "AAAA-BBBB-CCCC-DDDD") }
        assertTrue(wrong.isFailure)

        // 密文被篡改必须 GCM 校验失败
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        assertTrue(runCatching { CloudSyncCrypto.decrypt(tampered, code) }.isFailure)
    }

    @Test
    fun backupV1BackwardCompatibilityAndV2Roundtrip() {
        val book = Book(
            name = "诡秘之主", author = "爱潜水的乌贼",
            url = "https://example.com/book/1", sourceId = "deqixs", sourceName = "得奇小说",
        )
        val comic = Comic(
            name = "迷宫饭", url = "https://comic.example.com/1",
            sourceId = "baozi", sourceName = "包子漫画",
        )
        val item = ShelfItem(
            book = book, chapterIndex = 42, chapterName = "第42章",
            progress = 0.5f, pageIndex = 3, addedAt = 1000L, lastReadAt = 2000L, totalChapters = 100,
        )
        val full = ShijuanBackup.BackupData(
            exportedAt = 1735000000000L,
            novels = listOf(item),
            comics = listOf(comic),
            progresses = mapOf(book.url to Store.BookProgress(42, 3, 120)),
            comicRecords = listOf(ComicRecord(comic, 8, "第8话", 12, 3000L)),
            readingRecords = listOf(ReadingRecord(book, 42, "第42章", 0.5f, 3, 100, 2000L)),
            finishedBooks = listOf(
                FinishedBookRecord(
                    key = FinishedBookRecord.keyOf(book.url, false),
                    isComic = false, sourceId = "deqixs", url = book.url,
                    name = book.name, author = book.author, cover = "",
                    finishedDate = "2026-12-25", finishedAtMs = 4000L,
                )
            ),
            highlights = mapOf(book.url to mapOf(42 to listOf("愚者先生的注视", "赞美愚者"))),
        )

        // v1 旧版编码应可被 parseFromBytes 兼容读取
        val v1Bytes = ShijuanBackup.encodeWithVersion(full, 1)
        val v1Parsed = ShijuanBackup.parseFromBytes(v1Bytes)
        assertEquals(1, v1Parsed.novels.size)
        assertEquals("诡秘之主", v1Parsed.novels[0].book.name)
        assertEquals(42, v1Parsed.progresses[book.url]?.chapterIndex)
        assertTrue(v1Parsed.highlights.isEmpty())

        // v2 新版编码完整保留漫画记录、阅读记录、已读完与划线
        val v2Bytes = ShijuanBackup.encode(full)
        val v2Parsed = ShijuanBackup.parseFromBytes(v2Bytes)
        assertEquals(1, v2Parsed.comicRecords.size)
        assertEquals(8, v2Parsed.comicRecords[0].chapterIndex)
        assertEquals(1, v2Parsed.readingRecords.size)
        assertEquals(1, v2Parsed.finishedBooks.size)
        assertEquals(listOf("愚者先生的注视", "赞美愚者"), v2Parsed.highlights[book.url]?.get(42))
    }

    @Test
    fun smartMergePicksNewerProgressAndUnionsBooksAndHighlights() {
        val bookA = Book(name = "十日终焉", author = "杀虫队队员", url = "https://fanqienovel.com/page/1", sourceId = "fanqie")
        val bookB = Book(name = "凡人修仙传", author = "忘语", url = "https://example.com/2", sourceId = "deqixs")
        val bookC = Book(name = "道诡异仙", author = "狐尾的笔", url = "https://example.com/3", sourceId = "sudugu")

        val local = ShijuanBackup.BackupData(
            exportedAt = 10_000L,
            novels = listOf(
                ShelfItem(bookA, chapterIndex = 120, chapterName = "第120章", pageIndex = 2, addedAt = 100L, lastReadAt = 5000L),
                ShelfItem(bookB, chapterIndex = 10, chapterName = "第10章", pageIndex = 1, addedAt = 200L, lastReadAt = 2000L),
            ),
            comics = emptyList(),
            progresses = mapOf(
                bookA.url to Store.BookProgress(120, 2, 0),
                bookB.url to Store.BookProgress(10, 1, 0),
            ),
            highlights = mapOf(bookA.url to mapOf(10 to listOf("句段A", "句段B"))),
        )

        val remote = ShijuanBackup.BackupData(
            exportedAt = 20_000L,
            novels = listOf(
                // 远端 bookA 比本地旧，不应覆盖本地的 120 章
                ShelfItem(bookA.copy(cover = "https://img/a.jpg"), chapterIndex = 80, chapterName = "第80章", pageIndex = 0, addedAt = 50L, lastReadAt = 3000L),
                // 远端 bookB 比本地新，应推进到 35 章
                ShelfItem(bookB, chapterIndex = 35, chapterName = "第35章", pageIndex = 4, addedAt = 300L, lastReadAt = 9000L),
                // 远端独有 bookC，应并入书架
                ShelfItem(bookC, chapterIndex = 5, chapterName = "第5章", pageIndex = 0, addedAt = 400L, lastReadAt = 4000L),
            ),
            comics = emptyList(),
            progresses = mapOf(
                bookA.url to Store.BookProgress(80, 0, 0),
                bookB.url to Store.BookProgress(35, 4, 0),
                bookC.url to Store.BookProgress(5, 0, 0),
            ),
            highlights = mapOf(bookA.url to mapOf(10 to listOf("句段B", "句段C"))),
        )

        val merged = ShijuanBackup.mergeBackupData(local, remote)
        assertEquals(3, merged.novels.size)
        val mA = merged.novels.first { it.book.url == bookA.url }
        val mB = merged.novels.first { it.book.url == bookB.url }
        assertEquals(120, mA.chapterIndex)
        assertEquals("https://img/a.jpg", mA.book.cover)
        assertEquals(50L, mA.addedAt)
        assertEquals(35, mB.chapterIndex)
        assertEquals(120, merged.progresses[bookA.url]?.chapterIndex)
        assertEquals(35, merged.progresses[bookB.url]?.chapterIndex)
        assertEquals(listOf("句段A", "句段B", "句段C"), merged.highlights[bookA.url]?.get(10))

        // 指纹应忽略 exportedAt 差异
        val fp1 = ShijuanBackup.contentFingerprint(merged.copy(exportedAt = 111L))
        val fp2 = ShijuanBackup.contentFingerprint(merged.copy(exportedAt = 999L))
        assertEquals(fp1, fp2)
    }

    @Test
    fun webDavDirResolutionAndPropfindSnapshotParsing() {
        assertEquals(
            "https://dav.jianguoyun.com/dav/Shijuan/",
            WebDavSyncClient.resolveSyncDirUrl("https://dav.jianguoyun.com/dav/", "Shijuan"),
        )
        assertEquals(
            "https://nas.local/webdav/Books/Shijuan/",
            WebDavSyncClient.resolveSyncDirUrl("https://nas.local/webdav", "/Books/Shijuan/"),
        )

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/Shijuan/snapshots/</d:href>
              </d:response>
              <d:response>
                <d:href>/dav/Shijuan/snapshots/shijuan_20261224_120000.shijuan</d:href>
                <d:propstat><d:prop>
                  <d:getcontentlength>4096</d:getcontentlength>
                  <d:getlastmodified>Thu, 24 Dec 2026 12:00:00 GMT</d:getlastmodified>
                </d:prop></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/Shijuan/snapshots/shijuan_20261225_083000.shijuan</d:href>
                <d:propstat><d:prop>
                  <d:getcontentlength>5120</d:getcontentlength>
                  <d:getlastmodified>Fri, 25 Dec 2026 08:30:00 GMT</d:getlastmodified>
                </d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val snaps = WebDavSyncClient.parsePropfindSnapshots("https://dav.jianguoyun.com/dav/Shijuan/snapshots/", xml)
        assertEquals(2, snaps.size)
        assertEquals("shijuan_20261225_083000.shijuan", snaps[0].name)
        assertEquals("https://dav.jianguoyun.com/dav/Shijuan/snapshots/shijuan_20261225_083000.shijuan", snaps[0].url)
        assertEquals(5120L, snaps[0].sizeBytes)
        assertEquals("shijuan_20261224_120000.shijuan", snaps[1].name)
    }

    @Test
    fun mergeWithoutNewShelfBooksUpdatesExistingProgressOnly() {
        val bookLocal = Book(name = "十日终焉", author = "杀虫队队员", url = "https://example.com/1", sourceId = "fanqie")
        val bookRemoteOnly = Book(name = "道诡异仙", author = "狐尾的笔", url = "https://example.com/2", sourceId = "deqixs")
        val comicRemoteOnly = Comic(name = "迷宫饭", url = "https://comic.example.com/1", sourceId = "baozi")

        val local = ShijuanBackup.BackupData(
            exportedAt = 10_000L,
            novels = listOf(ShelfItem(bookLocal, chapterIndex = 10, chapterName = "第10章", pageIndex = 1, addedAt = 100L, lastReadAt = 2000L)),
            comics = emptyList(),
            progresses = mapOf(bookLocal.url to Store.BookProgress(10, 1, 0)),
        )
        val remote = ShijuanBackup.BackupData(
            exportedAt = 20_000L,
            novels = listOf(
                ShelfItem(bookLocal, chapterIndex = 25, chapterName = "第25章", pageIndex = 3, addedAt = 100L, lastReadAt = 8000L),
                ShelfItem(bookRemoteOnly, chapterIndex = 5, chapterName = "第5章", pageIndex = 0, addedAt = 300L, lastReadAt = 5000L),
            ),
            comics = listOf(comicRemoteOnly),
            progresses = mapOf(bookLocal.url to Store.BookProgress(25, 3, 0)),
        )

        val merged = ShijuanBackup.mergeBackupData(local, remote, includeNewShelfBooks = false)
        assertEquals(1, merged.novels.size)
        assertEquals(25, merged.novels[0].chapterIndex)
        assertEquals(3, merged.novels[0].pageIndex)
        assertTrue(merged.comics.isEmpty())
    }

    @Test
    fun findNewerRemoteProgressDetectsNewerAndIgnoresOlderOrIdentical() {
        val book = Book(name = "诡秘之主", author = "爱潜水的乌贼", url = "https://example.com/gm", sourceId = "deqixs")
        val local = ShijuanBackup.BackupData(
            exportedAt = 10_000L,
            novels = listOf(ShelfItem(book, chapterIndex = 40, chapterName = "第40章", pageIndex = 2, addedAt = 100L, lastReadAt = 50_000L)),
            comics = emptyList(),
            progresses = mapOf(book.url to Store.BookProgress(40, 2, 0)),
        )

        // 远端更新时间更新、章节更靠后 → 应触发提示
        val newerRemote = ShijuanBackup.BackupData(
            exportedAt = 20_000L,
            novels = listOf(ShelfItem(book, chapterIndex = 58, chapterName = "第58章 塔罗会", pageIndex = 4, addedAt = 100L, lastReadAt = 90_000L)),
            comics = emptyList(),
            progresses = mapOf(book.url to Store.BookProgress(58, 4, 0)),
        )
        val hint = CloudSyncManager.findNewerRemoteProgress(
            localData = local,
            remoteData = newerRemote,
            bookUrl = book.url,
            sourceId = book.sourceId,
            currentChapterIndex = 40,
            currentPageIndex = 2,
            remoteDevice = "Xiaomi Pad",
            remoteEtag = "etag-2",
        )
        assertNotNull(hint)
        assertEquals(58, hint!!.chapterIndex)
        assertEquals("第58章 塔罗会", hint.chapterName)
        assertEquals(4, hint.pageIndex)
        assertEquals("Xiaomi Pad", hint.remoteDevice)
        assertEquals("etag-2", hint.remoteEtag)

        // 远端时间更旧 → 不提示
        val olderRemote = ShijuanBackup.BackupData(
            exportedAt = 20_000L,
            novels = listOf(ShelfItem(book, chapterIndex = 20, chapterName = "第20章", pageIndex = 0, addedAt = 100L, lastReadAt = 10_000L)),
            comics = emptyList(),
            progresses = mapOf(book.url to Store.BookProgress(20, 0, 0)),
        )
        assertNull(
            CloudSyncManager.findNewerRemoteProgress(local, olderRemote, book.url, book.sourceId, 40, 2)
        )

        // 远端位置与本机完全相同 → 不提示
        val samePosRemote = ShijuanBackup.BackupData(
            exportedAt = 20_000L,
            novels = listOf(ShelfItem(book, chapterIndex = 40, chapterName = "第40章", pageIndex = 2, addedAt = 100L, lastReadAt = 90_000L)),
            comics = emptyList(),
            progresses = mapOf(book.url to Store.BookProgress(40, 2, 0)),
        )
        assertNull(
            CloudSyncManager.findNewerRemoteProgress(local, samePosRemote, book.url, book.sourceId, 40, 2)
        )

        // 同一章节、页码更靠后 → 应提示跳转页码
        val sameChFurtherPage = ShijuanBackup.BackupData(
            exportedAt = 20_000L,
            novels = listOf(ShelfItem(book, chapterIndex = 40, chapterName = "第40章", pageIndex = 6, addedAt = 100L, lastReadAt = 50_200L)),
            comics = emptyList(),
            progresses = mapOf(book.url to Store.BookProgress(40, 6, 0)),
        )
        val pageHint = CloudSyncManager.findNewerRemoteProgress(local, sameChFurtherPage, book.url, book.sourceId, 40, 2)
        assertNotNull(pageHint)
        assertEquals(40, pageHint!!.chapterIndex)
        assertEquals(6, pageHint.pageIndex)
    }

    @Test
    fun defaultD1EndpointUsesPagesDevDomain() {
        assertEquals("https://shijuan-sync.pages.dev", CloudSyncManager.DEFAULT_D1_ENDPOINT)
        assertEquals("https://shijuan-sync.pages.dev", CloudSyncConfig().d1Endpoint)
    }

    @Test
    fun formatConnectionErrorMapsNetworkAndPreservesFriendlyMessages() {
        assertEquals(
            "连接失败（ERR_DNS）",
            CloudSyncManager.formatConnectionError(UnknownHostException("Unable to resolve host \"shijuan-sync.us.ci\": No address associated with hostname")),
        )
        assertEquals(
            "连接失败（ERR_TIMEOUT）",
            CloudSyncManager.formatConnectionError(SocketTimeoutException("connect timed out")),
        )
        assertEquals(
            "连接失败（ERR_CONNECT）",
            CloudSyncManager.formatConnectionError(ConnectException("Failed to connect to /1.2.3.4:443")),
        )
        assertEquals(
            "连接失败（ERR_SSL）",
            CloudSyncManager.formatConnectionError(SSLException("Handshake failed")),
        )
        assertEquals(
            "连接失败（ERR_NETWORK）",
            CloudSyncManager.formatConnectionError(IOException("unexpected end of stream")),
        )
        assertEquals(
            "连接失败（HTTP 502）",
            CloudSyncManager.formatConnectionError(IOException("连接失败（HTTP 502）")),
        )
        assertEquals(
            "连接失败（HTTP 502）",
            CloudSyncManager.formatConnectionError(IllegalStateException("连接失败（HTTP 502）")),
        )
        assertEquals(
            "连接失败（HTTP 503）",
            CloudSyncManager.formatConnectionError(IllegalStateException("服务端返回 HTTP 503")),
        )
        assertEquals(
            "请填写以 http:// 或 https:// 开头的服务地址",
            CloudSyncManager.formatConnectionError(IllegalArgumentException("请填写以 http:// 或 https:// 开头的服务地址")),
        )
        assertEquals(
            "同步码校验失败（HTTP 401）",
            CloudSyncManager.formatConnectionError(IOException("同步码校验失败（HTTP 401）")),
        )
        assertEquals(
            "连接失败（ERR_UNKNOWN）",
            CloudSyncManager.formatConnectionError(RuntimeException("raw internal failure")),
        )
    }
}
