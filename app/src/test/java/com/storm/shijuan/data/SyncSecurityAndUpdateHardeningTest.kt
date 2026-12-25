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

    @Test
    fun staleOfflineDeviceDoesNotResurrectGcDeletedItemsWhilePreservingPostHorizonEdits() {
        val dayMs = 24L * 3600L * 1000L
        val tSyncB = 10L * dayMs
        val tDeleted = 50L * dayMs
        val tHorizon = tDeleted // 设备 A 已 GC 掉 tDeleted 的墓碑，将 horizon 推进到 tDeleted
        val tNow = 240L * dayMs

        val oldNote = BookNoteEntry(
            id = "old-deleted-note",
            bookUrl = "https://book.test/old",
            bookTitle = "旧书",
            chapterIndex = 0,
            quote = "已被删除并 GC 的笔记",
            createdAt = 5L * dayMs,
            updatedAt = 8L * dayMs, // <= tHorizon
        )
        val newLocalNote = BookNoteEntry(
            id = "new-post-horizon-note",
            bookUrl = "https://book.test/new",
            bookTitle = "新书",
            chapterIndex = 1,
            quote = "离线期间新写的笔记",
            createdAt = tHorizon + 10L * dayMs,
            updatedAt = tHorizon + 10L * dayMs, // > tHorizon
        )
        val oldNovel = ShelfItem(
            book = Book(name = "已删旧书", url = "https://book.test/old", sourceId = "qq"),
            addedAt = 5L * dayMs,
            lastReadAt = 8L * dayMs, // <= tHorizon
        )
        val newNovel = ShelfItem(
            book = Book(name = "离线新加书", url = "https://book.test/new", sourceId = "qq"),
            addedAt = tHorizon + 5L * dayMs,
            lastReadAt = tHorizon + 5L * dayMs, // > tHorizon
        )
        val oldComic = Comic(name = "已删旧漫", url = "https://comic.test/old", sourceId = "copymanga")
        val oldComicRec = ComicRecord(comic = oldComic, chapterIndex = 3, lastReadAt = 8L * dayMs)

        // 云端已经 GC 掉旧墓碑（tombstones 为空），但保留了 tombstoneHorizonMs = tHorizon
        val remoteCloud = ShijuanBackup.BackupData(
            exportedAt = tNow,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            notes = emptyList(),
            tombstones = emptyList(),
            tombstoneHorizonMs = tHorizon,
            deviceWatermarks = mapOf("dev-A" to tNow),
        )
        // 长期离线设备 B（上次同步在 tSyncB < tHorizon）恢复联网
        val staleLocalB = ShijuanBackup.BackupData(
            exportedAt = tNow,
            novels = listOf(oldNovel, newNovel),
            comics = listOf(oldComic),
            comicRecords = listOf(oldComicRec),
            progresses = emptyMap(),
            notes = listOf(oldNote, newLocalNote),
            highlights = NoteQueryEngine.toLegacyHighlightsMap(listOf(oldNote, newLocalNote)),
        )

        assertTrue(TombstoneLogic.isStaleDevice(tSyncB, remoteCloud.tombstoneHorizonMs))
        val merged = ShijuanBackup.mergeBackupData(
            local = staleLocalB,
            remote = remoteCloud,
            localLastSyncAt = tSyncB,
            localDeviceId = "dev-B",
            nowMs = tNow,
        )
        // horizon 之前的已删旧数据不得复活
        assertEquals(listOf("new-post-horizon-note"), merged.notes.map { it.id })
        assertEquals(listOf("https://book.test/new"), merged.novels.map { it.book.url })
        assertTrue(merged.comics.isEmpty())
        assertEquals(tHorizon, merged.tombstoneHorizonMs)
        assertEquals(tNow, merged.deviceWatermarks["dev-B"])

        // 全新设备首次接入（localLastSyncAt == 0L）不得误删本地已有书架
        assertFalse(TombstoneLogic.isStaleDevice(0L, remoteCloud.tombstoneHorizonMs))
        val freshDeviceMerged = ShijuanBackup.mergeBackupData(
            local = staleLocalB,
            remote = remoteCloud,
            localLastSyncAt = 0L,
            localDeviceId = "dev-C",
            nowMs = tNow,
        )
        assertEquals(2, freshDeviceMerged.novels.size)
        assertEquals(2, freshDeviceMerged.notes.size)
        assertEquals(1, freshDeviceMerged.comics.size)
    }

    @Test
    fun markRestoredPreservesLwwTombstoneAndConvergesAcrossDevices() {
        val dir = Files.createTempDirectory("slim_tomb_restore").toFile()
        try {
            val storeA = TombstoneStore(File(dir, "tomb_a.json")) { "dev-A" }
            val entityId = DeletedEntry.novelEntityId("qq", "https://book.test/readd")
            // 1. 设备 A 在 t=5000 删除书籍，t=7000 重新加回书架
            storeA.recordDeletion(DeletedEntry.TYPE_NOVEL, entityId, deletedAt = 5_000L)
            storeA.markRestored(DeletedEntry.TYPE_NOVEL, entityId, restoredAt = 7_000L)

            val entriesA = storeA.all(nowMs = 8_000L)
            assertEquals(1, entriesA.size)
            assertEquals(5_000L, entriesA[0].deletedAt)
            assertEquals(7_000L, entriesA[0].restoredAt)
            assertFalse(entriesA[0].isCurrentlyDeleted)

            // 持久化重载后 restoredAt 保持不丢
            val reloadedA = TombstoneStore(File(dir, "tomb_a.json")) { "dev-A" }
            assertEquals(7_000L, reloadedA.all(nowMs = 8_000L).single().restoredAt)

            // 2. 设备 B 仅同步过 t=5000 的删除墓碑（restoredAt=0），与设备 A 合并后应收敛为已恢复
            val staleTombB = listOf(
                DeletedEntry(entityId, DeletedEntry.TYPE_NOVEL, deletedAt = 5_000L, deviceId = "dev-A", revision = 1L, restoredAt = 0L)
            )
            val novel = ShelfItem(
                book = Book(name = "重加之书", url = "https://book.test/readd", sourceId = "qq"),
                addedAt = 7_000L,
                lastReadAt = 7_000L,
            )
            val cloudA = ShijuanBackup.BackupData(
                exportedAt = 8_000L,
                novels = listOf(novel),
                comics = emptyList(),
                progresses = emptyMap(),
                tombstones = entriesA,
            )
            val localB = ShijuanBackup.BackupData(
                exportedAt = 6_000L,
                novels = emptyList(),
                comics = emptyList(),
                progresses = emptyMap(),
                tombstones = staleTombB,
            )
            val merged = ShijuanBackup.mergeBackupData(localB, cloudA, nowMs = 8_000L)
            assertEquals(1, merged.novels.size)
            assertEquals(7_000L, merged.tombstones.single().restoredAt)
            assertFalse(merged.tombstones.single().isCurrentlyDeleted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun watermarkAwareGcAdvancesHorizonOnlyWhenAllActiveDevicesAcked() {
        val dayMs = 24L * 3600L * 1000L
        val deletedAt = 10L * dayMs
        val now = 60L * dayMs // 仅过 50 天（< 180 天 TTL）
        val tomb = DeletedEntry("n-ack", DeletedEntry.TYPE_NOTE, deletedAt, "dev-A", 1L)

        // 场景 1：设备 B 尚未确认（watermark = 5d < deletedAt），不得提前 GC
        val resNotAcked = TombstoneLogic.mergeAndPruneWithHorizon(
            local = listOf(tomb),
            remote = emptyList(),
            existingHorizonMs = 0L,
            deviceWatermarks = mapOf("dev-A" to now, "dev-B" to 5L * dayMs),
            nowMs = now,
        )
        assertEquals(1, resNotAcked.tombstones.size)
        assertEquals(0L, resNotAcked.tombstoneHorizonMs)

        // 场景 2：所有活跃设备（A 和 B）均在 deletedAt + 30d 之后完成过同步 -> 可安全 GC 并推进 horizon
        val resAllAcked = TombstoneLogic.mergeAndPruneWithHorizon(
            local = listOf(tomb),
            remote = emptyList(),
            existingHorizonMs = 0L,
            deviceWatermarks = mapOf(
                "dev-A" to now,
                "dev-B" to (deletedAt + DeletedEntry.ACK_SAFETY_BUFFER_MS + 1_000L),
            ),
            nowMs = now,
        )
        assertTrue(resAllAcked.tombstones.isEmpty())
        assertEquals(deletedAt, resAllAcked.tombstoneHorizonMs)
        assertEquals(1, resAllAcked.prunedCount)
    }

    @Test
    fun shijuanBackupV5RoundTripsHorizonWatermarksAndRestoredAtAndIgnoresWatermarksInFingerprint() {
        val v5 = ShijuanBackup.BackupData(
            exportedAt = 1_765_780_005_000L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            tombstones = listOf(
                DeletedEntry(
                    entityId = "n-restored",
                    entityType = DeletedEntry.TYPE_NOTE,
                    deletedAt = 1_765_780_000_000L,
                    deviceId = "dev-A",
                    revision = 2L,
                    restoredAt = 1_765_780_003_000L,
                )
            ),
            tombstoneHorizonMs = 1_765_700_000_000L,
            deviceWatermarks = mapOf("dev-A" to 1_765_780_005_000L, "dev-B" to 1_765_770_000_000L),
        )

        val encoded = ShijuanBackup.encode(v5)
        val decoded = ShijuanBackup.parseFromBytes(encoded)
        assertEquals(1_765_700_000_000L, decoded.tombstoneHorizonMs)
        assertEquals(mapOf("dev-A" to 1_765_780_005_000L, "dev-B" to 1_765_770_000_000L), decoded.deviceWatermarks)
        assertEquals(1, decoded.tombstones.size)
        assertEquals(1_765_780_003_000L, decoded.tombstones[0].restoredAt)

        // v4 向下兼容读取
        val v4Bytes = ShijuanBackup.encodeWithVersion(v5, version = 4)
        val v4Decoded = ShijuanBackup.parseFromBytes(v4Bytes)
        assertEquals(0L, v4Decoded.tombstoneHorizonMs)
        assertTrue(v4Decoded.deviceWatermarks.isEmpty())
        assertEquals(1, v4Decoded.tombstones.size)
        assertEquals(0L, v4Decoded.tombstones[0].restoredAt)

        // 仅设备水位时间戳变化不应改变内容指纹（避免无意义空转上传）
        val sameContentDiffWatermark = v5.copy(deviceWatermarks = mapOf("dev-A" to 1_765_799_999_999L))
        assertEquals(
            ShijuanBackup.contentFingerprint(v5),
            ShijuanBackup.contentFingerprint(sameContentDiffWatermark),
        )
    }
}

