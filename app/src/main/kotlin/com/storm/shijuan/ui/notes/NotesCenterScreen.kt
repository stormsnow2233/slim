package com.storm.shijuan.ui.notes

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.notes.*
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.data.sync.ObsidianVaultSync
import com.storm.shijuan.ui.components.MiuixSegmentedPicker
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.prismShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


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

    val nyBgActive = com.storm.shijuan.ui.components.LocalNewYear2027BgActive.current
    Scaffold(
        containerColor = if (nyBgActive) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = if (nyBgActive) {
                    TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
                } else {
                    TopAppBarDefaults.topAppBarColors()
                },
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

