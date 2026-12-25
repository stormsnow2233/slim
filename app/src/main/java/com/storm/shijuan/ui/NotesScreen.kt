package com.storm.shijuan.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatNoteTime(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}

/**
 * 全局阅读笔记中心：
 * - 「按书籍」视图：查看每本书的独立笔记概况，点击进入单书独立笔记本
 * - 「跨书搜索」视图：按关键词、人物、章节、标签、颜色、仅看批注进行全库多维检索
 * - 集成 Obsidian Vault 知识库目录绑定、实时自动同步配置、一键全量同步、批量导出 ZIP / HTML
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesCenterScreen(
    store: Store,
    onBack: () -> Unit,
    onOpenBookNotes: (BookNoteSummary) -> Unit,
    onJumpToReader: (bookUrl: String, chapterIndex: Int, fallbackTitle: String, fallbackAuthor: String, fallbackSourceId: String, fallbackCover: String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isEink = LocalEinkMode.current

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { store.migrateLegacyHighlightsIfNeeded() }
    }

    val allNotes = remember(store.notesTick) { store.notesStore.allNotes() }
    val bookSummaries = remember(allNotes) { NoteQueryEngine.summarizeByBook(allNotes) }
    val allCharacters = remember(allNotes) { allNotes.flatMap { it.characterNames }.distinct() }
    val allGeneralTags = remember(allNotes, store.notesTick) {
        (allNotes.flatMap { it.generalTags } + store.notesStore.availableGeneralTags()).distinct()
    }
    val obsidianCfg = remember(store.obsidianTick) { store.obsidianConfig() }

    var tab by remember { mutableIntStateOf(0) } // 0 = 按书籍, 1 = 跨书搜索
    var keyword by remember { mutableStateOf("") }
    var chapterKeyword by remember { mutableStateOf("") }
    var selectedCharacter by remember { mutableStateOf<String?>(null) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var selectedColor by remember { mutableStateOf<NoteHighlightColor?>(null) }
    var onlyAnnotated by remember { mutableStateOf(false) }

    var showObsidianSheet by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<BookNoteEntry?>(null) }
    var quoteCardNote by remember { mutableStateOf<BookNoteEntry?>(null) }
    var syncingAll by remember { mutableStateOf(false) }

    // SAF 保存批量 ZIP 或全库 HTML
    var pendingSaveBytes by remember { mutableStateOf<ByteArray?>(null) }
    val saveZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch(Dispatchers.IO) {
                val res = NotesExporter.writeBytesToUri(ctx, uri, bytes)
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, if (res.isSuccess) "Obsidian 笔记包已保存" else "保存失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val saveHtmlLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch(Dispatchers.IO) {
                val res = NotesExporter.writeBytesToUri(ctx, uri, bytes)
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, if (res.isSuccess) "HTML 笔记合集已保存" else "保存失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val filteredNotes = remember(allNotes, keyword, chapterKeyword, selectedCharacter, selectedTag, selectedColor, onlyAnnotated) {
        NoteQueryEngine.filter(
            entries = allNotes,
            query = NoteSearchQuery(
                keyword = keyword,
                character = selectedCharacter,
                tag = selectedTag,
                chapterKeyword = chapterKeyword,
                color = selectedColor,
                onlyWithAnnotation = onlyAnnotated,
            ),
        )
    }

    fun collectAllBooksForExport(): List<Pair<BookExportMeta, List<BookNoteEntry>>> =
        bookSummaries.map { s ->
            val list = store.notesStore.notesForBook(s.bookUrl)
            ObsidianVaultSync.resolveBookMeta(store, s.bookUrl, list) to list
        }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("阅读笔记", fontWeight = FontWeight.Bold)
                        Text(
                            text = "${bookSummaries.size} 本书 · ${allNotes.size} 条记录",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showObsidianSheet = true }) {
                        Icon(
                            Icons.Rounded.Hub,
                            contentDescription = "Obsidian 知识库",
                            tint = if (obsidianCfg.isConfigured) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { showExportMenu = true },
                            enabled = allNotes.isNotEmpty(),
                        ) {
                            Icon(Icons.Rounded.FileDownload, "批量导出")
                        }
                        DropdownMenu(
                            expanded = showExportMenu,
                            onDismissRequest = { showExportMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("分享 Obsidian ZIP 包") },
                                leadingIcon = { Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    scope.launch(Dispatchers.IO) {
                                        val bytes = NotesExporter.buildObsidianZipBytes(
                                            books = collectAllBooksForExport(),
                                            subDir = obsidianCfg.subDir,
                                        )
                                        withContext(Dispatchers.Main) {
                                            NotesExporter.shareBytes(ctx, "SLIM_Obsidian_Notes.zip", "application/zip", bytes)
                                                .onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("保存 Obsidian ZIP 到本地") },
                                leadingIcon = { Icon(Icons.Rounded.FolderZip, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    scope.launch(Dispatchers.IO) {
                                        val bytes = NotesExporter.buildObsidianZipBytes(
                                            books = collectAllBooksForExport(),
                                            subDir = obsidianCfg.subDir,
                                        )
                                        withContext(Dispatchers.Main) {
                                            pendingSaveBytes = bytes
                                            saveZipLauncher.launch("SLIM_Obsidian_Notes.zip")
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("分享全库交互 HTML") },
                                leadingIcon = { Icon(Icons.Rounded.Language, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    scope.launch(Dispatchers.IO) {
                                        val html = NotesExporter.renderLibraryHtml(collectAllBooksForExport())
                                        withContext(Dispatchers.Main) {
                                            NotesExporter.shareBytes(
                                                ctx,
                                                "SLIM_Reading_Notes.html",
                                                "text/html",
                                                html.toByteArray(Charsets.UTF_8),
                                            ).onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("保存全库 HTML 到本地") },
                                leadingIcon = { Icon(Icons.Rounded.SaveAlt, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    scope.launch(Dispatchers.IO) {
                                        val html = NotesExporter.renderLibraryHtml(collectAllBooksForExport())
                                        withContext(Dispatchers.Main) {
                                            pendingSaveBytes = html.toByteArray(Charsets.UTF_8)
                                            saveHtmlLauncher.launch("SLIM_Reading_Notes.html")
                                        }
                                    }
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
        ) {
            // 1. Obsidian 知识库状态条
            ObsidianStatusBanner(
                config = obsidianCfg,
                syncing = syncingAll,
                onClickConfig = { showObsidianSheet = true },
                onSyncAll = {
                    if (syncingAll) return@ObsidianStatusBanner
                    syncingAll = true
                    scope.launch(Dispatchers.IO) {
                        val res = ObsidianVaultSync.syncAllBooks(ctx, store)
                        withContext(Dispatchers.Main) {
                            syncingAll = false
                            val msg = res.fold(
                                onSuccess = { it.message },
                                onFailure = { it.message ?: "同步失败" },
                            )
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )

            // 2. 顶部模式切换：按书籍 | 跨书搜索
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                MiuixSegmentedPicker(
                    items = listOf(0 to "按书籍 (${bookSummaries.size})", 1 to "跨书搜索"),
                    selectedItem = tab,
                    onSelect = { tab = it },
                )
            }

            if (tab == 0) {
                // 按书籍视图
                if (bookSummaries.isEmpty()) {
                    NotesEmptyState(
                        title = "还没有阅读笔记",
                        subtitle = "阅读时在正文中长按任意句子，即可划线、写批注并按人物与标签归类",
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(bookSummaries, key = { it.bookUrl }) { summary ->
                            BookSummaryNoteCard(
                                summary = summary,
                                isPrism = isPrism,
                                isEink = isEink,
                                onClick = { onOpenBookNotes(summary) },
                            )
                        }
                    }
                }
            } else {
                // 跨书多维搜索视图
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = keyword,
                            onValueChange = { keyword = it },
                            placeholder = { Text("搜索关键词、原文、批注、书名", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) },
                            trailingIcon = if (keyword.isNotBlank()) {
                                {
                                    IconButton(onClick = { keyword = "" }) {
                                        Icon(Icons.Rounded.Close, "清空", Modifier.size(16.dp))
                                    }
                                }
                            } else null,
                            singleLine = true,
                            shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.4f),
                        )
                        OutlinedTextField(
                            value = chapterKeyword,
                            onValueChange = { chapterKeyword = it },
                            placeholder = { Text("章节", fontSize = 13.sp) },
                            singleLine = true,
                            shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(0.7f),
                        )
                    }

                    // 多维筛选条：仅看批注 · 颜色 · 人物 · 标签
                    NoteFilterStrip(
                        onlyAnnotated = onlyAnnotated,
                        onToggleAnnotated = { onlyAnnotated = !onlyAnnotated },
                        selectedColor = selectedColor,
                        onSelectColor = { selectedColor = it },
                        characters = allCharacters,
                        selectedCharacter = selectedCharacter,
                        onSelectCharacter = { selectedCharacter = it },
                        generalTags = allGeneralTags,
                        selectedTag = selectedTag,
                        onSelectTag = { selectedTag = it },
                    )
                }

                if (filteredNotes.isEmpty()) {
                    NotesEmptyState(
                        title = if (allNotes.isEmpty()) "还没有阅读笔记" else "未找到匹配记录",
                        subtitle = if (allNotes.isEmpty()) "长按小说正文即可划线、添加批注与人物标签" else "尝试清空部分筛选条件或更换关键词",
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(filteredNotes, key = { it.id }) { note ->
                            NoteItemCard(
                                note = note,
                                showBookHeader = true,
                                isPrism = isPrism,
                                isEink = isEink,
                                onEdit = { editingNote = note },
                                onJump = {
                                    onJumpToReader(
                                        note.bookUrl,
                                        note.chapterIndex,
                                        note.bookTitle,
                                        note.bookAuthor,
                                        note.sourceId,
                                        note.bookCover,
                                    )
                                },
                                onQuoteCard = { quoteCardNote = note },
                                onCopy = {
                                    copyNoteToClipboard(ctx, note)
                                },
                                onDelete = {
                                    store.notesStore.deleteNote(note.id)
                                    Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // 编辑批注弹窗
    editingNote?.let { note ->
        val bookChars = remember(note.bookUrl, store.notesTick) {
            store.notesStore.charactersForBook(note.bookUrl)
        }
        val genTags = remember(store.notesTick) { store.notesStore.availableGeneralTags() }
        NoteEditorSheet(
            quote = note.quote,
            chapterTitle = note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" },
            existingNote = note,
            initialColor = note.color,
            bookCharacters = bookChars,
            availableGeneralTags = genTags,
            onAddCustomGeneralTag = { store.notesStore.addCustomGeneralTag(it) },
            onSave = { annotation, color, tags ->
                store.notesStore.upsertNote(
                    note.copy(
                        annotation = annotation,
                        color = color,
                        tags = tags,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                editingNote = null
                Toast.makeText(ctx, "笔记已更新", Toast.LENGTH_SHORT).show()
            },
            onDelete = {
                store.notesStore.deleteNote(note.id)
                editingNote = null
                Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
            },
            onOpenQuoteCard = { _, anno ->
                editingNote = null
                quoteCardNote = note.copy(annotation = anno)
            },
            onDismiss = { editingNote = null },
        )
    }

    // 书摘卡片弹窗（附带批注）
    quoteCardNote?.let { note ->
        QuoteCardSheet(
            chapterContent = note.quote,
            bookName = note.bookTitle.ifBlank { "拾卷书摘" },
            author = note.bookAuthor,
            chapterName = note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" },
            initialQuote = note.quote,
            initialAnnotation = note.annotation.takeIf { it.isNotBlank() },
            onDismiss = { quoteCardNote = null },
        )
    }

    // Obsidian 知识库配置底部弹窗
    if (showObsidianSheet) {
        ObsidianVaultConfigSheet(
            store = store,
            config = obsidianCfg,
            onDismiss = { showObsidianSheet = false },
        )
    }
}

/**
 * 单本书独立笔记页：
 * - 展示本书封面、划线/批注/人物统计
 * - 支持本书内按章节、人物（本书作用域）、标签、颜色、关键词、仅看批注筛选
 * - 支持按章节正序 / 按最近更新切换排序
 * - 支持单书导出 Markdown / 交互式 HTML（分享或保存到本地）与一键同步至 Obsidian
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookNotesScreen(
    store: Store,
    bookUrl: String,
    fallbackTitle: String = "",
    fallbackAuthor: String = "",
    fallbackSourceId: String = "",
    fallbackCover: String = "",
    onBack: () -> Unit,
    onJumpToReader: (bookUrl: String, chapterIndex: Int, fallbackTitle: String, fallbackAuthor: String, fallbackSourceId: String, fallbackCover: String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isEink = LocalEinkMode.current

    val rawNotes = remember(bookUrl, store.notesTick) { store.notesStore.notesForBook(bookUrl) }
    val exportMeta = remember(bookUrl, rawNotes, fallbackTitle, fallbackAuthor, fallbackSourceId, fallbackCover) {
        val resolved = ObsidianVaultSync.resolveBookMeta(store, bookUrl, rawNotes)
        resolved.copy(
            title = resolved.title.takeIf { it != "未命名书籍" } ?: fallbackTitle.ifBlank { "未命名书籍" },
            author = resolved.author.ifBlank { fallbackAuthor },
            cover = resolved.cover.ifBlank { fallbackCover },
        )
    }
    val obsidianCfg = remember(store.obsidianTick) { store.obsidianConfig() }

    var keyword by remember { mutableStateOf("") }
    var selectedChapter by remember { mutableStateOf<Int?>(null) }
    var selectedCharacter by remember { mutableStateOf<String?>(null) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var selectedColor by remember { mutableStateOf<NoteHighlightColor?>(null) }
    var onlyAnnotated by remember { mutableStateOf(false) }
    var sortByChapter by remember { mutableStateOf(true) }

    var showExportMenu by remember { mutableStateOf(false) }
    var showObsidianSheet by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<BookNoteEntry?>(null) }
    var quoteCardNote by remember { mutableStateOf<BookNoteEntry?>(null) }
    var syncing by remember { mutableStateOf(false) }

    val bookCharacters = remember(rawNotes) { rawNotes.flatMap { it.characterNames }.distinct() }
    val bookGeneralTags = remember(rawNotes) { rawNotes.flatMap { it.generalTags }.distinct() }
    val chaptersWithNotes = remember(rawNotes) {
        rawNotes.groupBy { it.chapterIndex }
            .entries
            .sortedBy { it.key }
            .map { (idx, list) ->
                idx to (list.firstNotNullOfOrNull { it.chapterTitle.takeIf(String::isNotBlank) } ?: "第 ${idx + 1} 章")
            }
    }

    val displayedNotes = remember(rawNotes, keyword, selectedChapter, selectedCharacter, selectedTag, selectedColor, onlyAnnotated, sortByChapter) {
        val filtered = NoteQueryEngine.filter(
            entries = rawNotes,
            query = NoteSearchQuery(
                keyword = keyword,
                bookUrl = bookUrl,
                character = selectedCharacter,
                tag = selectedTag,
                chapterIndex = selectedChapter,
                color = selectedColor,
                onlyWithAnnotation = onlyAnnotated,
            ),
        )
        if (sortByChapter) NoteQueryEngine.sortForBook(filtered) else NoteQueryEngine.sortByRecent(filtered)
    }

    // SAF 单书保存 .md / .html
    var pendingSaveBytes by remember { mutableStateOf<ByteArray?>(null) }
    val saveMdLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch(Dispatchers.IO) {
                val res = NotesExporter.writeBytesToUri(ctx, uri, bytes)
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, if (res.isSuccess) "Markdown 笔记已保存" else "保存失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val saveHtmlLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (uri != null && bytes != null) {
            scope.launch(Dispatchers.IO) {
                val res = NotesExporter.writeBytesToUri(ctx, uri, bytes)
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, if (res.isSuccess) "HTML 笔记已保存" else "保存失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = exportMeta.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${rawNotes.size} 条划线 · ${rawNotes.count { it.hasAnnotation }} 条批注",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (!obsidianCfg.isConfigured) {
                                showObsidianSheet = true
                            } else if (!syncing) {
                                syncing = true
                                scope.launch(Dispatchers.IO) {
                                    val res = ObsidianVaultSync.syncBook(ctx, store, bookUrl)
                                    withContext(Dispatchers.Main) {
                                        syncing = false
                                        Toast.makeText(
                                            ctx,
                                            res.getOrElse { "同步失败：${it.message}" },
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            }
                        },
                    ) {
                        Icon(
                            Icons.Rounded.Hub,
                            contentDescription = "同步至 Obsidian",
                            tint = if (obsidianCfg.isConfigured) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { showExportMenu = true },
                            enabled = rawNotes.isNotEmpty(),
                        ) {
                            Icon(Icons.Rounded.FileDownload, "导出本书笔记")
                        }
                        DropdownMenu(
                            expanded = showExportMenu,
                            onDismissRequest = { showExportMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("分享 Markdown (.md)") },
                                leadingIcon = { Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    val md = NotesExporter.renderBookMarkdown(exportMeta, rawNotes)
                                    val name = NotesExporter.sanitizeBookFileName(exportMeta.title, exportMeta.author, "md")
                                    NotesExporter.shareBytes(ctx, name, "text/markdown", md.toByteArray(Charsets.UTF_8))
                                        .onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("保存 Markdown 到本地") },
                                leadingIcon = { Icon(Icons.Rounded.Description, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    val md = NotesExporter.renderBookMarkdown(exportMeta, rawNotes)
                                    val name = NotesExporter.sanitizeBookFileName(exportMeta.title, exportMeta.author, "md")
                                    pendingSaveBytes = md.toByteArray(Charsets.UTF_8)
                                    saveMdLauncher.launch(name)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("分享交互 HTML (.html)") },
                                leadingIcon = { Icon(Icons.Rounded.Language, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    val html = NotesExporter.renderBookHtml(exportMeta, rawNotes)
                                    val name = NotesExporter.sanitizeBookFileName(exportMeta.title, exportMeta.author, "html")
                                    NotesExporter.shareBytes(ctx, name, "text/html", html.toByteArray(Charsets.UTF_8))
                                        .onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("保存交互 HTML 到本地") },
                                leadingIcon = { Icon(Icons.Rounded.SaveAlt, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    val html = NotesExporter.renderBookHtml(exportMeta, rawNotes)
                                    val name = NotesExporter.sanitizeBookFileName(exportMeta.title, exportMeta.author, "html")
                                    pendingSaveBytes = html.toByteArray(Charsets.UTF_8)
                                    saveHtmlLauncher.launch(name)
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(if (obsidianCfg.isConfigured) "Obsidian Vault 设置" else "绑定 Obsidian Vault") },
                                leadingIcon = { Icon(Icons.Rounded.Hub, null, Modifier.size(18.dp)) },
                                onClick = {
                                    showExportMenu = false
                                    showObsidianSheet = true
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
        ) {
            // 搜索框 + 排序切换
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    placeholder = { Text("搜本书原文、批注、人物、章节", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) },
                    trailingIcon = if (keyword.isNotBlank()) {
                        {
                            IconButton(onClick = { keyword = "" }) {
                                Icon(Icons.Rounded.Close, "清空", Modifier.size(16.dp))
                            }
                        }
                    } else null,
                    singleLine = true,
                    shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = { sortByChapter = !sortByChapter },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.SwapVert, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (sortByChapter) "按章" else "最新", fontSize = 12.sp)
                }
            }

            // 章节快捷筛选行（仅在有多个章节有笔记时显示）
            if (chaptersWithNotes.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = selectedChapter == null,
                        onClick = { selectedChapter = null },
                        label = { Text("全部章节", fontSize = 11.5.sp) },
                    )
                    chaptersWithNotes.forEach { (chIdx, chName) ->
                        val sel = selectedChapter == chIdx
                        FilterChip(
                            selected = sel,
                            onClick = { selectedChapter = if (sel) null else chIdx },
                            label = { Text(chName.take(14), fontSize = 11.5.sp) },
                        )
                    }
                }
            }

            // 多维筛选条：仅看批注 · 颜色 · 本书人物 · 标签
            Box(Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                NoteFilterStrip(
                    onlyAnnotated = onlyAnnotated,
                    onToggleAnnotated = { onlyAnnotated = !onlyAnnotated },
                    selectedColor = selectedColor,
                    onSelectColor = { selectedColor = it },
                    characters = bookCharacters,
                    selectedCharacter = selectedCharacter,
                    onSelectCharacter = { selectedCharacter = it },
                    generalTags = bookGeneralTags,
                    selectedTag = selectedTag,
                    onSelectTag = { selectedTag = it },
                )
            }

            if (displayedNotes.isEmpty()) {
                NotesEmptyState(
                    title = if (rawNotes.isEmpty()) "本书还没有笔记" else "没有匹配的笔记",
                    subtitle = if (rawNotes.isEmpty()) "在阅读本书时，长按正文即可划线、写批注并按人物和标签整理" else "换个关键词或清空筛选试试",
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (sortByChapter) {
                        val grouped = displayedNotes.groupBy { it.chapterIndex }
                        grouped.forEach { (chIdx, list) ->
                            val headerTitle = list.firstNotNullOfOrNull { it.chapterTitle.takeIf(String::isNotBlank) }
                                ?: "第 ${chIdx + 1} 章"
                            item(key = "header_$chIdx") {
                                Text(
                                    text = headerTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp),
                                )
                            }
                            items(list, key = { it.id }) { note ->
                                NoteItemCard(
                                    note = note,
                                    showBookHeader = false,
                                    isPrism = isPrism,
                                    isEink = isEink,
                                    onEdit = { editingNote = note },
                                    onJump = {
                                        onJumpToReader(
                                            note.bookUrl,
                                            note.chapterIndex,
                                            exportMeta.title,
                                            exportMeta.author,
                                            fallbackSourceId.ifBlank { note.sourceId },
                                            exportMeta.cover,
                                        )
                                    },
                                    onQuoteCard = { quoteCardNote = note },
                                    onCopy = { copyNoteToClipboard(ctx, note) },
                                    onDelete = {
                                        store.notesStore.deleteNote(note.id)
                                        Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
                                    },
                                )
                            }
                        }
                    } else {
                        items(displayedNotes, key = { it.id }) { note ->
                            NoteItemCard(
                                note = note,
                                showBookHeader = false,
                                isPrism = isPrism,
                                isEink = isEink,
                                onEdit = { editingNote = note },
                                onJump = {
                                    onJumpToReader(
                                        note.bookUrl,
                                        note.chapterIndex,
                                        exportMeta.title,
                                        exportMeta.author,
                                        fallbackSourceId.ifBlank { note.sourceId },
                                        exportMeta.cover,
                                    )
                                },
                                onQuoteCard = { quoteCardNote = note },
                                onCopy = { copyNoteToClipboard(ctx, note) },
                                onDelete = {
                                    store.notesStore.deleteNote(note.id)
                                    Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    editingNote?.let { note ->
        val bookChars = remember(bookUrl, store.notesTick) { store.notesStore.charactersForBook(bookUrl) }
        val genTags = remember(store.notesTick) { store.notesStore.availableGeneralTags() }
        NoteEditorSheet(
            quote = note.quote,
            chapterTitle = note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" },
            existingNote = note,
            initialColor = note.color,
            bookCharacters = bookChars,
            availableGeneralTags = genTags,
            onAddCustomGeneralTag = { store.notesStore.addCustomGeneralTag(it) },
            onSave = { annotation, color, tags ->
                store.notesStore.upsertNote(
                    note.copy(
                        annotation = annotation,
                        color = color,
                        tags = tags,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                editingNote = null
                Toast.makeText(ctx, "笔记已保存", Toast.LENGTH_SHORT).show()
            },
            onDelete = {
                store.notesStore.deleteNote(note.id)
                editingNote = null
                Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
            },
            onOpenQuoteCard = { _, anno ->
                editingNote = null
                quoteCardNote = note.copy(annotation = anno)
            },
            onDismiss = { editingNote = null },
        )
    }

    quoteCardNote?.let { note ->
        QuoteCardSheet(
            chapterContent = note.quote,
            bookName = exportMeta.title,
            author = exportMeta.author,
            chapterName = note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" },
            initialQuote = note.quote,
            initialAnnotation = note.annotation.takeIf { it.isNotBlank() },
            onDismiss = { quoteCardNote = null },
        )
    }

    if (showObsidianSheet) {
        ObsidianVaultConfigSheet(
            store = store,
            config = obsidianCfg,
            onDismiss = { showObsidianSheet = false },
        )
    }
}

private fun copyNoteToClipboard(ctx: Context, note: BookNoteEntry) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val text = if (note.hasAnnotation) "${note.quote}\n\n批注：${note.annotation}" else note.quote
    cm?.setPrimaryClip(ClipData.newPlainText("shijuan_note", text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

@Composable
private fun ObsidianStatusBanner(
    config: ObsidianSyncConfig,
    syncing: Boolean,
    onClickConfig: () -> Unit,
    onSyncAll: () -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isEink = LocalEinkMode.current
    val shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp)

    Surface(
        shape = shape,
        color = if (isEink) MaterialTheme.colorScheme.surface
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isEink) 1.dp else 0.7.dp,
            color = if (isEink) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(shape)
            .clickable(onClick = onClickConfig),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Hub,
                contentDescription = null,
                tint = if (config.isConfigured) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (config.isConfigured) {
                        val sub = config.subDir.trim().ifBlank { "根目录" }
                        "Obsidian · ${config.treeLabel.ifBlank { "Vault" }}/$sub"
                    } else {
                        "连接 Obsidian 知识库"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (config.isConfigured) {
                        when {
                            config.lastSyncMessage.isNotBlank() -> config.lastSyncMessage
                            config.autoSync -> "实时自动同步已开启，保留手写区"
                            else -> "已绑定本地知识库目录"
                        }
                    } else {
                        "绑定本地目录，批注变更自动增量同步"
                    },
                    fontSize = 11.5.sp,
                    color = if (config.isConfigured && !config.lastSyncOk && config.lastSyncAt > 0L) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (config.isConfigured) {
                FilledTonalButton(
                    onClick = onSyncAll,
                    enabled = !syncing,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = if (isPrism) prismShape(10.dp) else RoundedCornerShape(10.dp),
                ) {
                    Text(if (syncing) "同步中…" else "同步", fontSize = 12.sp)
                }
            } else {
                TextButton(
                    onClick = onClickConfig,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("绑定", fontSize = 12.5.sp)
                }
            }
        }
    }
}

@Composable
private fun BookSummaryNoteCard(
    summary: BookNoteSummary,
    isPrism: Boolean,
    isEink: Boolean,
    onClick: () -> Unit,
) {
    val shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp)
    Surface(
        shape = shape,
        color = if (isEink) MaterialTheme.colorScheme.surface
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isEink) 1.dp else 0.7.dp,
            color = if (isEink) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(
                cover = summary.bookCover,
                name = summary.bookTitle,
                modifier = Modifier.size(width = 56.dp, height = 78.dp),
                corner = 8.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = summary.bookTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.bookAuthor.isNotBlank()) {
                    Text(
                        text = summary.bookAuthor,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "${summary.totalCount} 条划线  ${summary.annotationCount} 条批注  更新 ${formatNoteTime(summary.lastUpdatedAt).take(10)}",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (summary.characters.isNotEmpty() || summary.generalTags.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        summary.characters.take(4).forEach { ch ->
                            TinyTag("人物/$ch", MaterialTheme.colorScheme.primary)
                        }
                        summary.generalTags.take(3).forEach { tag ->
                            TinyTag("#$tag", MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun NoteFilterStrip(
    onlyAnnotated: Boolean,
    onToggleAnnotated: () -> Unit,
    selectedColor: NoteHighlightColor?,
    onSelectColor: (NoteHighlightColor?) -> Unit,
    characters: List<String>,
    selectedCharacter: String?,
    onSelectCharacter: (String?) -> Unit,
    generalTags: List<String>,
    selectedTag: String?,
    onSelectTag: (String?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = onlyAnnotated,
            onClick = onToggleAnnotated,
            label = { Text("仅看批注", fontSize = 11.5.sp) },
        )
        NoteHighlightColor.entries.forEach { c ->
            val sel = selectedColor == c
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(c.accentArgb))
                    .border(
                        width = if (sel) 2.2.dp else 0.dp,
                        color = if (sel) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                        shape = CircleShape,
                    )
                    .clickable { onSelectColor(if (sel) null else c) },
                contentAlignment = Alignment.Center,
            ) {
                if (sel) {
                    Icon(Icons.Rounded.Check, c.label, tint = Color.White, modifier = Modifier.size(13.dp))
                }
            }
        }
        characters.forEach { ch ->
            val sel = selectedCharacter == ch
            FilterChip(
                selected = sel,
                onClick = { onSelectCharacter(if (sel) null else ch) },
                label = { Text("人物/$ch", fontSize = 11.5.sp) },
            )
        }
        generalTags.forEach { t ->
            val sel = selectedTag == t
            FilterChip(
                selected = sel,
                onClick = { onSelectTag(if (sel) null else t) },
                label = { Text("#$t", fontSize = 11.5.sp) },
            )
        }
    }
}

@Composable
private fun NoteItemCard(
    note: BookNoteEntry,
    showBookHeader: Boolean,
    isPrism: Boolean,
    isEink: Boolean,
    onEdit: () -> Unit,
    onJump: () -> Unit,
    onQuoteCard: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp)
    val accent = if (isEink) MaterialTheme.colorScheme.onSurface else Color(note.color.accentArgb)

    Surface(
        shape = shape,
        color = if (isEink) MaterialTheme.colorScheme.surface
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isEink) 1.dp else 0.7.dp,
            color = if (isEink) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onEdit),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 顶部来源行
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Spacer(Modifier.width(7.dp))
                val headerText = if (showBookHeader) {
                    val b = note.bookTitle.ifBlank { "未命名书籍" }
                    val c = note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" }
                    "《$b》 $c"
                } else {
                    note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" }
                }
                Text(
                    text = headerText,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatNoteTime(note.updatedAt).take(16),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                )
            }

            // 原文摘录
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
            ) {
                Box(
                    modifier = Modifier
                        .width(3.5.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(accent),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = note.quote,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 22.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            // 个人批注
            if (note.hasAnnotation) {
                Surface(
                    shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                    color = if (isEink) MaterialTheme.colorScheme.surface
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = if (isEink) BorderStroke(0.8.dp, MaterialTheme.colorScheme.onSurface) else null,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "批注",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = note.annotation,
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 21.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            // 标签与人物 Chips
            if (note.tags.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    note.characterNames.forEach { ch ->
                        TinyTag("人物/$ch", MaterialTheme.colorScheme.primary)
                    }
                    note.generalTags.forEach { t ->
                        TinyTag("#$t", MaterialTheme.colorScheme.secondary)
                    }
                }
            }

            // 底部快捷操作栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onJump,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.MenuBook, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("原文", fontSize = 12.sp)
                }
                TextButton(
                    onClick = onQuoteCard,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("卡片", fontSize = 12.sp)
                }
                TextButton(
                    onClick = onCopy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("复制", fontSize = 12.sp)
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NotesEmptyState(
    title: String,
    subtitle: String,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Rounded.EditNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Obsidian Vault 本地目录直连配置弹窗
 */
@Composable
fun ObsidianVaultConfigSheet(
    store: Store,
    config: ObsidianSyncConfig,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current

    var subDir by remember(config.subDir) { mutableStateOf(config.subDir) }
    var autoSync by remember(config.autoSync) { mutableStateOf(config.autoSync) }
    var syncing by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val label = ObsidianVaultSync.takePersistablePermission(ctx, uri)
            val updated = store.obsidianConfig().copy(
                treeUri = uri.toString(),
                treeLabel = label,
                subDir = subDir.trim(),
                autoSync = autoSync,
                lastSyncOk = true,
                lastSyncMessage = "已绑定目录：$label",
            )
            store.saveObsidianConfig(updated)
            Toast.makeText(ctx, "已绑定 Obsidian Vault：$label", Toast.LENGTH_SHORT).show()
        }
    }

    val shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp)

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        contentScroll = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(
                    rememberScrollState(),
                    enabled = LocalFlClashSheetScrollEnabled.current,
                )
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Hub, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Obsidian 知识库同步", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "关闭")
                }
            }

            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = "本地 Vault 文件夹",
                    subtitle = if (config.isConfigured) {
                        config.treeLabel.ifBlank { "已授权目录" }.take(20)
                    } else {
                        "未绑定，点击选择目录"
                    },
                    onClick = { folderPicker.launch(null) },
                )
                MiuixDivider()
                MiuixSwitchPreference(
                    title = "批注变更实时同步",
                    subtitle = "增删改批注后静默增量写入",
                    checked = autoSync,
                    onCheckedChange = { checked ->
                        autoSync = checked
                        store.saveObsidianConfig(store.obsidianConfig().copy(autoSync = checked, subDir = subDir.trim()))
                    },
                )
            }

            OutlinedTextField(
                value = subDir,
                onValueChange = { subDir = it },
                label = { Text("Vault 内子目录（留空则直接写入授权目录）", fontSize = 12.sp) },
                placeholder = { Text("例如 SLIM 或 Reading/SLIM", fontSize = 13.sp) },
                singleLine = true,
                shape = shape,
                modifier = Modifier.fillMaxWidth(),
            )

            Surface(
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            ) {
                Text(
                    text = "同步安全保护：每本书生成「书名 - 作者.md」，仅更新 <!-- SLIM:NOTES:START --> 与 <!-- SLIM:NOTES:END --> 之间的同步区及统计属性，你在 Obsidian 手写的读后感与双向链接会被完整保留。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (config.isConfigured) {
                    OutlinedButton(
                        onClick = {
                            store.saveObsidianConfig(ObsidianSyncConfig(subDir = subDir.trim(), autoSync = autoSync))
                            Toast.makeText(ctx, "已解绑 Obsidian 目录", Toast.LENGTH_SHORT).show()
                        },
                        shape = shape,
                    ) {
                        Text("解绑")
                    }
                }
                Button(
                    onClick = {
                        store.saveObsidianConfig(store.obsidianConfig().copy(subDir = subDir.trim(), autoSync = autoSync))
                        if (!store.obsidianConfig().isConfigured) {
                            folderPicker.launch(null)
                            return@Button
                        }
                        if (syncing) return@Button
                        syncing = true
                        scope.launch(Dispatchers.IO) {
                            val res = ObsidianVaultSync.syncAllBooks(ctx, store)
                            withContext(Dispatchers.Main) {
                                syncing = false
                                val msg = res.fold(
                                    onSuccess = { it.message },
                                    onFailure = { it.message ?: "同步失败" },
                                )
                                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = !syncing,
                    shape = shape,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            syncing -> "正在同步…"
                            config.isConfigured -> "保存并全量同步"
                            else -> "选择 Vault 目录"
                        }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
