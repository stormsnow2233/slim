package com.storm.shijuan.data

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

        // 第 1 次检测到最新章 URL/标题变化 -> 先进入待确认态（防单次抖动假更新），不点亮角标也不弹通知
        val (pendingRev, notifyRev1) = ShelfUpdateLogic.onRemoteChaptersChecked(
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
        assertFalse("单次修订抖动不应弹系统通知", notifyRev1)
        assertFalse("单次检测不应直接点亮修订角标", pendingRev!!.hasRevision)
        assertEquals(1, pendingRev.pendingRevisionHits)
        assertEquals(fp2, pendingRev.pendingRevisionFingerprint)
        assertEquals("", pendingRev.badgeText())

        // 连续第 2 次检测到一致的修订变化 -> 正式确认为有效修订，点亮书架修订角标，仍不弹系统通知
        val (revised, notifyRev2) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = pendingRev,
            isComic = false,
            sourceId = "s1",
            url = "https://src/book/1",
            name = "测试小说",
            knownLocalCount = 100,
            currentReadCount = 100,
            remoteCount = 100,
            latestChapterName = fp2.chapterTitle,
            nowMs = 3_000L,
            latestFingerprint = fp2,
        )
        assertFalse("章节修订不应弹系统通知", notifyRev2)
        assertTrue(revised!!.hasRevision)
        assertTrue(revised.hasAnyUpdate)
        assertEquals(0, revised.pendingRevisionHits)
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

    @Test
    fun fingerprintNormalizationSuppressesEphemeralUrlTimestampsPrefixesAndTocReordering() {
        // 1. 临时 token/ts/sign 查询参数与切换镜像域名不应触发假更新
        val urlBase = ChapterFingerprint("https://cdn1.example.com/book/1/ch100.html?cid=100&token=aaa&ts=1000", "第100章 终局", 99)
        val urlRotated = ChapterFingerprint("https://cdn2.example.com/book/1/ch100.html?ts=2000&sign=zzz&cid=100", "第100章 终局", 99)
        assertFalse(FingerprintNormalizer.hasContentChange(urlBase, urlRotated, "qq"))

        // 2. 章节标题中的更新时间后缀不应触发假更新
        val titleTime1 = ChapterFingerprint("https://src.test/ch/100", "第100章 终局 [2026-12-25 12:00]", 99)
        val titleTime2 = ChapterFingerprint("https://src.test/ch/100", "第100章 终局 （2026年12月25日 18:30更新）", 99)
        assertFalse(FingerprintNormalizer.hasContentChange(titleTime1, titleTime2, "qq"))

        // 3. 书源自动添加或变换章节序号前缀不应触发假更新
        val prefix1 = ChapterFingerprint("https://src.test/ch/100", "第100章 终局", 99)
        val prefix2 = ChapterFingerprint("https://src.test/ch/100", "100. 终局", 99)
        val prefix3 = ChapterFingerprint("https://src.test/ch/100", "【100】终局", 99)
        assertFalse(FingerprintNormalizer.hasContentChange(prefix1, prefix2, "qq"))
        assertFalse(FingerprintNormalizer.hasContentChange(prefix1, prefix3, "qq"))

        // 4. 漫画源/自定义源目录重排导致 index 漂移时，归一化策略忽略 index 不误报
        val comic1 = ChapterFingerprint("https://copymanga.site/comic/1/ch99", "第99话 决战", 98)
        val comicReordered = ChapterFingerprint("https://copymanga.site/comic/1/ch99", "99. 决战", 99)
        assertFalse(FingerprintNormalizer.hasContentChange(comic1, comicReordered, "copymanga"))
        assertFalse(FingerprintNormalizer.hasContentChange(comic1, comicReordered, "custom_biquge"))

        // 5. 番茄源 URL 策略 ignoreUrl=true：仅 URL 变化而标题未变不误报；标题真实改变才判定变化
        val fanqie1 = ChapterFingerprint("https://fanqie.tmp/item?id=111", "第100章 初版", 99)
        val fanqieTmpUrl = ChapterFingerprint("https://fanqie.tmp/item?id=999", "第100章 初版", 99)
        val fanqieRealRev = ChapterFingerprint("https://fanqie.tmp/item?id=999", "第100章 重写版", 99)
        assertFalse(FingerprintNormalizer.hasContentChange(fanqie1, fanqieTmpUrl, "fanqie_api"))
        assertTrue(FingerprintNormalizer.hasContentChange(fanqie1, fanqieRealRev, "fanqie_api"))

        // 6. 单次抖动后若下次检测恢复原指纹，待确认计数自动清零，绝不残留假更新
        val (base, _) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = null, isComic = false, sourceId = "qq", url = "https://b/1", name = "书",
            knownLocalCount = 100, currentReadCount = 100, remoteCount = 100,
            latestChapterName = "第100章 原版", nowMs = 1_000L, latestFingerprint = prefix1,
        )
        val glitch = ChapterFingerprint("https://src.test/ch/100-glitch", "第100章 瞬态抖动", 99)
        val (afterGlitch, _) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = base, isComic = false, sourceId = "qq", url = "https://b/1", name = "书",
            knownLocalCount = 100, currentReadCount = 100, remoteCount = 100,
            latestChapterName = glitch.chapterTitle, nowMs = 2_000L, latestFingerprint = glitch,
        )
        assertFalse(afterGlitch!!.hasRevision)
        assertEquals(1, afterGlitch.pendingRevisionHits)
        val (recovered, _) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = afterGlitch, isComic = false, sourceId = "qq", url = "https://b/1", name = "书",
            knownLocalCount = 100, currentReadCount = 100, remoteCount = 100,
            latestChapterName = prefix1.chapterTitle, nowMs = 3_000L, latestFingerprint = prefix1,
        )
        assertFalse(recovered!!.hasRevision)
        assertEquals(0, recovered.pendingRevisionHits)
    }

    @Test
    fun batchChecksIsolateHangingSourceTimeoutAndAllowOtherBooksToFinish() = runBlocking {
        val books = listOf("hang-book", "fast-1", "fast-2", "fast-3", "fast-4")
        var flushed = emptyList<String>()
        var flushCancelled = true

        val summary = ShelfUpdateLogic.runBatchChecks(
            items = books,
            maxConcurrency = 3,
            perItemTimeoutMs = 120L,
            onFlushPartial = { completed, cancelled ->
                flushed = completed
                flushCancelled = cancelled
            },
        ) { id ->
            if (id == "hang-book") {
                delay(5_000L) // 模拟某个书源彻底卡死
                id
            } else {
                delay(20L)
                id
            }
        }

        assertFalse(summary.cancelled)
        assertFalse(flushCancelled)
        assertEquals(1, summary.timedOutCount)
        assertEquals(0, summary.failedCount)
        assertEquals(4, summary.succeededCount)
        assertEquals(setOf("fast-1", "fast-2", "fast-3", "fast-4"), flushed.toSet())
    }

    @Test
    fun batchChecksPersistPartialResultsWhenCancelledMidRun() = runBlocking {
        val fastDoneLatch = CountDownLatch(2)
        var flushedOnCancel = emptyList<String>()
        var flushSawCancelled = false
        var caughtCancel = false

        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            try {
                ShelfUpdateLogic.runBatchChecks(
                    items = listOf("fast-1", "fast-2", "slow-1", "slow-2"),
                    maxConcurrency = 3,
                    perItemTimeoutMs = 5_000L,
                    onFlushPartial = { completed, cancelled ->
                        flushedOnCancel = completed
                        flushSawCancelled = cancelled
                    },
                ) { id ->
                    if (id.startsWith("fast")) {
                        delay(15L)
                        fastDoneLatch.countDown()
                        id
                    } else {
                        delay(4_000L) // 模拟 JobService 在慢书源未完成时被系统中止
                        id
                    }
                }
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }

        assertTrue("快书源应在取消前完成", fastDoneLatch.await(2, TimeUnit.SECONDS))
        // 稍等完成结果写入列表后模拟 JobService.onStopJob 取消协程
        delay(40L)
        job.cancel()
        job.join()

        assertTrue("CancellationException 不得被吞掉", caughtCancel)
        assertTrue("onFlushPartial 应感知到取消状态", flushSawCancelled)
        assertEquals("系统中止时已完成的部分结果必须被保存", setOf("fast-1", "fast-2"), flushedOnCancel.toSet())
    }

    @Test
    fun batchChecksAndLogicNeverOverwriteBaselineOrClearUpdateOn429Or403Failure() = runBlocking {
        val fp1 = ChapterFingerprint("https://src/ch/105", "第105章 新章", index = 104)
        val existingRecord = ShelfUpdateRecord(
            key = ShelfUpdateRecord.keyOf("https://src/book/a", "qq", isComic = false),
            isComic = false,
            sourceId = "qq",
            url = "https://src/book/a",
            name = "测试作品",
            baselineCount = 100,
            latestCount = 105,
            latestChapterName = "第105章 新章",
            lastCheckedAt = 1_000L,
            lastUpdatedAt = 1_000L,
            notifiedCount = 105,
            latestFingerprint = fp1,
            hasRevision = true,
        )
        val recordsMap = LinkedHashMap<String, ShelfUpdateRecord>().apply {
            put(existingRecord.key, existingRecord)
        }

        val summary = ShelfUpdateLogic.runBatchChecks<String, ShelfUpdateRecord>(
            items = listOf("http-429", "http-403", "empty-toc"),
            maxConcurrency = 3,
            perItemTimeoutMs = 1_000L,
            onFlushPartial = { completed, _ ->
                completed.forEach { rec -> recordsMap[rec.key] = rec }
            },
        ) { mode ->
            when (mode) {
                "http-429" -> throw RuntimeException("HTTP 429 Too Many Requests")
                "http-403" -> throw RuntimeException("HTTP 403 Forbidden")
                else -> null // 模拟拉取失败返回空目录
            }
        }

        assertEquals(0, summary.succeededCount)
        assertEquals(3, summary.failedCount)
        assertEquals(0, summary.timedOutCount)

        // 验证既有更新记录未被覆盖、基线未回退、原有未看章数与修订标记均未被清除
        val after = recordsMap[existingRecord.key]!!
        assertEquals(100, after.baselineCount)
        assertEquals(105, after.latestCount)
        assertEquals(5, after.unreadCount)
        assertTrue(after.hasRevision)
        assertEquals(fp1, after.latestFingerprint)

        // 即使直接传入 remoteCount = 0 也不得改动既有记录
        val (unchanged, notify) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = existingRecord,
            isComic = false,
            sourceId = "qq",
            url = "https://src/book/a",
            name = "测试作品",
            knownLocalCount = 100,
            currentReadCount = 100,
            remoteCount = 0,
            latestChapterName = "",
            nowMs = 9_999L,
            latestFingerprint = null,
        )
        assertFalse(notify)
        assertEquals(existingRecord, unchanged)
    }

    @Test
    fun syncHighlightsFalsePreservesLocalNotesOnApplyAndRemoteNotesOnSmartMerge() {
        val dir = Files.createTempDirectory("slim_sync_hl_off").toFile()
        try {
            val sp = InMemorySharedPreferences()
            val store = Store(sp, dir)

            val book1 = Book(name = "诡秘之主", author = "爱潜水的乌贼", url = "https://book.test/lotm", sourceId = "qq")
            val book2 = Book(name = "道诡异仙", author = "狐尾的笔", url = "https://book.test/dgyx", sourceId = "qq")
            store.saveShelf(listOf(ShelfItem(book1, chapterIndex = 10, pageIndex = 1, addedAt = 1_000L, lastReadAt = 2_000L)))
            store.saveBookProgress(book1.url, Store.BookProgress(chapterIndex = 10, page = 1, scrollY = 0))

            val localNote = BookNoteEntry(
                id = "local-note-1",
                bookUrl = book1.url,
                bookTitle = book1.name,
                chapterIndex = 10,
                quote = "本机独有批注原文",
                annotation = "绝不能被 syncHighlights=false 清空",
                createdAt = 1_500L,
                updatedAt = 2_000L,
            )
            store.notesStore.upsertNote(localNote, notify = false)
            store.saveBookHighlightsMap(book1.url, mapOf(10 to listOf("本地旧版划线")))

            val remoteNote = BookNoteEntry(
                id = "cloud-note-1",
                bookUrl = book1.url,
                bookTitle = book1.name,
                chapterIndex = 20,
                quote = "云端另一台设备的划线",
                annotation = "云端批注",
                createdAt = 3_000L,
                updatedAt = 4_000L,
            )
            val remoteBackup = ShijuanBackup.BackupData(
                exportedAt = 5_000L,
                novels = listOf(
                    ShelfItem(book1, chapterIndex = 20, pageIndex = 2, addedAt = 1_000L, lastReadAt = 5_000L),
                    ShelfItem(book2, chapterIndex = 3, pageIndex = 0, addedAt = 4_000L, lastReadAt = 4_500L),
                ),
                comics = emptyList(),
                progresses = mapOf(
                    book1.url to Store.BookProgress(chapterIndex = 20, page = 2, scrollY = 0),
                    book2.url to Store.BookProgress(chapterIndex = 3, page = 0, scrollY = 0),
                ),
                notes = listOf(remoteNote),
                highlights = NoteQueryEngine.toLegacyHighlightsMap(listOf(remoteNote)),
                deviceWatermarks = mapOf("dev-A" to 8_000L, "dev-B" to 8_000L),
            )

            // 1. applyBackup(..., includeHighlights = false) 更新书架与进度，但完全不触碰本地 notesStore 与旧版划线映射
            ShijuanBackup.applyBackup(store, remoteBackup, overwrite = true, includeHighlights = false)
            assertEquals(2, store.shelf().size)
            assertEquals(20, store.loadBookProgress(book1.url).chapterIndex)
            assertEquals(listOf("local-note-1"), store.notesStore.allNotes().map { it.id })
            assertEquals(listOf("本地旧版划线"), store.loadAllBookHighlights(book1.url)[10])

            // 即使传入空笔记备份 + overwrite=true，只要 includeHighlights=false 就绝不清空本地笔记
            ShijuanBackup.applyBackup(
                store = store,
                data = remoteBackup.copy(notes = emptyList(), highlights = emptyMap()),
                overwrite = true,
                includeHighlights = false,
            )
            assertEquals(listOf("local-note-1"), store.notesStore.allNotes().map { it.id })
            assertEquals(listOf("本地旧版划线"), store.loadAllBookHighlights(book1.url)[10])

            // 2. 智能双向合并中关闭 syncHighlights 时，上传 cloudTarget 必须保留云端远端笔记与划线，且不泄漏本机笔记墓碑
            val localSnapNoHl = ShijuanBackup.snapshotFromStore(store, includeHighlights = false)
            assertTrue(localSnapNoHl.notes.isEmpty())
            assertTrue(localSnapNoHl.highlights.isEmpty())

            val localNewer = localSnapNoHl.copy(
                exportedAt = 9_000L,
                novels = listOf(
                    ShelfItem(book1, chapterIndex = 30, pageIndex = 4, addedAt = 1_000L, lastReadAt = 9_000L),
                    ShelfItem(book2, chapterIndex = 3, pageIndex = 0, addedAt = 4_000L, lastReadAt = 4_500L),
                ),
                progresses = mapOf(
                    book1.url to Store.BookProgress(chapterIndex = 30, page = 4, scrollY = 0),
                    book2.url to Store.BookProgress(chapterIndex = 3, page = 0, scrollY = 0),
                ),
                tombstones = listOf(
                    DeletedEntry(
                        entityId = remoteNote.id,
                        entityType = DeletedEntry.TYPE_NOTE,
                        deletedAt = 8_500L,
                        deviceId = "dev-B",
                        revision = 1L,
                    )
                ),
            )
            val plan = CloudSyncManager.buildSmartMergePlan(
                local = localNewer,
                remote = remoteBackup,
                syncShelfBooks = true,
                syncHighlights = false,
                localLastSyncAt = 6_000L,
                deviceId = "dev-B",
                nowMs = 10_000L,
            )
            assertTrue(plan.localTarget.notes.isEmpty())
            assertTrue(plan.localTarget.highlights.isEmpty())
            assertTrue(plan.needUpload)
            assertEquals(30, plan.cloudTarget.novels.first { it.book.url == book1.url }.chapterIndex)
            assertEquals(listOf(remoteNote), plan.cloudTarget.notes)
            assertEquals(remoteBackup.highlights, plan.cloudTarget.highlights)
            assertTrue(plan.cloudTarget.tombstones.none { it.entityType == DeletedEntry.TYPE_NOTE && it.entityId == remoteNote.id })

            // 3. 当非笔记数据与云端完全一致且水位已追平时，syncHighlights=false 不得误报本地变更或重复上传
            val idleLocal = remoteBackup.copy(notes = emptyList(), highlights = emptyMap())
            val idlePlan = CloudSyncManager.buildSmartMergePlan(
                local = idleLocal,
                remote = remoteBackup,
                syncShelfBooks = true,
                syncHighlights = false,
                localLastSyncAt = 8_000L,
                deviceId = "dev-B",
                nowMs = 10_000L,
            )
            assertFalse(idlePlan.localChanged)
            assertFalse(idlePlan.needUpload)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deletedLastLegacyHighlightStaysDeletedAcrossSyncsWithoutResurrection() {
        val dirA = Files.createTempDirectory("slim_legacy_hl_a").toFile()
        val dirB = Files.createTempDirectory("slim_legacy_hl_b").toFile()
        try {
            val storeA = Store(InMemorySharedPreferences(), dirA)
            val storeB = Store(InMemorySharedPreferences(), dirB)
            val book = Book(name = "雪中悍刀行", author = "烽火戏诸侯", url = "https://book.test/xz", sourceId = "qq")

            // 模拟旧版本升级前：书架有书，且 SharedPreferences 存有旧版 hl_<md5> 键，尚未迁移
            storeA.saveShelf(listOf(ShelfItem(book, chapterIndex = 1, addedAt = 1_000L, lastReadAt = 2_000L)))
            storeA.saveBookHighlightsMap(book.url, mapOf(0 to listOf("天不生我李淳罡，剑道万古如长夜。")))
            assertFalse(storeA.isLegacyHighlightsMigrated())

            // 设备 A 首次快照触发迁移：旧 hl_<md5> 应迁入 notesStore 并从 SharedPreferences 清理
            val snapA = ShijuanBackup.snapshotFromStore(storeA, includeHighlights = true)
            assertTrue(storeA.isLegacyHighlightsMigrated())
            assertTrue(storeA.loadAllBookHighlights(book.url).isEmpty())
            assertEquals(1, snapA.notes.size)
            assertEquals("天不生我李淳罡，剑道万古如长夜。", snapA.notes.single().quote)

            // 同步到设备 B（覆盖应用会写入兼容 highlights 映射，并标记迁移完成）
            ShijuanBackup.applyBackup(storeB, snapA, overwrite = true, includeHighlights = true)
            assertEquals(1, storeB.notesStore.allNotes().size)
            assertTrue(storeB.isLegacyHighlightsMigrated())
            assertEquals(listOf("天不生我李淳罡，剑道万古如长夜。"), storeB.loadAllBookHighlights(book.url)[0])

            // 用户在设备 B 删除该书最后一条划线：此时旧 hl_<md5> 仍在 SP 中，但快照不得再回退读取它
            val deletedNote = storeB.notesStore.deleteNote(storeB.notesStore.allNotes().single().id)
            assertTrue(deletedNote != null)
            assertTrue(storeB.notesStore.allNotes().isEmpty())

            val snapB = ShijuanBackup.snapshotFromStore(storeB, includeHighlights = true)
            assertTrue(snapB.notes.isEmpty())
            assertTrue(snapB.highlights.isEmpty())
            assertTrue(snapB.tombstones.any { it.entityType == DeletedEntry.TYPE_NOTE && it.entityId == deletedNote!!.id })

            // 设备 B 与云端（仍含旧笔记与旧 highlights）合并并分别应用到 A/B：两台设备均清空且清理残留 hl_ 键
            val merged = ShijuanBackup.mergeBackupData(
                local = snapB,
                remote = snapA,
                nowMs = System.currentTimeMillis() + 5_000L,
                localDeviceId = storeB.syncDeviceId(),
            )
            assertTrue(merged.notes.isEmpty())
            assertTrue(merged.highlights.isEmpty())

            ShijuanBackup.applyBackup(storeB, merged, overwrite = true, includeHighlights = true)
            ShijuanBackup.applyBackup(storeA, merged, overwrite = true, includeHighlights = true)
            assertTrue(storeB.notesStore.allNotes().isEmpty())
            assertTrue(storeB.loadAllBookHighlights(book.url).isEmpty())
            assertTrue(storeA.notesStore.allNotes().isEmpty())
            assertTrue(storeA.loadAllBookHighlights(book.url).isEmpty())

            // 再次跨设备同步仍保持空，绝不复活
            val snapA2 = ShijuanBackup.snapshotFromStore(storeA, includeHighlights = true)
            val snapB2 = ShijuanBackup.snapshotFromStore(storeB, includeHighlights = true)
            val round2 = ShijuanBackup.mergeBackupData(snapA2, snapB2, nowMs = System.currentTimeMillis() + 10_000L)
            assertTrue(round2.notes.isEmpty())
            assertTrue(round2.highlights.isEmpty())

            // 真正的旧版 v2 备份（无 notes 且无笔记墓碑，仅含 highlights）仍可正常导入
            val legacyV2 = ShijuanBackup.BackupData(
                exportedAt = 1_000L,
                novels = listOf(ShelfItem(book, chapterIndex = 2, addedAt = 1_000L, lastReadAt = 2_000L)),
                comics = emptyList(),
                progresses = emptyMap(),
                highlights = mapOf(book.url to mapOf(2 to listOf("旧版 v2 纯文本划线"))),
            )
            ShijuanBackup.applyBackup(storeB, legacyV2, overwrite = true, includeHighlights = true)
            assertEquals(listOf("旧版 v2 纯文本划线"), storeB.notesStore.allNotes().map { it.quote })
        } finally {
            dirA.deleteRecursively()
            dirB.deleteRecursively()
        }
    }

    @Test
    fun shouldPushWatermarkAckReturnsTrueWhenMissingOrBehindAndFalseOnceCaughtUp() {
        val emptyRemote = ShijuanBackup.BackupData(
            exportedAt = 10_000L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            deviceWatermarks = mapOf("dev-A" to 10_000L),
        )

        // 空设备 ID 不推 ACK
        assertFalse(CloudSyncManager.shouldPushWatermarkAck("", emptyRemote))
        assertFalse(CloudSyncManager.shouldPushWatermarkAck("   ", emptyRemote))

        // 远端缺少本机水位或 <= 0 -> 需推一次 ACK 注册设备
        assertTrue(CloudSyncManager.shouldPushWatermarkAck("dev-B", emptyRemote))
        assertTrue(
            CloudSyncManager.shouldPushWatermarkAck(
                "dev-B",
                emptyRemote.copy(deviceWatermarks = mapOf("dev-A" to 10_000L, "dev-B" to 0L)),
            )
        )

        // 本机水位已存在且无更新墓碑/地平线 -> 不推
        assertFalse(
            CloudSyncManager.shouldPushWatermarkAck(
                "dev-B",
                emptyRemote.copy(deviceWatermarks = mapOf("dev-A" to 10_000L, "dev-B" to 10_000L)),
            )
        )

        // 存在更新的删除墓碑（deletedAt > watermark）-> 需推 ACK；追平后停止
        val tomb = DeletedEntry("n-1", DeletedEntry.TYPE_NOTE, deletedAt = 15_000L, deviceId = "dev-A", revision = 1L)
        val remoteWithTomb = emptyRemote.copy(
            tombstones = listOf(tomb),
            deviceWatermarks = mapOf("dev-A" to 15_000L, "dev-B" to 10_000L),
        )
        assertTrue(CloudSyncManager.shouldPushWatermarkAck("dev-B", remoteWithTomb))
        assertFalse(
            CloudSyncManager.shouldPushWatermarkAck(
                "dev-B",
                remoteWithTomb.copy(deviceWatermarks = mapOf("dev-A" to 15_000L, "dev-B" to 15_000L)),
            )
        )

        // 存在更新的恢复时间戳（restoredAt > watermark）-> 需推 ACK；追平后停止
        val restoredTomb = tomb.copy(restoredAt = 18_000L)
        val remoteWithRestored = remoteWithTomb.copy(
            tombstones = listOf(restoredTomb),
            deviceWatermarks = mapOf("dev-A" to 18_000L, "dev-B" to 15_000L),
        )
        assertTrue(CloudSyncManager.shouldPushWatermarkAck("dev-B", remoteWithRestored))
        assertFalse(
            CloudSyncManager.shouldPushWatermarkAck(
                "dev-B",
                remoteWithRestored.copy(deviceWatermarks = mapOf("dev-A" to 18_000L, "dev-B" to 18_000L)),
            )
        )

        // 墓碑已 GC 但地平线推进（tombstoneHorizonMs > watermark）-> 需推 ACK；追平后停止
        val remoteWithHorizon = emptyRemote.copy(
            tombstoneHorizonMs = 20_000L,
            deviceWatermarks = mapOf("dev-A" to 25_000L, "dev-B" to 18_000L),
        )
        assertTrue(CloudSyncManager.shouldPushWatermarkAck("dev-B", remoteWithHorizon))
        assertFalse(
            CloudSyncManager.shouldPushWatermarkAck(
                "dev-B",
                remoteWithHorizon.copy(deviceWatermarks = mapOf("dev-A" to 25_000L, "dev-B" to 20_000L)),
            )
        )

        // 端到端验证只读副设备通过 buildSmartMergePlan 推一次水位 ACK 后下轮收敛停止
        val readOnlyLocal = ShijuanBackup.BackupData(
            exportedAt = 16_000L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            tombstones = listOf(tomb),
            deviceWatermarks = emptyMap(),
        )
        val firstPlan = CloudSyncManager.buildSmartMergePlan(
            local = readOnlyLocal,
            remote = remoteWithTomb,
            syncShelfBooks = true,
            syncHighlights = true,
            localLastSyncAt = 10_000L,
            deviceId = "dev-B",
            nowMs = 16_000L,
        )
        assertTrue("只读副设备落后于云端墓碑时应触发一次轻量水位 ACK 上传", firstPlan.needUpload)
        assertEquals(15_000L, firstPlan.cloudTarget.deviceWatermarks["dev-A"])
        assertTrue((firstPlan.cloudTarget.deviceWatermarks["dev-B"] ?: 0L) >= 15_000L)

        val secondPlan = CloudSyncManager.buildSmartMergePlan(
            local = readOnlyLocal.copy(deviceWatermarks = firstPlan.cloudTarget.deviceWatermarks),
            remote = firstPlan.cloudTarget,
            syncShelfBooks = true,
            syncHighlights = true,
            localLastSyncAt = 16_000L,
            deviceId = "dev-B",
            nowMs = 17_000L,
        )
        assertFalse("水位已追平最新墓碑后不应再次空转上传", secondPlan.needUpload)
    }

    @Test
    fun diffChangedNoteBooksIdentifiesOnlyAddedEditedAndDeletedBooks() {
        val unchanged = BookNoteEntry(id = "n1", bookUrl = "https://b/same", quote = "不变", updatedAt = 100L)
        val toEdit = BookNoteEntry(id = "n2", bookUrl = "https://b/edit", quote = "原文", annotation = "旧", updatedAt = 100L)
        val toDelete = BookNoteEntry(id = "n3", bookUrl = "https://b/del", quote = "待删", updatedAt = 100L)
        val added = BookNoteEntry(id = "n4", bookUrl = "https://b/add", quote = "新增", updatedAt = 200L)

        val changed = ShijuanBackup.diffChangedNoteBooks(
            before = listOf(unchanged, toEdit, toDelete),
            after = listOf(unchanged, toEdit.copy(annotation = "新批注", updatedAt = 200L), added),
        )
        assertEquals(setOf("https://b/edit", "https://b/del", "https://b/add"), changed.toSet())
        assertFalse("https://b/same" in changed)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? =
            if (key != null && data.containsKey(key)) data[key] as? String ?: defValue else defValue

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (key == null || !data.containsKey(key)) return defValues
            val raw = data[key] as? Set<*> ?: return defValues
            return raw.mapNotNull { it as? String }.toMutableSet()
        }

        override fun getInt(key: String?, defValue: Int): Int =
            if (key != null) (data[key] as? Int) ?: defValue else defValue

        override fun getLong(key: String?, defValue: Long): Long =
            if (key != null) (data[key] as? Long) ?: defValue else defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            if (key != null) (data[key] as? Float) ?: defValue else defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (key != null) (data[key] as? Boolean) ?: defValue else defValue

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private var clearAll = false
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) {
                    if (value == null) {
                        updates.remove(key)
                        removals.add(key)
                    } else {
                        removals.remove(key)
                        updates[key] = value
                    }
                }
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                if (key != null) {
                    if (values == null) {
                        updates.remove(key)
                        removals.add(key)
                    } else {
                        removals.remove(key)
                        updates[key] = LinkedHashSet(values)
                    }
                }
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) {
                    removals.remove(key)
                    updates[key] = value
                }
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) {
                    removals.remove(key)
                    updates[key] = value
                }
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) {
                    removals.remove(key)
                    updates[key] = value
                }
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) {
                    removals.remove(key)
                    updates[key] = value
                }
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) {
                    updates.remove(key)
                    removals.add(key)
                }
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                updates.clear()
                removals.clear()
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                synchronized(data) {
                    if (clearAll) data.clear()
                    for (k in removals) data.remove(k)
                    for ((k, v) in updates) data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }
}



