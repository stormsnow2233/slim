package com.storm.shijuan.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Obsidian 本地知识库（Vault）直连增量同步引擎：
 * - 基于 Android SAF (DocumentsContract)，无需额外存储权限，适配 Android 7~15
 * - 支持可配置子目录（默认 SLIM/），单书单文件「书名 - 作者.md」
 * - 优先通过 Frontmatter 中的 book_id 匹配现有文件，防止改名或重名冲突
 * - 使用托管区块安全更新（保留用户在 Obsidian 内手写的内容与自定义属性）
 * - 每次新增/编辑/删除批注后自动经短防抖静默实时同步
 */
object ObsidianVaultSync {

    private const val MIME_DIR = DocumentsContract.Document.MIME_TYPE_DIR
    private const val MIME_MD = "text/markdown"
    private const val AUTO_SYNC_DEBOUNCE_MS = 800L

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingJobs = ConcurrentHashMap<String, Job>()
    private val bookLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val statusLock = Any()
    private val dirLock = Any()

    data class SyncAllResult(
        val syncedBooks: Int,
        val failedBooks: Int,
        val message: String,
    )

    private data class DocEntry(
        val docId: String,
        val name: String,
        val mimeType: String,
    )

    /** 持久化目录读写授权并提取易读目录名 */
    fun takePersistablePermission(ctx: Context, treeUri: Uri): String {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { ctx.contentResolver.takePersistableUriPermission(treeUri, flags) }
        return extractReadableTreeLabel(treeUri)
    }

    fun extractReadableTreeLabel(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        if (docId.isBlank()) return treeUri.lastPathSegment.orEmpty().ifBlank { "Obsidian Vault" }
        val afterColon = docId.substringAfter(':', docId).trim('/')
        return afterColon.ifBlank { docId }
    }

    fun hasValidPermission(ctx: Context, treeUriStr: String): Boolean {
        if (treeUriStr.isBlank()) return false
        val uri = runCatching { Uri.parse(treeUriStr) }.getOrNull() ?: return false
        return ctx.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isReadPermission && perm.isWritePermission
        }
    }

    /** 任意批注/划线变更后调用：若已绑定 Vault 且开启自动同步，则经 800ms 防抖后后台静默写入 */
    fun scheduleAutoSync(ctx: Context, store: Store, bookUrl: String) {
        if (bookUrl.isBlank()) return
        val cfg = store.obsidianConfig()
        if (!cfg.isConfigured || !cfg.autoSync) return
        val appCtx = ctx.applicationContext
        scheduleDebounced(bookUrl, AUTO_SYNC_DEBOUNCE_MS) {
            syncBook(appCtx, store, bookUrl)
        }
    }

    internal fun scheduleDebounced(
        bookUrl: String,
        debounceMs: Long = AUTO_SYNC_DEBOUNCE_MS,
        jobs: ConcurrentHashMap<String, Job> = pendingJobs,
        scope: CoroutineScope = syncScope,
        action: () -> Unit,
    ): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (debounceMs > 0L) delay(debounceMs)
                action()
            } finally {
                val self = coroutineContext[Job]
                if (self != null) jobs.remove(bookUrl, self)
            }
        }
        val prev = jobs.put(bookUrl, job)
        prev?.cancel()
        job.start()
        return job
    }

    internal fun <T> withBookLock(bookUrl: String, block: () -> T): T =
        bookLocks.computeIfAbsent(bookUrl) { ReentrantLock() }.withLock(block)

    /** 将指定书籍的笔记增量同步到已绑定的 Obsidian Vault */
    fun syncBook(ctx: Context, store: Store, bookUrl: String): Result<String> {
        val cfg = store.obsidianConfig()
        if (!cfg.isConfigured) {
            return Result.failure(IllegalStateException("尚未绑定 Obsidian Vault 目录"))
        }
        val treeUri = runCatching { Uri.parse(cfg.treeUri) }.getOrNull()
            ?: return Result.failure(IllegalStateException("Obsidian Vault 目录地址无效"))
        if (!hasValidPermission(ctx, cfg.treeUri)) {
            val msg = "Vault 目录授权已失效，请重新选择目录"
            updateSyncStatus(store, ok = false, message = msg)
            return Result.failure(IllegalStateException(msg))
        }

        return withBookLock(bookUrl) {
            runCatching {
                val notes = store.notesStore.notesForBook(bookUrl)
                val meta = resolveBookMeta(store, bookUrl, notes)
                val bookId = NoteQueryEngine.computeBookId(bookUrl)
                val expectedFileName = NotesExporter.sanitizeBookFileName(meta.title, meta.author, "md")

                val targetDirDocId = ensureTargetDirectory(ctx, treeUri, cfg.subDir)
                    ?: error("无法创建或访问子目录：${cfg.subDir}")

                val existingDoc = findBookDocument(ctx, treeUri, targetDirDocId, bookId, expectedFileName)
                val docUri: Uri
                val existingContent: String?
                val finalFileName: String

                if (existingDoc != null) {
                    docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existingDoc.docId)
                    existingContent = readTextFromUri(ctx, docUri)
                    finalFileName = existingDoc.name
                } else {
                    // 如果笔记本身已清空且 Vault 里本来就没有该书文件，无需凭空创建空文件
                    if (notes.isEmpty()) {
                        val msg = "无需同步空笔记"
                        updateSyncStatus(store, ok = true, message = msg)
                        return@runCatching msg
                    }
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, targetDirDocId)
                    docUri = DocumentsContract.createDocument(ctx.contentResolver, parentUri, MIME_MD, expectedFileName)
                        ?: error("无法在 Vault 中创建文件：$expectedFileName")
                    existingContent = null
                    finalFileName = expectedFileName
                }

                val mergedMarkdown = NotesExporter.mergeIntoExistingObsidianMarkdown(
                    existingContent = existingContent,
                    meta = meta,
                    notes = notes,
                )
                writeTextToUri(ctx, docUri, mergedMarkdown)
                val summary = "已同步《${meta.title.ifBlank { finalFileName }}》（${notes.size} 条）"
                updateSyncStatus(store, ok = true, message = summary)
                summary
            }.onFailure { err ->
                updateSyncStatus(store, ok = false, message = err.message ?: "同步失败")
            }
        }
    }

    /** 将全部有笔记的书籍批量同步至 Obsidian Vault */
    fun syncAllBooks(ctx: Context, store: Store): Result<SyncAllResult> {
        val cfg = store.obsidianConfig()
        if (!cfg.isConfigured) {
            return Result.failure(IllegalStateException("尚未绑定 Obsidian Vault 目录"))
        }
        val summaries = NoteQueryEngine.summarizeByBook(store.notesStore.allNotes())
        if (summaries.isEmpty()) {
            val res = SyncAllResult(0, 0, "当前还没有阅读笔记可同步")
            updateSyncStatus(store, ok = true, message = res.message)
            return Result.success(res)
        }
        var okCount = 0
        var failCount = 0
        var lastErr = ""
        for (s in summaries) {
            val r = syncBook(ctx, store, s.bookUrl)
            if (r.isSuccess) {
                okCount++
            } else {
                failCount++
                lastErr = r.exceptionOrNull()?.message.orEmpty()
            }
        }
        val msg = if (failCount == 0) {
            "已同步全部 $okCount 本书至 Obsidian"
        } else {
            "成功 $okCount 本，失败 $failCount 本${if (lastErr.isNotBlank()) "（$lastErr）" else ""}"
        }
        updateSyncStatus(store, ok = failCount == 0, message = msg)
        return Result.success(SyncAllResult(okCount, failCount, msg))
    }

    private fun updateSyncStatus(store: Store, ok: Boolean, message: String) {
        updateStatusLocked(
            read = { store.obsidianConfig() },
            write = { store.saveObsidianConfig(it) },
            ok = ok,
            message = message,
        )
    }

    internal fun updateStatusLocked(
        read: () -> ObsidianSyncConfig,
        write: (ObsidianSyncConfig) -> Unit,
        ok: Boolean,
        message: String,
        clock: () -> Long = { System.currentTimeMillis() },
    ) {
        synchronized(statusLock) {
            val cur = read()
            write(
                cur.copy(
                    lastSyncAt = clock(),
                    lastSyncOk = ok,
                    lastSyncMessage = message,
                )
            )
        }
    }

    fun resolveBookMeta(store: Store, bookUrl: String, notes: List<BookNoteEntry>): BookExportMeta {
        val book = store.findBookByUrl(bookUrl)
        val title = book?.name?.takeIf { it.isNotBlank() }
            ?: notes.firstNotNullOfOrNull { it.bookTitle.takeIf(String::isNotBlank) }
            ?: "未命名书籍"
        val author = book?.author?.takeIf { it.isNotBlank() }
            ?: notes.firstNotNullOfOrNull { it.bookAuthor.takeIf(String::isNotBlank) }
            ?: ""
        val sourceId = book?.sourceId?.takeIf { it.isNotBlank() }
            ?: notes.firstNotNullOfOrNull { it.sourceId.takeIf(String::isNotBlank) }
            ?: ""
        val sourceName = book?.sourceName?.takeIf { it.isNotBlank() }
            ?: Sources.byId(sourceId)?.name
            ?: sourceId
        val cover = book?.cover?.takeIf { it.isNotBlank() }
            ?: notes.firstNotNullOfOrNull { it.bookCover.takeIf(String::isNotBlank) }
            ?: ""
        return BookExportMeta(
            bookUrl = bookUrl,
            title = title,
            author = author,
            sourceName = sourceName,
            cover = cover,
        )
    }

    private fun ensureTargetDirectory(ctx: Context, treeUri: Uri, subDirRaw: String): String? {
        synchronized(dirLock) {
            var currentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val segments = subDirRaw.split('/', '\\')
                .map { NotesExporter.cleanPathSegment(it) }
                .filter { it.isNotBlank() }
            for (seg in segments) {
                val children = listChildren(ctx, treeUri, currentDocId)
                val existing = children.firstOrNull {
                    it.mimeType == MIME_DIR && it.name.equals(seg, ignoreCase = true)
                }
                currentDocId = if (existing != null) {
                    existing.docId
                } else {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentDocId)
                    val createdUri = DocumentsContract.createDocument(ctx.contentResolver, parentUri, MIME_DIR, seg)
                        ?: return null
                    DocumentsContract.getDocumentId(createdUri)
                }
            }
            return currentDocId
        }
    }

    private fun findBookDocument(
        ctx: Context,
        treeUri: Uri,
        dirDocId: String,
        bookId: String,
        expectedFileName: String,
    ): DocEntry? {
        val children = listChildren(ctx, treeUri, dirDocId)
        val mdFiles = children.filter {
            it.mimeType != MIME_DIR && it.name.endsWith(".md", ignoreCase = true)
        }
        // 1. 优先查同名文件且确认 book_id 匹配（或未设置 book_id）
        val exactName = mdFiles.firstOrNull { it.name.equals(expectedFileName, ignoreCase = true) }
        if (exactName != null) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, exactName.docId)
            val head = readHeadFromUri(ctx, uri)
            val foundId = NotesExporter.extractBookIdFromFrontmatter(head)
            if (foundId == null || foundId == bookId) {
                return exactName
            }
        }
        // 2. 遍历目录内 .md 文件 Frontmatter，按 book_id 精准绑定（支持用户改名）
        for (file in mdFiles) {
            if (file.docId == exactName?.docId) continue
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, file.docId)
            val head = readHeadFromUri(ctx, uri)
            if (NotesExporter.extractBookIdFromFrontmatter(head) == bookId) {
                return file
            }
        }
        return null
    }

    private fun listChildren(ctx: Context, treeUri: Uri, parentDocId: String): List<DocEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = ArrayList<DocEntry>()
        runCatching {
            ctx.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val id = if (idCol >= 0) cursor.getString(idCol).orEmpty() else ""
                    val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                    if (id.isNotBlank() && name.isNotBlank()) {
                        out.add(DocEntry(id, name, mime))
                    }
                }
            }
        }
        return out
    }

    private fun readHeadFromUri(ctx: Context, uri: Uri, maxBytes: Int = 2048): String =
        runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { inp ->
                val buf = ByteArray(maxBytes)
                val read = inp.read(buf)
                if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
            }.orEmpty()
        }.getOrDefault("")

    private fun readTextFromUri(ctx: Context, uri: Uri): String =
        runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { inp ->
                inp.readBytes().toString(Charsets.UTF_8)
            }.orEmpty()
        }.getOrDefault("")

    private fun writeTextToUri(ctx: Context, uri: Uri, content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        ctx.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: error("无法写入 Vault 文件")
    }
}
