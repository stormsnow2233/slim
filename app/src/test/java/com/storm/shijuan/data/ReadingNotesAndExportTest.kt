package com.storm.shijuan.data

import com.storm.shijuan.ui.ReaderTextSelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

class ReadingNotesAndExportTest {

    @Test
    fun readingNotesStorePersistsAndEnforcesHybridTagScope() {
        val dir = Files.createTempDirectory("slim_notes_test").toFile()
        try {
            val notesFile = File(dir, "reading_notes_v1.json")
            val tagsFile = File(dir, "reading_note_tags_v1.json")
            val store = ReadingNotesStore(notesFile, tagsFile)

            val n1 = store.upsertNote(
                BookNoteEntry(
                    id = "n1",
                    bookUrl = "https://book.test/1",
                    bookTitle = "斗破苍穹",
                    bookAuthor = "天蚕土豆",
                    sourceId = "fanqie",
                    chapterIndex = 0,
                    chapterTitle = "第一章 陨落的天才",
                    quote = "三十年河东，三十年河西，莫欺少年穷！",
                    paraOffset = 3,
                    charOffset = 0,
                    annotation = "经典名言，立意热血。",
                    color = NoteHighlightColor.AMBER,
                    tags = listOf("金句", "人物/萧炎", "热血名场面"),
                    createdAt = 1000L,
                    updatedAt = 1000L,
                )
            )
            store.upsertNote(
                BookNoteEntry(
                    id = "n2",
                    bookUrl = "https://book.test/2",
                    bookTitle = "诡秘之主",
                    bookAuthor = "爱潜水的乌贼",
                    sourceId = "qq",
                    chapterIndex = 2,
                    chapterTitle = "第三章 梅丽莎",
                    quote = "绯红的月光洒满桌面。",
                    paraOffset = 1,
                    annotation = "",
                    color = NoteHighlightColor.BLUE,
                    tags = listOf("世界观", "人物/克莱恩"),
                    createdAt = 2000L,
                    updatedAt = 2000L,
                )
            )

            // 人物标签按书隔离，普通标签全局复用
            assertEquals(listOf("萧炎"), store.charactersForBook("https://book.test/1"))
            assertEquals(listOf("克莱恩"), store.charactersForBook("https://book.test/2"))
            assertTrue(store.allCharacters().containsAll(listOf("萧炎", "克莱恩")))
            assertTrue(store.availableGeneralTags().contains("热血名场面"))

            // 重新加载磁盘文件验证原子落盘
            val reloaded = ReadingNotesStore(notesFile, tagsFile)
            assertEquals(2, reloaded.allNotes().size)
            val loadedN1 = reloaded.noteById(n1.id)
            assertNotNull(loadedN1)
            assertEquals("经典名言，立意热血。", loadedN1?.annotation)
            assertEquals(NoteHighlightColor.AMBER, loadedN1?.color)
            assertEquals(listOf("萧炎"), loadedN1?.characterNames)

            // 换源迁移
            val moved = reloaded.migrateBookUrl(
                "https://book.test/1",
                Book(name = "斗破苍穹", author = "天蚕土豆", url = "https://book.test/1-alt", sourceId = "alt"),
            )
            assertEquals(1, moved)
            assertEquals(0, reloaded.notesForBook("https://book.test/1").size)
            assertEquals(1, reloaded.notesForBook("https://book.test/1-alt").size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacyHighlightsImportDoesNotOverwriteExistingAnnotations() {
        val dir = Files.createTempDirectory("slim_notes_legacy").toFile()
        try {
            val store = ReadingNotesStore(File(dir, "n.json"), File(dir, "t.json"))
            store.upsertNote(
                BookNoteEntry(
                    id = "existing",
                    bookUrl = "u1",
                    chapterIndex = 0,
                    quote = "旧句一",
                    annotation = "已有批注不能丢",
                )
            )
            val imported = store.importLegacyHighlights(
                legacyByBook = mapOf("u1" to mapOf(0 to listOf("旧句一", "新迁旧划线"))),
                bookLookup = { Book(name = "测试书", author = "作者", url = it) },
                chapterTitleLookup = { _, idx -> "第${idx + 1}章" },
            )
            assertEquals(1, imported)
            val notes = store.notesForBook("u1")
            assertEquals(2, notes.size)
            assertEquals("已有批注不能丢", notes.first { it.quote == "旧句一" }.annotation)
            assertEquals("测试书", notes.first { it.quote == "新迁旧划线" }.bookTitle)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun queryEngineFiltersByCharacterChapterKeywordTagColorAndAnnotation() {
        val list = listOf(
            BookNoteEntry(
                id = "a",
                bookUrl = "b1",
                bookTitle = "三体",
                chapterIndex = 0,
                chapterTitle = "第一章 科学边界",
                quote = "物理学不存在了。",
                paraOffset = 2,
                annotation = "杨冬的绝望与三体智子锁死基础物理。",
                color = NoteHighlightColor.PURPLE,
                tags = listOf("伏笔", "人物/杨冬"),
                createdAt = 100L,
                updatedAt = 100L,
            ),
            BookNoteEntry(
                id = "b",
                bookUrl = "b1",
                bookTitle = "三体",
                chapterIndex = 4,
                chapterTitle = "第五章 红岸基地",
                quote = "不要回答！不要回答！不要回答！",
                paraOffset = 1,
                annotation = "",
                color = NoteHighlightColor.PINK,
                tags = listOf("名场面", "人物/叶文洁"),
                createdAt = 200L,
                updatedAt = 200L,
            ),
        )

        assertEquals(listOf("a"), NoteQueryEngine.filter(list, NoteSearchQuery(character = "杨冬")).map { it.id })
        assertEquals(listOf("b"), NoteQueryEngine.filter(list, NoteSearchQuery(chapterKeyword = "红岸")).map { it.id })
        assertEquals(listOf("a"), NoteQueryEngine.filter(list, NoteSearchQuery(keyword = "智子")).map { it.id })
        assertEquals(listOf("a"), NoteQueryEngine.filter(list, NoteSearchQuery(onlyWithAnnotation = true)).map { it.id })
        assertEquals(listOf("b"), NoteQueryEngine.filter(list, NoteSearchQuery(color = NoteHighlightColor.PINK)).map { it.id })
        assertEquals(listOf("b"), NoteQueryEngine.filter(list, NoteSearchQuery(tag = "名场面")).map { it.id })
    }

    @Test
    fun obsidianManagedBlockMergePreservesUserProseAndCustomFrontmatter() {
        val meta = BookExportMeta(
            bookUrl = "https://example.com/santi",
            title = "三体",
            author = "刘慈欣",
            sourceName = "本地导入",
        )
        val note1 = BookNoteEntry(
            id = "n1",
            bookUrl = meta.bookUrl,
            bookTitle = meta.title,
            bookAuthor = meta.author,
            chapterIndex = 0,
            chapterTitle = "第一章 科学边界",
            quote = "给岁月以文明，而不是给文明以岁月。",
            annotation = "大史的豁达与浪漫。",
            color = NoteHighlightColor.BLUE,
            tags = listOf("金句", "人物/史强"),
            createdAt = 1765780000000L,
            updatedAt = 1765780000000L,
        )

        val initialMd = NotesExporter.renderBookMarkdown(meta, listOf(note1), nowMs = 1765780000000L)
        assertTrue(initialMd.contains("book_id: \"${NoteQueryEngine.computeBookId(meta.bookUrl)}\""))
        assertTrue(initialMd.contains("> [!quote]"))
        assertTrue(initialMd.contains("[[史强]]"))
        assertTrue(initialMd.contains("#人物/史强"))
        assertTrue(initialMd.contains("#金句"))
        assertEquals(NoteQueryEngine.computeBookId(meta.bookUrl), NotesExporter.extractBookIdFromFrontmatter(initialMd))

        // 模拟用户在 Obsidian 中补充了自定义 Frontmatter、前置读后感和文末反链
        val userEdited = initialMd
            .replace("synced_by: SLIM\n---", "synced_by: SLIM\nrating: 5\nstatus: reading\n---")
            .replace(
                NotesExporter.MANAGED_START,
                "## 我的总评\n这是我在 Obsidian 里手写的读后感，绝不能被覆盖！\n\n${NotesExporter.MANAGED_START}",
            ) + "\n## 延伸链接\n- [[科幻书单 MOC]]\n"

        val note2 = note1.copy(
            id = "n2",
            chapterIndex = 1,
            chapterTitle = "第二章 黑暗森林",
            quote = "宇宙就是一座黑暗森林。",
            annotation = "核心宇宙社会学公理。",
            tags = listOf("世界观", "人物/罗辑"),
        )

        val merged = NotesExporter.mergeIntoExistingObsidianMarkdown(
            existingContent = userEdited,
            meta = meta,
            notes = listOf(note1, note2),
            nowMs = 1765790000000L,
        )

        // 用户自定义属性与手写区全部保留
        assertTrue(merged.contains("rating: 5"))
        assertTrue(merged.contains("status: reading"))
        assertTrue(merged.contains("这是我在 Obsidian 里手写的读后感，绝不能被覆盖！"))
        assertTrue(merged.contains("[[科幻书单 MOC]]"))
        // 托管区更新为最新 2 条记录
        assertTrue(merged.contains("highlights_count: 2"))
        assertTrue(merged.contains("annotations_count: 2"))
        assertTrue(merged.contains("[[罗辑]]"))
        assertTrue(merged.contains("宇宙就是一座黑暗森林。"))

        // 删空全部笔记时仅清空托管区，仍完整保留用户手写内容
        val emptied = NotesExporter.mergeIntoExistingObsidianMarkdown(
            existingContent = merged,
            meta = meta,
            notes = emptyList(),
            nowMs = 1765800000000L,
        )
        assertTrue(emptied.contains("highlights_count: 0"))
        assertTrue(emptied.contains("_暂无划线与批注_"))
        assertTrue(emptied.contains("这是我在 Obsidian 里手写的读后感，绝不能被覆盖！"))
        assertTrue(emptied.contains("[[科幻书单 MOC]]"))
    }

    @Test
    fun htmlExportEscapesContentIncludesFiltersAndPrintCss() {
        val meta = BookExportMeta(bookUrl = "u1", title = "测试<书名>", author = "作者")
        val note = BookNoteEntry(
            bookUrl = "u1",
            bookTitle = meta.title,
            chapterIndex = 0,
            chapterTitle = "第一章",
            quote = "原文包含 <script>alert(1)</script> 测试",
            annotation = "批注 & 感想",
            color = NoteHighlightColor.GREEN,
            tags = listOf("金句", "人物/主角A"),
        )
        val html = NotesExporter.renderBookHtml(meta, listOf(note))
        assertFalse(html.contains("<script>alert(1)</script>"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(html.contains("data-filter-char=\"主角A\""))
        assertTrue(html.contains("data-filter-tag=\"金句\""))
        assertTrue(html.contains("@media print"))
        assertTrue(html.contains("prefers-color-scheme: dark"))
    }

    @Test
    fun obsidianZipPackagesMultipleBooksWithSanitizedNames() {
        val b1 = BookExportMeta(bookUrl = "u1", title = "书名:带/非法*字符", author = "作者A")
        val b2 = BookExportMeta(bookUrl = "u2", title = "书名:带/非法*字符", author = "作者A")
        val zipBytes = NotesExporter.buildObsidianZipBytes(
            books = listOf(
                b1 to listOf(BookNoteEntry(bookUrl = "u1", quote = "句子1")),
                b2 to listOf(BookNoteEntry(bookUrl = "u2", quote = "句子2")),
            ),
            subDir = "SLIM",
        )
        val entryNames = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                entryNames.add(e.name)
                e = zis.nextEntry
            }
        }
        assertEquals(2, entryNames.size)
        assertTrue(entryNames.all { it.startsWith("SLIM/") && it.endsWith(".md") })
        assertEquals(2, entryNames.toSet().size)
    }

    @Test
    fun shijuanBackupV3PreservesStructuredNotesAndMergesWithLww() {
        val noteLocal = BookNoteEntry(
            id = "same-id",
            bookUrl = "u1",
            bookTitle = "三体",
            bookAuthor = "刘慈欣",
            chapterIndex = 1,
            chapterTitle = "第二章",
            quote = "给岁月以文明。",
            annotation = "旧批注",
            color = NoteHighlightColor.AMBER,
            tags = listOf("金句"),
            createdAt = 1000L,
            updatedAt = 2000L,
        )
        val noteRemoteNewer = noteLocal.copy(
            annotation = "更新后的批注",
            color = NoteHighlightColor.PURPLE,
            tags = listOf("金句", "人物/大史"),
            updatedAt = 5000L,
        )

        val backup = ShijuanBackup.BackupData(
            exportedAt = 1765780000123L,
            novels = emptyList(),
            comics = emptyList(),
            progresses = emptyMap(),
            notes = listOf(noteRemoteNewer),
        )
        val bytes = ShijuanBackup.encode(backup)
        val decoded = ShijuanBackup.parseFromBytes(bytes)
        assertEquals(1, decoded.notes.size)
        assertEquals("更新后的批注", decoded.notes[0].annotation)
        assertEquals(NoteHighlightColor.PURPLE, decoded.notes[0].color)
        assertEquals(listOf("金句", "人物/大史"), decoded.notes[0].tags)

        val merged = ShijuanBackup.mergeBackupData(
            local = backup.copy(notes = listOf(noteLocal)),
            remote = backup,
        )
        assertEquals(1, merged.notes.size)
        assertEquals("更新后的批注", merged.notes[0].annotation)
        assertEquals(1000L, merged.notes[0].createdAt)
        assertEquals(5000L, merged.notes[0].updatedAt)

        // 验证 v2 旧格式仍可正常反序列化（notes 为空，highlights 完好）
        val v2Bytes = ShijuanBackup.encodeWithVersion(
            backup.copy(highlights = mapOf("u1" to mapOf(0 to listOf("旧版划线")))),
            version = 2,
        )
        val v2Decoded = ShijuanBackup.parseFromBytes(v2Bytes)
        assertEquals(listOf("旧版划线"), v2Decoded.highlights["u1"]?.get(0))
        assertTrue(v2Decoded.notes.isEmpty())
    }

    @Test
    fun readerTextSelectionFindsAnnotatedNoteAtCharOffset() {
        val text = "夜色渐深，星河璀璨。少年拔剑而出，剑光如雪。"
        val plain = BookNoteEntry(id = "p", bookUrl = "u", quote = "少年拔剑而出，剑光如雪。", annotation = "")
        val anno = BookNoteEntry(id = "a", bookUrl = "u", quote = "剑光如雪。", annotation = "动作描写极佳")

        val hitOverlap = ReaderTextSelection.findNoteAtCharOffset(text, listOf(plain, anno), text.indexOf("剑光"))
        assertEquals("a", hitOverlap?.id)
        val hitPlain = ReaderTextSelection.findNoteAtCharOffset(text, listOf(plain, anno), text.indexOf("少年"))
        assertEquals("p", hitPlain?.id)
        assertNull(ReaderTextSelection.findNoteAtCharOffset(text, listOf(plain, anno), 0))
    }

    @Test
    fun noteHighlightColorBgArgbSupportsAllPaperAndEinkModes() {
        assertEquals(5, NoteHighlightColor.entries.size)
        for (color in NoteHighlightColor.entries) {
            assertEquals(color.lightBgArgb, color.bgArgb(isDarkPaper = false, isEink = false))
            assertEquals(color.darkBgArgb, color.bgArgb(isDarkPaper = true, isEink = false))
            assertEquals(0x26000000, color.bgArgb(isDarkPaper = false, isEink = true))
            assertEquals(0x3DFFFFFF, color.bgArgb(isDarkPaper = true, isEink = true))
        }
    }

    @Test
    fun obsidianBookLockSerializesSameBookAndAllowsParallelDifferentBooks() {
        val bookA = "https://test.local/obsidian-lock-a"
        val startLatch = CountDownLatch(1)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        var counter = 0

        val threads = (1..4).map {
            Thread {
                startLatch.await(5, TimeUnit.SECONDS)
                ObsidianVaultSync.withBookLock(bookA) {
                    val cur = active.incrementAndGet()
                    maxActive.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
                    Thread.sleep(15)
                    counter++
                    active.decrementAndGet()
                }
            }.apply { start() }
        }
        startLatch.countDown()
        threads.forEach {
            it.join(5_000)
            assertFalse(it.isAlive)
        }
        assertEquals(1, maxActive.get())
        assertEquals(4, counter)

        val bothEntered = CountDownLatch(2)
        val t1Both = AtomicBoolean(false)
        val t2Both = AtomicBoolean(false)
        val t1 = Thread {
            ObsidianVaultSync.withBookLock("https://test.local/obsidian-lock-b1") {
                bothEntered.countDown()
                t1Both.set(bothEntered.await(5, TimeUnit.SECONDS))
            }
        }.apply { start() }
        val t2 = Thread {
            ObsidianVaultSync.withBookLock("https://test.local/obsidian-lock-b2") {
                bothEntered.countDown()
                t2Both.set(bothEntered.await(5, TimeUnit.SECONDS))
            }
        }.apply { start() }
        t1.join(5_000)
        t2.join(5_000)
        assertFalse(t1.isAlive)
        assertFalse(t2.isAlive)
        assertTrue(t1Both.get())
        assertTrue(t2Both.get())
    }

    @Test
    fun obsidianUpdateStatusLockedSerializesConcurrentConfigUpdates() {
        var stored = ObsidianSyncConfig(
            treeUri = "content://vault/tree",
            treeLabel = "Vault",
            subDir = "SLIM",
            autoSync = true,
        )
        val startLatch = CountDownLatch(1)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val clockTick = AtomicLong(0L)

        val threads = (1..8).map { idx ->
            Thread {
                startLatch.await(5, TimeUnit.SECONDS)
                ObsidianVaultSync.updateStatusLocked(
                    read = {
                        val cur = active.incrementAndGet()
                        maxActive.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
                        Thread.sleep(5)
                        stored
                    },
                    write = {
                        stored = it
                        active.decrementAndGet()
                    },
                    ok = true,
                    message = "book-$idx",
                    clock = { clockTick.incrementAndGet() },
                )
            }.apply { start() }
        }
        startLatch.countDown()
        threads.forEach {
            it.join(5_000)
            assertFalse(it.isAlive)
        }
        assertEquals(1, maxActive.get())
        assertEquals(8L, stored.lastSyncAt)
        assertTrue(stored.lastSyncOk)
        assertEquals("content://vault/tree", stored.treeUri)
        assertEquals("SLIM", stored.subDir)
    }

    @Test
    fun obsidianScheduleDebouncedPreservesNewerJobAndCancelsSupersededPendingJob() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val jobs = ConcurrentHashMap<String, Job>()
        try {
            val bookUrl = "https://test.local/obsidian-debounce-race"
            val job1Started = CountDownLatch(1)
            val allowJob1Finish = CountDownLatch(1)
            val job2Started = CountDownLatch(1)
            val allowJob2Finish = CountDownLatch(1)

            val job1 = ObsidianVaultSync.scheduleDebounced(
                bookUrl = bookUrl,
                debounceMs = 0L,
                jobs = jobs,
                scope = scope,
            ) {
                job1Started.countDown()
                allowJob1Finish.await(5, TimeUnit.SECONDS)
            }
            assertTrue(job1Started.await(5, TimeUnit.SECONDS))

            val job2 = ObsidianVaultSync.scheduleDebounced(
                bookUrl = bookUrl,
                debounceMs = 0L,
                jobs = jobs,
                scope = scope,
            ) {
                job2Started.countDown()
                allowJob2Finish.await(5, TimeUnit.SECONDS)
            }
            assertTrue(job1.isCancelled)
            assertEquals(job2, jobs[bookUrl])

            allowJob1Finish.countDown()
            runBlocking { job1.join() }
            assertEquals(job2, jobs[bookUrl])

            assertTrue(job2Started.await(5, TimeUnit.SECONDS))
            allowJob2Finish.countDown()
            runBlocking { job2.join() }
            assertNull(jobs[bookUrl])

            val debounceUrl = "https://test.local/obsidian-debounce-cancel"
            val cancelledRan = AtomicInteger(0)
            val latestRan = AtomicInteger(0)
            val pendingOld = ObsidianVaultSync.scheduleDebounced(
                bookUrl = debounceUrl,
                debounceMs = 10_000L,
                jobs = jobs,
                scope = scope,
            ) {
                cancelledRan.incrementAndGet()
            }
            val latest = ObsidianVaultSync.scheduleDebounced(
                bookUrl = debounceUrl,
                debounceMs = 0L,
                jobs = jobs,
                scope = scope,
            ) {
                latestRan.incrementAndGet()
            }
            runBlocking {
                pendingOld.join()
                latest.join()
            }
            assertTrue(pendingOld.isCancelled)
            assertEquals(0, cancelledRan.get())
            assertEquals(1, latestRan.get())
            assertNull(jobs[debounceUrl])
        } finally {
            scope.cancel()
        }
    }
}
