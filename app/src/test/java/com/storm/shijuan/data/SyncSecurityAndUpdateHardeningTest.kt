package com.storm.shijuan.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SyncSecurityAndUpdateHardeningTest {

    @After
    fun tearDown() {
        SecureStore.resetBackend()
    }

    @Test
    fun tombstonePreventsOfflineNoteAndHighlightResurrection() {
        val noteX = BookNoteEntry(
            id = "note-x",
            bookUrl = "https://book.test/1",
            bookTitle = "三体",
            chapterIndex = 0,
            quote = "物理学不存在了。",
            annotation = "旧批注",
            createdAt = 1_000L,
            updatedAt = 2_000L,
        )
        val noteKeep = BookNoteEntry(
            id = "note-keep",
            bookUrl = "https://book.test/1",
            bookTitle = "三体",
            chapterIndex = 1,
            quote = "给岁月以文明。",
            createdAt = 1_500L,
            updatedAt = 1_500L,
        )

        // 设备 A 在 t=5000 删除了 noteX 并上传云端
        val cloudFromA = ShijuanBackup.BackupData(
            exportedAt = 5_000L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            notes = listOf(noteKeep),
            highlights = NoteQueryEngine.toLegacyHighlightsMap(listOf(noteKeep)),
            tombstones = listOf(
                DeletedEntry(
                    entityId = noteX.id,
                    entityType = DeletedEntry.TYPE_NOTE,
                    deletedAt = 5_000L,
                    deviceId = "dev-A",
                    revision = 1L,
                )
            ),
        )

        // 离线设备 B 仍有旧 noteX 与旧版 highlights 投影，在 t=6000 恢复联网执行双向合并
        val localOnB = ShijuanBackup.BackupData(
            exportedAt = 6_000L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            notes = listOf(noteX, noteKeep),
            highlights = NoteQueryEngine.toLegacyHighlightsMap(listOf(noteX, noteKeep)),
            tombstones = emptyList(),
        )

        val merged = ShijuanBackup.mergeBackupData(local = localOnB, remote = cloudFromA, nowMs = 6_000L)
        assertEquals(listOf("note-keep"), merged.notes.map { it.id })
        // 确认也不会通过旧版 highlights 复活
        assertFalse(merged.highlights["https://book.test/1"]?.get(0)?.contains(noteX.quote) == true)
        assertEquals(1, merged.tombstones.size)

        // LWW：如果在删除之后（t=8000）用户重新编辑了 noteX，新时间戳 > deletedAt，允许恢复
        val reEdited = noteX.copy(annotation = "重新编辑", updatedAt = 8_000L)
        val mergedAfterReEdit = ShijuanBackup.mergeBackupData(
            local = localOnB.copy(notes = listOf(reEdited, noteKeep)),
            remote = cloudFromA,
            nowMs = 8_000L,
        )
        assertTrue(mergedAfterReEdit.notes.any { it.id == "note-x" && it.annotation == "重新编辑" })
    }

    @Test
    fun tombstonePreventsNovelAndComicShelfResurrectionAndAllowsReAdd() {
        val novel = ShelfItem(
            book = Book(name = "诡秘之主", url = "https://book.test/lotm", sourceId = "qq"),
            addedAt = 1_000L,
            lastReadAt = 2_000L,
        )
        val comic = Comic(name = "芙莉莲", url = "https://comic.test/frieren", sourceId = "copymanga")
        val comicRec = ComicRecord(comic = comic, chapterIndex = 5, lastReadAt = 2_000L)

        val cloudDeleted = ShijuanBackup.BackupData(
            exportedAt = 5_000L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            tombstones = listOf(
                DeletedEntry(DeletedEntry.novelEntityId("qq", novel.book.url), DeletedEntry.TYPE_NOVEL, 5_000L, "dev-A", 1L),
                DeletedEntry(DeletedEntry.comicEntityId("copymanga", comic.url), DeletedEntry.TYPE_COMIC, 5_000L, "dev-A", 2L),
            ),
        )
        val offlineDeviceB = ShijuanBackup.BackupData(
            exportedAt = 6_000L,
            novels = listOf(novel),
            comics = listOf(comic),
            comicRecords = listOf(comicRec),
            progresses = emptyMap(),
        )

        val merged = ShijuanBackup.mergeBackupData(offlineDeviceB, cloudDeleted, nowMs = 6_000L)
        assertTrue(merged.novels.isEmpty())
        assertTrue(merged.comics.isEmpty())

        // 重新加回书架（新 addedAt = 7000 > deletedAt = 5000）应允许恢复
        val reAddedNovel = novel.copy(addedAt = 7_000L, lastReadAt = 7_000L)
        val mergedReAdded = ShijuanBackup.mergeBackupData(
            offlineDeviceB.copy(novels = listOf(reAddedNovel)),
            cloudDeleted,
            nowMs = 7_000L,
        )
        assertEquals(1, mergedReAdded.novels.size)
    }

    @Test
    fun tombstoneGcPrunesExpiredAndEnforcesMaxCap() {
        val now = 200L * 24L * 3600L * 1000L
        val expired = DeletedEntry("old", DeletedEntry.TYPE_NOTE, now - DeletedEntry.RETENTION_MS - 1_000L, "d1", 1L)
        val fresh = DeletedEntry("new", DeletedEntry.TYPE_NOTE, now - 10_000L, "d1", 2L)

        val pruned = TombstoneLogic.prune(listOf(expired, fresh), nowMs = now)
        assertEquals(listOf("new"), pruned.map { it.entityId })

        // 验证 2000 条上限按最旧 deletedAt 淘汰
        val bulk = (1..2050).map { i ->
            DeletedEntry("id-$i", DeletedEntry.TYPE_NOTE, now - (2050 - i) * 1000L, "d1", i.toLong())
        }
        val capped = TombstoneLogic.prune(bulk, nowMs = now)
        assertEquals(DeletedEntry.MAX_TOMBSTONES, capped.size)
        assertTrue(capped.any { it.entityId == "id-2050" })
        assertFalse(capped.any { it.entityId == "id-1" })
    }

    @Test
    fun shijuanBackupV4RoundTripsTombstonesAndReadsV3() {
        val dir = Files.createTempDirectory("slim_tomb_store").toFile()
        try {
            val ts = TombstoneStore(File(dir, "tomb.json")) { "device-1" }
            ts.recordDeletion(DeletedEntry.TYPE_NOTE, "n-1", deletedAt = 1_765_780_000_000L)
            val reloaded = TombstoneStore(File(dir, "tomb.json")) { "device-1" }
            assertEquals(1, reloaded.all(nowMs = 1_765_780_001_000L).size)

            val v4 = ShijuanBackup.BackupData(
                exportedAt = 1_765_780_001_000L,
                novels = emptyList(),
                comics = emptyList(),
                progresses = emptyMap(),
                tombstones = reloaded.all(nowMs = 1_765_780_001_000L),
            )
            val encoded = ShijuanBackup.encode(v4)
            val decoded = ShijuanBackup.parseFromBytes(encoded)
            assertEquals(1, decoded.tombstones.size)
            assertEquals("n-1", decoded.tombstones[0].entityId)
            assertEquals("device-1", decoded.tombstones[0].deviceId)

            // v3 向下兼容读取
            val v3Bytes = ShijuanBackup.encodeWithVersion(v4, version = 3)
            val v3Decoded = ShijuanBackup.parseFromBytes(v3Bytes)
            assertTrue(v3Decoded.tombstones.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun secureStoreFailsClosedWithoutPlaintextDowngradeAndSupportsFakeBackend() {
        // 1. Keystore 失败时必须抛异常，绝不返回明文
        SecureStore.setBackendForTest(FailingSecureStoreBackend())
        val failResult = SecureStore.encryptResult("secret-sync-code-1234")
        assertTrue(failResult.isFailure)
        assertTrue(failResult.exceptionOrNull() is SecureStoreException)

        // 2. 测试环境显式注入 FakeSecureStoreBackend 正常加解密
        SecureStore.setBackendForTest(FakeSecureStoreBackend())
        val cipher = SecureStore.encrypt("secret-sync-code-1234")
        assertTrue(cipher.startsWith(SecureStore.PREFIX))
        assertNotEquals("secret-sync-code-1234", cipher)
        assertEquals("secret-sync-code-1234", SecureStore.decrypt(cipher))

        // 3. 保留旧版无前缀明文透明读取兼容
        assertEquals("legacy_cookie=abc", SecureStore.decrypt("legacy_cookie=abc"))
    }

    @Test
    fun chapterFingerprintDetectsLatestChapterRevisionWithoutNotification() {
        val fp1 = ChapterFingerprint("https://src/ch/100", "第一百章 初版", index = 99)
        val fp2 = ChapterFingerprint("https://src/ch/100-rev", "第一百章 修订版", index = 99)

        val (baseline, notify0) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = null,
            isComic = false,
            sourceId = "s1",
            url = "https://src/book/1",
            name = "测试小说",
            knownLocalCount = 100,
            currentReadCount = 100,
            remoteCount = 100,
            latestChapterName = fp1.chapterTitle,
            nowMs = 1_000L,
            latestFingerprint = fp1,
        )
        assertFalse(notify0)
        assertFalse(baseline!!.hasRevision)
        assertEquals("", baseline.badgeText())

        // 章节总数仍为 100，但最新章 URL/标题发生变化 -> 点亮书架修订角标，但不弹系统通知
        val (revised, notifyRev) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = baseline,
            isComic = false,
            sourceId = "s1",
            url = "https://src/book/1",
            name = "测试小说",
            knownLocalCount = 100,
            currentReadCount = 100,
            remoteCount = 100,
            latestChapterName = fp2.chapterTitle,
            nowMs = 2_000L,
            latestFingerprint = fp2,
        )
        assertFalse("章节修订不应弹系统通知", notifyRev)
        assertTrue(revised!!.hasRevision)
        assertTrue(revised.hasAnyUpdate)
        assertEquals("最新章已更新", revised.badgeText())
        assertEquals(fp2, revised.latestFingerprint)

        // 读到最新章后自动清除修订角标
        val cleared = ShelfUpdateLogic.onChapterRead(
            existing = revised,
            isComic = false,
            sourceId = "s1",
            url = "https://src/book/1",
            name = "测试小说",
            chapterIndex = 99,
            totalChapters = 100,
        )
        assertFalse(cleared!!.hasRevision)
        assertEquals("", cleared.badgeText())
    }

    @Test
    fun netWithForceRefreshIsScopedToCurrentThreadOnly() {
        assertFalse(Net.isForceRefreshActive())
        var insideFlag = false
        var otherThreadFlag = true
        Net.withForceRefresh {
            insideFlag = Net.isForceRefreshActive()
            val t = Thread { otherThreadFlag = Net.isForceRefreshActive() }
            t.start()
            t.join()
        }
        assertTrue(insideFlag)
        assertFalse(otherThreadFlag)
        assertFalse(Net.isForceRefreshActive())
    }
}
