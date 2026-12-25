package com.storm.shijuan

import com.storm.shijuan.data.ShelfUpdateLogic
import com.storm.shijuan.data.ShelfUpdateRecord
import org.junit.Assert.*
import org.junit.Test

class ShelfUpdateTest {

    @Test
    fun firstCheckWithoutLocalBaselineDoesNotFalseAlarm() {
        val (rec, notify) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = null,
            isComic = false,
            sourceId = "fanqie",
            url = "https://fanqienovel.com/page/1",
            name = "十日终焉",
            knownLocalCount = 0,
            currentReadCount = 0,
            remoteCount = 500,
            latestChapterName = "第500章",
            nowMs = 1000L,
        )
        assertNotNull(rec)
        assertFalse(notify)
        assertEquals(0, rec!!.unreadCount)
        assertEquals("", rec.badgeText())
        assertEquals(500, rec.baselineCount)
        assertEquals(500, rec.latestCount)
    }

    @Test
    fun detectsNewNovelAndComicChaptersAndDeduplicatesNotifications() {
        // 小说：本地已有 100 章，远端更新到 103 章 → 更新了3章 + 发通知
        val (rec1, notify1) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = null,
            isComic = false,
            sourceId = "deqixs",
            url = "https://example.com/book/1",
            name = "诡秘之主",
            knownLocalCount = 100,
            currentReadCount = 100,
            remoteCount = 103,
            latestChapterName = "第103章 塔罗会",
            nowMs = 2000L,
        )
        assertNotNull(rec1)
        assertTrue(notify1)
        assertEquals(3, rec1!!.unreadCount)
        assertEquals("更新了3章", rec1.badgeText())

        // 再次检查仍是 103 章 → 保持 3 章未看，但不重复发通知
        val (rec2, notify2) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = rec1,
            isComic = false,
            sourceId = "deqixs",
            url = "https://example.com/book/1",
            name = "诡秘之主",
            knownLocalCount = 103,
            currentReadCount = 100,
            remoteCount = 103,
            latestChapterName = "第103章 塔罗会",
            nowMs = 3000L,
        )
        assertNotNull(rec2)
        assertFalse(notify2)
        assertEquals(3, rec2!!.unreadCount)
        assertEquals("更新了3章", rec2.badgeText())

        // 又更新 2 章到 105 章 → 累计 5 章未看 + 再次发通知
        val (rec3, notify3) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = rec2,
            isComic = false,
            sourceId = "deqixs",
            url = "https://example.com/book/1",
            name = "诡秘之主",
            knownLocalCount = 103,
            currentReadCount = 100,
            remoteCount = 105,
            latestChapterName = "第105章 新篇章",
            nowMs = 4000L,
        )
        assertNotNull(rec3)
        assertTrue(notify3)
        assertEquals(5, rec3!!.unreadCount)
        assertEquals("更新了5章", rec3.badgeText())

        // 漫画文案应使用「话」
        val (comicRec, comicNotify) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = null,
            isComic = true,
            sourceId = "baozi",
            url = "https://baozimh.com/comic/mgf",
            name = "迷宫饭",
            knownLocalCount = 80,
            currentReadCount = 80,
            remoteCount = 82,
            latestChapterName = "第82话",
            nowMs = 5000L,
        )
        assertTrue(comicNotify)
        assertEquals("更新了2话", comicRec!!.badgeText())
    }

    @Test
    fun readingNewChaptersDecrementsAndClearsGreenUpdateBadge() {
        val initial = ShelfUpdateRecord(
            key = ShelfUpdateRecord.keyOf("https://example.com/b", "fanqie", false),
            isComic = false,
            sourceId = "fanqie",
            url = "https://example.com/b",
            name = "剑来",
            baselineCount = 100,
            latestCount = 103,
            latestChapterName = "第103章",
            notifiedCount = 103,
        )
        assertEquals("更新了3章", initial.badgeText())

        // 读第 101 章（index = 100）→ 剩 2 章未看
        val after1 = ShelfUpdateLogic.onChapterRead(initial, false, "fanqie", "https://example.com/b", "剑来", 100, 103)!!
        assertEquals(2, after1.unreadCount)
        assertEquals("更新了2章", after1.badgeText())

        // 读第 102 章（index = 101）→ 剩 1 章未看
        val after2 = ShelfUpdateLogic.onChapterRead(after1, false, "fanqie", "https://example.com/b", "剑来", 101, 103)!!
        assertEquals(1, after2.unreadCount)
        assertEquals("更新了1章", after2.badgeText())

        // 读到最新章第 103 章（index = 102）→ 清零，恢复原本无边框/金边
        val after3 = ShelfUpdateLogic.onChapterRead(after2, false, "fanqie", "https://example.com/b", "剑来", 102, 103)!!
        assertEquals(0, after3.unreadCount)
        assertEquals("", after3.badgeText())
    }

    @Test
    fun finishedBookReEntersGreenUpdateStateWhenNewChaptersArrive() {
        // 已读完 200 章（金边）
        val finished = ShelfUpdateLogic.onMarkedFinished(
            existing = null,
            isComic = false,
            sourceId = "deqixs",
            url = "https://example.com/fin",
            name = "宿命之环",
            knownTotalChapters = 200,
        )!!
        assertEquals(0, finished.unreadCount)
        assertEquals("", finished.badgeText())

        // 之后加更 2 篇番外到 202 章 → 金边切绿边「更新了2章」+ 发通知
        val (updated, notify) = ShelfUpdateLogic.onRemoteChaptersChecked(
            existing = finished,
            isComic = false,
            sourceId = "deqixs",
            url = "https://example.com/fin",
            name = "宿命之环",
            knownLocalCount = 200,
            currentReadCount = 200,
            remoteCount = 202,
            latestChapterName = "番外二",
            nowMs = 9000L,
        )
        assertTrue(notify)
        assertEquals(2, updated!!.unreadCount)
        assertEquals("更新了2章", updated.badgeText())

        // 手动标为已看更新 → 立刻清零恢复金边
        val seen = ShelfUpdateLogic.markSeen(updated)
        assertEquals(0, seen.unreadCount)
        assertEquals("", seen.badgeText())
    }

    @Test
    fun jsonRoundtripPreservesShelfUpdateRecords() {
        val rec = ShelfUpdateRecord(
            key = ShelfUpdateRecord.keyOf("https://comic.example/1", "baozi", true),
            isComic = true,
            sourceId = "baozi",
            url = "https://comic.example/1",
            name = "葬送的芙莉莲",
            baselineCount = 120,
            latestCount = 124,
            latestChapterName = "第124话",
            lastCheckedAt = 1000L,
            lastUpdatedAt = 2000L,
            notifiedCount = 124,
        )
        val json = ShelfUpdateRecord.mapToJson(mapOf(rec.key to rec))
        val parsed = ShelfUpdateRecord.mapFromJson(json)
        assertEquals(1, parsed.size)
        assertEquals(rec, parsed[rec.key])
        assertEquals("更新了4话", parsed[rec.key]!!.badgeText())
    }
}
