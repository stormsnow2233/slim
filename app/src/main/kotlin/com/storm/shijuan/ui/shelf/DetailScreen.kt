package com.storm.shijuan.ui.shelf

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.BasicComponent as MiuixBasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import com.storm.shijuan.data.core.ShijuanDeepLink
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.BookComment
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.network.Offline
import com.storm.shijuan.data.source.comic.STATE_ERROR
import com.storm.shijuan.data.source.comic.STATE_PAUSED
import com.storm.shijuan.data.source.comic.STATE_RUNNING
import com.storm.shijuan.data.source.novel.BookRepo
import com.storm.shijuan.data.source.novel.CommentRepo
import com.storm.shijuan.data.source.novel.Source
import com.storm.shijuan.data.source.novel.Sources
import com.storm.shijuan.data.source.novel.Wenku8Direct
import com.storm.shijuan.data.storage.ExportState
import com.storm.shijuan.data.storage.Exporter
import com.storm.shijuan.data.storage.NovelDownloader
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.ui.CoverCache
import com.storm.shijuan.ui.components.AdaptiveDialog
import com.storm.shijuan.ui.components.AdaptiveLinearProgressIndicator
import com.storm.shijuan.ui.components.AdaptiveModalBottomSheet
import com.storm.shijuan.ui.components.BookCommentCard
import com.storm.shijuan.ui.components.BookCover
import com.storm.shijuan.ui.components.CommentNoticeBanner
import com.storm.shijuan.ui.components.CommentRepliesBottomSheet
import com.storm.shijuan.ui.components.EmptyState
import com.storm.shijuan.ui.components.FinishedDateDialog
import com.storm.shijuan.ui.components.FlClashModalBottomSheet
import com.storm.shijuan.ui.components.HapticUtil
import com.storm.shijuan.ui.components.LocalFlClashSheetScrollEnabled
import com.storm.shijuan.ui.components.MiuixSegmentedPicker
import com.storm.shijuan.ui.components.PrismDropdownMenu
import com.storm.shijuan.ui.components.SlimLoadingIndicator
import com.storm.shijuan.ui.components.TinyTag
import com.storm.shijuan.ui.components.prismStaggeredEnter
import com.storm.shijuan.ui.components.rememberPersistedLazyListState
import com.storm.shijuan.ui.sources.CloudflareVerifyDialog
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.PrismMotion

private val OK_GREEN = Color(0xFF4C7A54)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    book: Book,
    store: Store,
    onBack: () -> Unit,
    onRead: (Book, List<Chapter>, Int, Int) -> Unit,
    onShelfChanged: () -> Unit,
    onOpenNotes: (Book) -> Unit = {},
) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var full by remember { mutableStateOf(book) }
    var toc by remember { mutableStateOf<List<Chapter>>(store.loadToc(book.url)) }
    var loading by remember { mutableStateOf(toc.isEmpty()) }
    var error by remember { mutableStateOf("") }
    var inShelf by remember { mutableStateOf(store.inShelf(book)) }
    var showToc by remember { mutableStateOf(false) }
    var tocQuery by remember { mutableStateOf("") }
    var expandedIntro by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var pendingFormat by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var verifyTarget by remember { mutableStateOf<Source?>(null) }
    val export by Exporter.state.collectAsState()
    val wenku8Progress by Wenku8Direct.downloadProgress.collectAsState()
    var orderAscending by remember(book.url) { mutableStateOf(true) }
    var requestId by remember(book.url) { mutableIntStateOf(0) }
    var loadJob by remember(book.url) { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // 书评状态（切换书籍或自动换源后自动重置，仅在切到「书评」Tab 时懒加载）
    val supportsComments = remember(full.sourceId) { CommentRepo.supportsBookComments(full.sourceId) }
    val supportsCommentReplies = remember(full.sourceId) { CommentRepo.supportsReplies(full.sourceId) }
    var detailTab by remember(full.url, full.sourceId) { mutableIntStateOf(0) } // 0 = 目录, 1 = 书评
    var bookComments by remember(full.url, full.sourceId) { mutableStateOf<List<BookComment>>(emptyList()) }
    var commentTotalCount by remember(full.url, full.sourceId) { mutableIntStateOf(0) }
    var commentNextCursor by remember(full.url, full.sourceId) { mutableStateOf("") }
    var commentHasMore by remember(full.url, full.sourceId) { mutableStateOf(false) }
    var commentNotice by remember(full.url, full.sourceId) { mutableStateOf("") }
    var commentLoading by remember(full.url, full.sourceId) { mutableStateOf(false) }
    var commentLoadingMore by remember(full.url, full.sourceId) { mutableStateOf(false) }
    var commentError by remember(full.url, full.sourceId) { mutableStateOf("") }
    var commentLoadedOnce by remember(full.url, full.sourceId) { mutableStateOf(false) }
    var activeReplyComment by remember(full.url, full.sourceId) { mutableStateOf<BookComment?>(null) }
    var commentLoadJob by remember(full.url, full.sourceId) { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun loadBookComments(cursor: String = "", append: Boolean = false, forceRefresh: Boolean = false) {
        if (!supportsComments) return
        val targetBook = full
        if (!append) commentLoadJob?.cancel()
        commentLoadJob = scope.launch {
            if (append) {
                commentLoadingMore = true
            } else {
                commentLoading = true
                commentError = ""
            }
            val result = withContext(Dispatchers.IO) {
                CommentRepo.getBookComments(
                    book = targetBook,
                    cursor = cursor,
                    forceRefresh = forceRefresh,
                    store = store,
                )
            }
            if (full.url != targetBook.url || full.sourceId != targetBook.sourceId) return@launch
            result.onSuccess { page ->
                bookComments = if (append) {
                    (bookComments + page.comments).distinctBy { "${it.id}_${it.timeMs}_${it.content.hashCode()}" }
                } else {
                    page.comments
                }
                if (page.totalCount > 0) commentTotalCount = page.totalCount
                commentNextCursor = page.nextCursor
                commentHasMore = page.hasMore && page.nextCursor.isNotBlank()
                commentNotice = page.notice
                commentError = ""
                commentLoadedOnce = true
            }.onFailure { err ->
                if (!append) {
                    commentError = err.message?.takeIf { it.isNotBlank() } ?: "书评加载失败"
                }
                commentLoadedOnce = true
            }
            commentLoading = false
            commentLoadingMore = false
        }
    }

    DisposableEffect(full.url, full.sourceId) {
        onDispose { commentLoadJob?.cancel() }
    }

    LaunchedEffect(detailTab, full.url, full.sourceId, supportsComments) {
        if (detailTab == 1 && supportsComments && !commentLoadedOnce && !commentLoading) {
            loadBookComments(cursor = "", append = false, forceRefresh = false)
        }
    }

    val chapterList = remember(toc, tocQuery, orderAscending) {
        val filtered = if (tocQuery.isBlank()) toc else toc.filter { it.name.contains(tocQuery, true) }
        if (orderAscending) filtered else filtered.asReversed()
    }

    val triedSources = remember(book.name) { mutableSetOf(book.sourceId) }

    fun loadToc(force: Boolean = false) {
        val currentRequest = ++requestId
        loadJob?.cancel()
        if (full.external) {
            loading = false
            error = "请前往外部网页观看"
            return
        }
        if (full.sourceId == "local") {
            loadJob = scope.launch {
                loading = true
                val localToc = withContext(Dispatchers.IO) { store.loadToc(full.url) }
                toc = localToc
                error = if (localToc.isEmpty()) "本地目录不存在，请重新导入文件" else ""
                loading = false
            }
            return
        }
        loadJob = scope.launch {
            // 离线：本地有目录就直接用，不去撞网络；本地没有就直说
            if (!force && !Offline.isOnline(ctx)) {
                if (toc.isEmpty()) error = "离线模式：这本的目录没存过，联网后再进"
                loading = false
                return@launch
            }
            loading = true
            error = ""
            withContext(Dispatchers.IO) {
                if (force) Net.clearPageCache()
                var currentBook = full
                var success = false
                var lastError = ""
                var timedOut = false
                var lastTimeoutSec = 30L

                while (!success) {
                    val src = Sources.byId(currentBook.sourceId)
                    if (src != null) {
                        val tocTimeoutMs = if (currentBook.sourceId == "wenku8") 65_000L else 30_000L
                        lastTimeoutSec = tocTimeoutMs / 1000L
                        // 普通书源 30s 超时自动换源；轻小说文库需下载全本数据包，放宽至 65s
                        val timedResult = withTimeoutOrNull(tocTimeoutMs) {
                            runCatching { BookRepo.getDetailAndToc(src, currentBook) }
                        }
                        if (timedResult == null) {
                            timedOut = true
                            lastError = ""
                        } else if (timedResult.isFailure) {
                            timedOut = false
                            val msg = timedResult.exceptionOrNull()?.message.orEmpty().trim()
                            if (msg.isNotBlank()) lastError = msg
                        } else {
                            timedOut = false
                            val (det, tocRes) = timedResult.getOrThrow()
                            currentBook = currentBook.copy(
                                name = det.name.ifBlank { currentBook.name },
                                author = det.author.ifBlank { currentBook.author },
                                cover = det.cover.ifBlank { currentBook.cover },
                                intro = det.intro.ifBlank { currentBook.intro },
                                latest = det.latest.ifBlank { currentBook.latest },
                                kind = det.kind.ifBlank { currentBook.kind },
                                wordCount = det.wordCount.ifBlank { currentBook.wordCount },
                            )
                            val chs = tocRes.getOrNull()?.chapters.orEmpty()
                            if (chs.isNotEmpty()) {
                                toc = chs
                                store.saveToc(currentBook.url, chs)
                                currentBook = currentBook.copy(
                                    cover = currentBook.cover.ifBlank { tocRes.getOrNull()?.cover.orEmpty() },
                                    intro = currentBook.intro.ifBlank { tocRes.getOrNull()?.intro.orEmpty() },
                                    author = currentBook.author.ifBlank { tocRes.getOrNull()?.author.orEmpty() },
                                )
                                store.rememberBook(currentBook)
                                if (store.inShelf(currentBook)) CoverCache.ensureCached(ctx, currentBook.cover)
                                full = currentBook
                                success = true
                                break
                            } else {
                                val msg = tocRes.exceptionOrNull()?.message.orEmpty().trim()
                                if (msg.isNotBlank()) lastError = msg
                            }
                        }
                    }

                    // 30s 内未成功获取有效目录，尝试自动换源
                    val nextSource = currentBook.altSources.firstOrNull { it.sourceId !in triedSources && it.url.isNotBlank() }
                    if (nextSource != null) {
                        triedSources.add(nextSource.sourceId)
                        val switchReason = if (timedOut) "目录获取超时" else "目录获取失败"
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                ctx,
                                "「${src?.name ?: "当前书源"}」${switchReason}，已自动切换至「${nextSource.sourceName}」",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        currentBook = nextSource.copy(
                            altSources = currentBook.altSources,
                            cover = nextSource.cover.ifBlank { currentBook.cover },
                            author = nextSource.author.ifBlank { currentBook.author },
                            intro = nextSource.intro.ifBlank { currentBook.intro },
                        )
                        full = currentBook
                    } else {
                        break
                    }
                }

                if (!success && toc.isEmpty()) {
                    error = if (!timedOut && lastError.isNotBlank()) {
                        lastError
                    } else {
                        "${lastTimeoutSec}s内未能获取到目录，已自动重试全部备选源。可点击右上角「换源」手动挑选"
                    }
                }
                loading = false
            }
        }
    }

    DisposableEffect(book.url) {
        onDispose { loadJob?.cancel() }
    }

    LaunchedEffect(book.url) {
        if (book.external) {
            toc = emptyList()
            loading = false
            error = "请前往外部网页观看"
            return@LaunchedEffect
        }
        if (book.sourceId == "local") {
            val localToc = withContext(Dispatchers.IO) { store.loadToc(book.url) }
            toc = localToc
            error = if (localToc.isEmpty()) "本地目录不存在，请重新导入文件" else ""
            loading = false
            return@LaunchedEffect
        }
        if (toc.isNotEmpty()) {
            // 有缓存：先把目录放出来，详情后台补，打开就秒显
            val s0 = Sources.byId(book.sourceId)
            if (s0 != null) withContext(Dispatchers.IO) {
                val det = runCatching { BookRepo.getDetail(s0, full) }.getOrNull()
                if (det != null) {
                    full = full.copy(
                        name = det.name.ifBlank { full.name },
                        author = det.author.ifBlank { full.author },
                        cover = det.cover.ifBlank { full.cover },
                        intro = det.intro.ifBlank { full.intro },
                        latest = det.latest.ifBlank { full.latest },
                        kind = det.kind.ifBlank { full.kind },
                    )
                    store.rememberBook(full)
                }
            }
            return@LaunchedEffect
        }
        loadToc()
    }

    // 上次读到哪：阅读记忆优先（不管在不在书架都记得），其次书架进度
    val shelfItem = remember(full.url) {
        store.shelf().find { it.book.url == full.url && it.book.sourceId == full.sourceId }
    }
    val record = remember(full.url, toc.size) { store.recordOf(full) }
    val startIdx = (record?.chapterIndex ?: shelfItem?.chapterIndex ?: 0)
        .coerceIn(0, (toc.size - 1).coerceAtLeast(0))
    val startName = record?.chapterName?.ifBlank { null } ?: shelfItem?.chapterName.orEmpty()
    val startPage = record?.pageIndex ?: shelfItem?.pageIndex ?: store.loadBookPage(full.url, startIdx)

    fun read(idx: Int, fromContinue: Boolean = false) {
        if (toc.isEmpty()) return
        val targetIdx = idx.coerceIn(0, toc.size - 1)
        val page = if (fromContinue || targetIdx == startIdx) startPage else store.loadBookPage(full.url, targetIdx)
        onRead(full, toc, targetIdx, page)
    }

    fun doExport(format: String) {
        if (toc.isEmpty()) {
            Toast.makeText(ctx, "目录还没加载出来", Toast.LENGTH_SHORT).show()
            return
        }
        showExport = true
        Exporter.start(ctx, full, toc, format, store)
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingFormat.isNotBlank()) doExport(pendingFormat)
        else if (!granted) Toast.makeText(ctx, "没存储权限，存不到下载目录", Toast.LENGTH_SHORT).show()
        pendingFormat = ""
    }

    fun requestExport(format: String) {
        pendingFormat = format
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            doExport(format)
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (verifyTarget != null) {
            CloudflareVerifyDialog(
                url = verifyTarget!!.base,
                sourceName = verifyTarget!!.name,
                store = store,
                onDismiss = { verifyTarget = null },
                onVerified = {
                    verifyTarget = null
                    loadToc(force = true)
                }
            )
        }

        // 背景：封面虚化（墨水屏关闭虚化渐变以保持高对比度）
        if (full.cover.isNotBlank() && !LocalEinkMode.current) AsyncImageBlur(full.cover)

        // 离线缓存状态与弹窗（提升至 LazyColumn 外部，避免滚动离屏时丢失弹窗状态）
        val dlTask = if (!full.isLocalOrImported && !full.external && toc.isNotEmpty()) {
            NovelDownloader.tasks.firstOrNull { it.key == NovelDownloader.keyOf(full) }
        } else null
        var cacheTick by remember { mutableIntStateOf(0) }
        val cachedIndices = remember(full.url, toc.size, dlTask?.doneChapters, cacheTick) {
            if (!full.isLocalOrImported && !full.external && toc.isNotEmpty()) {
                NovelDownloader.cachedIndices(full, toc)
            } else emptySet()
        }
        var cacheDialog by remember { mutableStateOf(false) }
        var chapterPicker by remember { mutableStateOf(false) }
        var selectedChapters by remember { mutableStateOf<Set<Int>>(emptySet()) }

        if (cacheDialog) {
            AdaptiveDialog(
                onDismissRequest = { cacheDialog = false },
                title = { Text("选择缓存方式") },
                text = { Text("分卷下载可勾选或取消勾选章节（取消已缓存章节会删除本地缓存），全卷下载全部章节，更新下载只下载最新一章。") },
                confirmButton = {
                    Column {
                        TextButton(onClick = {
                            cacheDialog = false
                            NovelDownloader.start(full, toc, force = true)
                        }) { Text("全卷下载") }
                        TextButton(onClick = {
                            cacheDialog = false
                            selectedChapters = cachedIndices
                            chapterPicker = true
                        }) { Text("分卷下载") }
                        TextButton(onClick = {
                            cacheDialog = false
                            if (!NovelDownloader.startLatestIfMissing(full, toc)) {
                                Toast.makeText(ctx, "最新一章已经缓存，没有更新", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("更新下载") }
                    }
                },
            )
        }
        if (chapterPicker) {
            AdaptiveDialog(
                onDismissRequest = { chapterPicker = false },
                title = { Text("选择章节（已缓存 ${cachedIndices.size} 章）") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 460.dp)) {
                        items(toc, key = { it.url + it.index }) { ch ->
                            val checked = ch.index in selectedChapters
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedChapters = if (checked) selectedChapters - ch.index else selectedChapters + ch.index
                                    }
                                    .padding(vertical = 2.dp),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedChapters = if (isChecked) selectedChapters + ch.index else selectedChapters - ch.index
                                    },
                                )
                                Text(
                                    formatTocTitle(ch),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        chapterPicker = false
                        val toDelete = cachedIndices - selectedChapters
                        val toDownload = selectedChapters - cachedIndices
                        if (toDelete.isNotEmpty()) {
                            NovelDownloader.deleteChapters(full, toc.filter { it.index in toDelete })
                            cacheTick++
                        }
                        if (toDownload.isNotEmpty()) {
                            NovelDownloader.startSelected(full, toc.filter { it.index in toDownload })
                        }
                        if (toDelete.isNotEmpty() && toDownload.isEmpty()) {
                            Toast.makeText(ctx, "已删除 ${toDelete.size} 章本地缓存", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("确认") }
                },
                dismissButton = {
                    TextButton(onClick = { chapterPicker = false }) { Text("取消") }
                },
            )
        }

        AnimatedVisibility(
            visible = true,
            enter = fadeIn(tween(260)),
        ) {
            Column(Modifier.fillMaxSize()) {

                val finishedRec = remember(full.url, book.url, store.finishedTick) {
                    store.finishedRecordOf(full.url, isComic = false)
                        ?: store.finishedRecordOf(book.url, isComic = false)
                }
                var showFinishedDialog by remember { mutableStateOf(false) }
                if (showFinishedDialog) {
                    FinishedDateDialog(
                        title = full.name,
                        initialDate = finishedRec?.finishedDate.orEmpty(),
                        alreadyFinished = finishedRec != null,
                        onDismiss = { showFinishedDialog = false },
                        onConfirm = { pickedDate ->
                            store.markBookFinished(full, pickedDate)
                            Toast.makeText(ctx, "已记录读完日期：$pickedDate", Toast.LENGTH_SHORT).show()
                        },
                        onUnmark = {
                            finishedRec?.let { store.unmarkFinishedByKey(it.key) }
                            store.unmarkFinished(full.url, isComic = false)
                            store.unmarkFinished(book.url, isComic = false)
                            Toast.makeText(ctx, "已取消已读完标记", Toast.LENGTH_SHORT).show()
                        },
                    )
                }

                // ── 固定顶栏（返回 / 章节数 / 分享 / 右上角三点菜单） ──
                val tocCountText = if (!loading && toc.isNotEmpty()) "${toc.size} 章" else null
                val moreMenuBlock: @Composable () -> Unit = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                Icons.Rounded.MoreVert,
                                "更多",
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        PrismDropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(if (finishedRec != null) "已读完 · ${finishedRec.finishedDate}" else "标记为已读完")
                                },
                                leadingIcon = {
                                    Icon(
                                        if (finishedRec != null) Icons.Rounded.CheckCircle else Icons.Rounded.TaskAlt,
                                        null,
                                        tint = if (finishedRec != null) Color(0xFFD49B35) else LocalContentColor.current,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    showFinishedDialog = true
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            if (!full.isLocalOrImported && !full.external) {
                                DropdownMenuItem(
                                    text = { Text("下载 TXT") },
                                    leadingIcon = { Icon(Icons.Rounded.Description, null) },
                                    trailingIcon = { Text("${toc.size} 章", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                    onClick = {
                                        menuOpen = false
                                        requestExport("txt")
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("下载 EPUB") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.MenuBook, null) },
                                    trailingIcon = { Text("带目录", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                    onClick = {
                                        menuOpen = false
                                        requestExport("epub")
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("缓存") },
                                    leadingIcon = { Icon(Icons.Rounded.CloudDownload, null) },
                                    trailingIcon = { Text("${toc.size} 章", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                    onClick = {
                                        menuOpen = false
                                        NovelDownloader.start(full, toc, force = true)
                                        Toast.makeText(ctx, "已开始后台离线缓存", Toast.LENGTH_SHORT).show()
                                    },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            }
                            if (!full.external) {
                                DropdownMenuItem(
                                    text = { Text("刷新目录") },
                                    leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                                    onClick = {
                                        menuOpen = false
                                        toc = emptyList()
                                        loadToc()
                                    },
                                )
                            }
                            if (!full.isLocalOrImported) {
                                DropdownMenuItem(
                                    text = { Text("复制书籍链接") },
                                    leadingIcon = { Icon(Icons.Rounded.Link, null) },
                                    onClick = {
                                        menuOpen = false
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("书架", full.url))
                                        Toast.makeText(ctx, "链接已复制", Toast.LENGTH_SHORT).show()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("浏览器打开") },
                                    leadingIcon = { Icon(Icons.Rounded.OpenInBrowser, null) },
                                    onClick = {
                                        menuOpen = false
                                        runCatching {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(full.url)))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack, "返回",
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (tocCountText != null) {
                        Text(
                            tocCountText, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                    if (!full.isLocalOrImported) {
                        IconButton(
                            onClick = {
                                val shareText = ShijuanDeepLink.buildBookShareText(full)
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "分享《${full.name}》")
                                    putExtra(Intent.EXTRA_TEXT, shareText)
                                }
                                runCatching {
                                    ctx.startActivity(Intent.createChooser(sendIntent, "分享《${full.name}》"))
                                }.onFailure {
                                    Toast.makeText(ctx, "无法调起分享面板", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Icon(
                                Icons.Rounded.Share,
                                "分享拾卷专属链接",
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }
                    moreMenuBlock()
                }

                // ── 统一可滚动主体（封面头部 + 简介 + 操作行 + 离线缓存条 + 目录） ──
                val isPrismDetail = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
                val sortRotation by animateFloatAsState(
                    targetValue = if (orderAscending) 0f else 180f,
                    animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.72f, stiffness = 420f),
                    label = "detail-sort-rot",
                )
                val bookNoteCount = remember(full.url, store.notesTick) {
                    store.notesStore.noteCountForBook(full.url)
                }
                val previewToc = remember(toc, orderAscending) {
                    if (orderAscending) toc.take(12) else toc.takeLast(12).asReversed()
                }
                val detailListState = rememberPersistedLazyListState("detail_${book.url}")

                LazyColumn(
                    state = detailListState,
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    // 封面 + 标题 + 作者 + 元信息 + 开始阅读按钮
                    item(key = "header_cover") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                        ) {
                            BookCover(
                                cover = full.cover,
                                name = full.name,
                                modifier = Modifier
                                    .size(width = 104.dp, height = 148.dp)
                                    .prismStaggeredEnter(index = 0, offsetY = 14.dp),
                                corner = 10.dp,
                                finished = finishedRec != null,
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(
                                Modifier
                                    .weight(1f)
                                    .prismStaggeredEnter(index = 1, offsetY = 14.dp),
                            ) {
                                Text(
                                    full.name,
                                    style = MaterialTheme.typography.headlineMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    full.author.ifBlank { "佚名" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val metaParts = listOfNotNull(
                                    full.kind.takeIf { it.isNotBlank() },
                                    full.latest.takeIf { it.isNotBlank() }?.let { "更新 ${it.take(10)}" },
                                )
                                if (metaParts.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        metaParts.joinToString("  "),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (finishedRec != null) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "已读完 · ${finishedRec.finishedDate}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFD49B35),
                                        modifier = Modifier.clickable { showFinishedDialog = true },
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                if (full.external) {
                                    Button(
                                        onClick = {
                                            runCatching {
                                                ctx.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(full.downloadUrl.ifBlank { full.url }))
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("打开下载页")
                                    }
                                } else {
                                    Button(
                                        onClick = { read(startIdx, fromContinue = true) },
                                        enabled = toc.isNotEmpty(),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.MenuBook, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            when {
                                                startName.isNotBlank() -> {
                                                    val pageStr = if (startPage > 0) " (第${startPage + 1}页)" else ""
                                                    "继续阅读 ${startName.take(8)}$pageStr"
                                                }
                                                toc.isNotEmpty() -> "开始阅读"
                                                loading -> "加载中…"
                                                else -> "暂无目录"
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                    }

                    // 简介（支持平滑弹簧展开/收起，随整页滚动不挤压目录）
                    if (full.intro.isNotBlank()) {
                        item(key = "header_intro") {
                            var introHasOverflow by remember(book.url, full.intro) { mutableStateOf(false) }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .prismStaggeredEnter(index = 2, offsetY = 12.dp)
                                    .animateContentSize(animationSpec = PrismMotion.ContentSizeSpring),
                            ) {
                                Text(
                                    full.intro,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (expandedIntro) Int.MAX_VALUE else 3,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 21.sp,
                                    onTextLayout = { res ->
                                        if (!expandedIntro) introHasOverflow = res.hasVisualOverflow
                                    },
                                    modifier = Modifier.clickable(enabled = introHasOverflow || expandedIntro) {
                                        expandedIntro = !expandedIntro
                                    },
                                )
                                if (introHasOverflow || expandedIntro) {
                                    TextButton(
                                        onClick = { expandedIntro = !expandedIntro },
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.height(30.dp),
                                    ) {
                                        Text(if (expandedIntro) "收起" else "展开简介", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    // 操作行
                    item(key = "header_actions") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .prismStaggeredEnter(index = 3, offsetY = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = {
                                if (isPrismDetail) HapticUtil.tick(ctx)
                                if (inShelf) {
                                    store.removeFromShelf(full.url, full.sourceId)
                                    inShelf = false
                                } else {
                                    store.addToShelf(full)
                                    inShelf = true
                                    val snapshot = full
                                    val tocSnapshot = toc
                                    scope.launch(Dispatchers.IO) {
                                        if (tocSnapshot.isNotEmpty()) store.saveToc(snapshot.url, tocSnapshot)
                                        CoverCache.ensureCached(ctx, snapshot.cover)
                                    }
                                }
                                onShelfChanged()
                            }) {
                                androidx.compose.animation.AnimatedContent(
                                    targetState = inShelf,
                                    transitionSpec = {
                                        (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)) +
                                            androidx.compose.animation.scaleIn(
                                                androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 520f),
                                                initialScale = 0.72f,
                                            )) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(90))
                                    },
                                    label = "detail-shelf-icon",
                                ) { saved ->
                                    Icon(
                                        if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                        null, Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(5.dp))
                                Text(if (inShelf) "已在书架" else "加入书架")
                            }
                            TextButton(onClick = { showToc = true }, enabled = !full.external) {
                                Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("目录")
                            }
                            TextButton(
                                onClick = {
                                    if (isPrismDetail) HapticUtil.tick(ctx)
                                    onOpenNotes(full)
                                },
                                enabled = !full.external,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Rounded.EditNote, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (bookNoteCount > 0) "笔记($bookNoteCount)" else "笔记", fontSize = 13.sp)
                            }
                            TextButton(
                                onClick = {
                                    if (isPrismDetail) HapticUtil.tick(ctx)
                                    orderAscending = !orderAscending
                                },
                                enabled = !full.external,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.SwapVert,
                                    null,
                                    Modifier
                                        .size(16.dp)
                                        .graphicsLayer { rotationZ = if (isPrismDetail) sortRotation else 0f },
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (orderAscending) "正序" else "倒序", fontSize = 12.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            if (toc.isNotEmpty()) {
                                TextButton(onClick = { read(toc.size - 1) }) {
                                    Text("看最新")
                                }
                            }
                        }
                    }

                    // ── 离线缓存整本状态条 ──
                    if (!full.isLocalOrImported && !full.external && toc.isNotEmpty()) {
                        item(key = "header_cache_bar") {
                            val isRunning = dlTask?.state == STATE_RUNNING
                            val cachedCount = cachedIndices.size
                            val isAllCached = toc.isNotEmpty() && cachedCount >= toc.size

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isAllCached) OK_GREEN.copy(alpha = 0.12f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        if (isAllCached) Icons.Rounded.CheckCircle else Icons.Rounded.CloudDownload,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = if (isAllCached) OK_GREEN else MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            when {
                                                isAllCached -> "已完成整本离线，全书共 ${toc.size} 章均已存入本地"
                                                isRunning -> "正在离线 (${dlTask?.doneChapters ?: cachedCount}/${toc.size} 章)" +
                                                    (if (dlTask?.speedFormatted?.isNotBlank() == true) " (${dlTask.speedFormatted})" else "")
                                                dlTask?.state == STATE_PAUSED -> "离线已暂停，已缓存 $cachedCount/${toc.size} 章"
                                                dlTask?.state == STATE_ERROR -> "离线未完成，已缓存 $cachedCount/${toc.size} 章，点重试"
                                                cachedCount > 0 -> "已离线 $cachedCount/${toc.size} 章，可离线阅读"
                                                else -> "整本离线缓存，断网随心读"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isAllCached) OK_GREEN else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (dlTask != null && dlTask.state == STATE_RUNNING) {
                                            Spacer(Modifier.height(4.dp))
                                            AdaptiveLinearProgressIndicator(
                                                progress = { dlTask.percent },
                                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    val cacheBtnLabel = when {
                                        isRunning -> "暂停"
                                        dlTask?.state == STATE_PAUSED -> "继续"
                                        dlTask?.state == STATE_ERROR -> "重试"
                                        else -> "缓存"
                                    }
                                    val onCacheBtnClick: () -> Unit = {
                                        when {
                                            isRunning -> NovelDownloader.pause(dlTask!!.key)
                                            dlTask?.state == STATE_PAUSED || dlTask?.state == STATE_ERROR -> NovelDownloader.resume(dlTask.key)
                                            else -> cacheDialog = true
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = onCacheBtnClick,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.height(30.dp),
                                    ) {
                                        if (isRunning) {
                                            CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 1.5.dp)
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text(cacheBtnLabel, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }

                    item(key = "header_divider") {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }

                    if (supportsComments) {
                        item(key = "detail_tab_switcher") {
                            val tocTabLabel = if (toc.isNotEmpty()) "目录 (${toc.size})" else "目录"
                            val loadedCommentCount = if (commentTotalCount > 0) commentTotalCount else bookComments.size
                            val commentTabLabel = if (loadedCommentCount > 0) "书评 ($loadedCommentCount)" else "书评"
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                            ) {
                                MiuixSegmentedPicker(
                                    items = listOf(
                                        0 to tocTabLabel,
                                        1 to commentTabLabel,
                                    ),
                                    selectedItem = detailTab,
                                    onSelect = { detailTab = it },
                                )
                            }
                        }
                    }

                    // 目录预览 / 加载 / 错误状态 vs 书评列表
                    if (!supportsComments || detailTab == 0) {
                    if (loading) {
                        item(key = "toc_loading") {
                            val wenku8Aid = remember(full.url, full.sourceId) {
                                if (full.sourceId == "wenku8") Wenku8Direct.extractAid(full.url) else null
                            }
                            val activeWenku8Progress =
                                if (wenku8Aid != null && wenku8Progress?.aid == wenku8Aid) wenku8Progress else null
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                SlimLoadingIndicator(message = "正在加载目录…", size = 84.dp)
                                if (full.sourceId == "wenku8") {
                                    Spacer(Modifier.height(10.dp))
                                    val progressText = if (activeWenku8Progress != null && activeWenku8Progress.downloadedBytes > 0L) {
                                        val mb = activeWenku8Progress.downloadedBytes / (1024.0 * 1024.0)
                                        val mbText = String.format(java.util.Locale.US, "%.1f", mb)
                                        "轻小说文库正在拉取全本数据包（已下载 $mbText MB），首次完成后全本离线秒开"
                                    } else {
                                        "轻小说文库正在拉取全本数据包，大部头首次加载稍候片刻…"
                                    }
                                    Text(
                                        text = progressText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )
                                }
                            }
                        }
                    } else if (full.external) {
                        item(key = "toc_external") {
                            EmptyState(title = "请前往外部网页观看", subtitle = "点击上方按钮前往下载页")
                        }
                    } else if (error.isNotBlank()) {
                        item(key = "toc_error") {
                            val isRestricted = error.contains("403") || error.contains("Cloudflare") || full.sourceId == "wenku8"
                            EmptyState(
                                title = "目录没加载出来",
                                subtitle = error,
                                action = {
                                    if (isRestricted) {
                                        Button(
                                            onClick = { verifyTarget = Sources.byId(full.sourceId) },
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                        ) {
                                            Icon(Icons.Rounded.Security, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("完成安全验证 (Cloudflare)")
                                        }
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    if (full.sourceId != "local") {
                                        Button(
                                            onClick = {
                                                runCatching {
                                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(full.url)))
                                                }
                                            },
                                        ) { Text("浏览器打开") }
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    Button(
                                        onClick = { loadToc(force = true) },
                                    ) { Text("重试") }
                                },
                            )
                        }
                    } else {
                        itemsIndexed(previewToc, key = { _, it -> it.url + it.index }) { idx, ch ->
                            val prevVol = previewToc.getOrNull(idx - 1)?.volume.orEmpty()
                            if (ch.volume.isNotBlank() && ch.volume != prevVol) {
                                Text(
                                    ch.volume,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                                )
                            }
                            val shownTitle = formatTocTitle(ch)
                            val isCached = ch.index in cachedIndices
                            val isCurrent = ch.index == startIdx && startName.isNotBlank()
                            if (isMiuix) {
                                MiuixCard(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp),
                                    cornerRadius = 16.dp,
                                ) {
                                    MiuixBasicComponent(onClick = { read(ch.index) }) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                shownTitle,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = if (ch.index == startIdx) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (ch.isVip) {
                                                Spacer(Modifier.width(6.dp))
                                                TinyTag("VIP", Color(0xFFD97706))
                                            }
                                            if (isCached) {
                                                Spacer(Modifier.width(6.dp))
                                                TinyTag("已缓存", OK_GREEN)
                                            }
                                            if (isCurrent) {
                                                Spacer(Modifier.width(6.dp))
                                                TinyTag("上次读到")
                                            }
                                        }
                                    }
                                }
                            } else {
                                Column(Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { read(ch.index) }
                                            .padding(horizontal = 22.dp, vertical = 13.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            shownTitle,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (ch.index == startIdx) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (ch.isVip) {
                                            Spacer(Modifier.width(6.dp))
                                            TinyTag("VIP", Color(0xFFD97706))
                                        }
                                        if (isCached) {
                                            Spacer(Modifier.width(6.dp))
                                            TinyTag("已缓存", OK_GREEN)
                                        }
                                        if (isCurrent) {
                                            Spacer(Modifier.width(6.dp))
                                            TinyTag("上次读到")
                                        }
                                    }
                                }
                            }
                        }
                        if (toc.size > 12) {
                            item(key = "toc_view_all") {
                                TextButton(
                                    onClick = { showToc = true },
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                ) { Text("查看全部 ${toc.size} 章") }
                            }
                        }
                    }
                    } else {
                        // ── 书评 Tab（直接在统一 LazyColumn 内渲染，封面与简介可一起滚出屏幕） ──
                        item(key = "comments_toolbar") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val shownTotal = if (commentTotalCount > 0) commentTotalCount else bookComments.size
                                Text(
                                    text = if (shownTotal > 0) "共 $shownTotal 条书评" else "书评",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { loadBookComments(cursor = "", append = false, forceRefresh = true) },
                                    enabled = !commentLoading,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("刷新", fontSize = 12.sp)
                                }
                            }
                        }

                        if (commentNotice.isNotBlank()) {
                            item(key = "comments_notice") {
                                CommentNoticeBanner(
                                    notice = commentNotice,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                )
                            }
                        }

                        when {
                            commentLoading && bookComments.isEmpty() -> {
                                item(key = "comments_loading") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 32.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        SlimLoadingIndicator(message = "正在加载书评…", size = 76.dp)
                                    }
                                }
                            }
                            commentError.isNotBlank() && bookComments.isEmpty() -> {
                                item(key = "comments_error") {
                                    EmptyState(
                                        title = "书评没加载出来",
                                        subtitle = commentError,
                                        action = {
                                            Button(onClick = { loadBookComments(cursor = "", append = false, forceRefresh = true) }) {
                                                Text("重试")
                                            }
                                        },
                                    )
                                }
                            }
                            bookComments.isEmpty() -> {
                                item(key = "comments_empty") {
                                    EmptyState(
                                        title = "暂无书评",
                                        subtitle = if (commentNotice.isNotBlank()) commentNotice else "这本书目前还没有书评，点击刷新试试",
                                    )
                                }
                            }
                            else -> {
                                itemsIndexed(
                                    items = bookComments,
                                    key = { idx, item -> "book_comment_${idx}_${item.id}" },
                                ) { _, comment ->
                                    BookCommentCard(
                                        comment = comment,
                                        supportsReplies = supportsCommentReplies,
                                        onOpenReplies = { activeReplyComment = it },
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 5.dp),
                                    )
                                }
                                if (commentHasMore) {
                                    item(key = "comments_load_more") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 20.dp, vertical = 10.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            OutlinedButton(
                                                onClick = { loadBookComments(cursor = commentNextCursor, append = true) },
                                                enabled = !commentLoadingMore,
                                            ) {
                                                if (commentLoadingMore) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(14.dp),
                                                        strokeWidth = 2.dp,
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                }
                                                Text(if (commentLoadingMore) "加载中…" else "加载更多")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 导出进度浮层
        if (showExport && (export.running || export.finished || export.failed)) {
            ExportSheet(
                export = export,
                onCancel = { Exporter.cancel(ctx); showExport = false },
                onClose = { showExport = false },
            )
        }
    }

    // 楼中楼回复弹窗（提升至 LazyColumn 外部）
    val replyComment = activeReplyComment
    if (replyComment != null) {
        CommentRepliesBottomSheet(
            sourceId = full.sourceId,
            book = full,
            parentComment = replyComment,
            onDismiss = { activeReplyComment = null },
        )
    }

    // 全屏目录抽屉
    if (showToc) {
        val sheetCachedIndices = remember(full.url, toc.size, showToc) {
            if (!full.isLocalOrImported && !full.external && toc.isNotEmpty()) {
                NovelDownloader.cachedIndices(full, toc)
            } else emptySet()
        }
        val isPrismSheet = LocalAppThemeStyle.current == AppThemeStyle.Prism
        val tocSheetContent: @Composable ColumnScope.() -> Unit = {
            Column(Modifier.fillMaxHeight(if (isPrismSheet) 1f else 0.86f)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("目录", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { orderAscending = !orderAscending },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.SwapVert, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (orderAscending) "正序" else "倒序", fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${toc.size} 章", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextField(
                    value = tocQuery,
                    onValueChange = { tocQuery = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(48.dp),
                    placeholder = { Text("搜索章节", fontSize = 14.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) },
                )
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                ) {
                    itemsIndexed(chapterList, key = { _, it -> it.url + it.index }) { idx, ch ->
                        val prevVol = chapterList.getOrNull(idx - 1)?.volume.orEmpty()
                        if (ch.volume.isNotBlank() && ch.volume != prevVol) {
                            Text(
                                ch.volume,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                            )
                        }
                        val shownTitle = formatTocTitle(ch)
                        val isCached = ch.index in sheetCachedIndices
                        val isCurrent = ch.index == startIdx && startName.isNotBlank()
                        if (isMiuix) {
                            MiuixCard(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                                cornerRadius = 16.dp,
                            ) {
                                MiuixBasicComponent(onClick = {
                                    showToc = false
                                    read(ch.index)
                                }) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            shownTitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (ch.index == startIdx) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (ch.isVip) {
                                            Spacer(Modifier.width(6.dp))
                                            TinyTag("VIP", Color(0xFFD97706))
                                        }
                                        if (isCached) {
                                            Spacer(Modifier.width(6.dp))
                                            TinyTag("已缓存", OK_GREEN)
                                        }
                                        if (isCurrent) {
                                            Spacer(Modifier.width(6.dp))
                                            TinyTag("上次读到")
                                        }
                                    }
                                }
                            }
                        } else {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showToc = false
                                            read(ch.index)
                                        }
                                        .padding(horizontal = 22.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        shownTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (ch.index == startIdx) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (ch.isVip) {
                                        Spacer(Modifier.width(6.dp))
                                        TinyTag("VIP", Color(0xFFD97706))
                                    }
                                    if (isCached) {
                                        Spacer(Modifier.width(6.dp))
                                        TinyTag("已缓存", OK_GREEN)
                                    }
                                    if (isCurrent) {
                                        Spacer(Modifier.width(6.dp))
                                        TinyTag("上次读到")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (isPrismSheet) {
            FlClashModalBottomSheet(
                onDismissRequest = { showToc = false },
                contentScroll = false,
                content = tocSheetContent,
            )
        } else {
            AdaptiveModalBottomSheet(onDismissRequest = { showToc = false }) {
                tocSheetContent()
            }
        }
    }
}

/** 导出进度 / 结果 */
@Composable
private fun ExportSheet(
    export: ExportState,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    val progress by animateFloatAsState(export.percent, tween(280), label = "exp")
    AdaptiveDialog(
        onDismissRequest = { if (!export.running) onClose() },
        title = {
            Text(
                when {
                    export.running -> "正在导出 ${export.format}"
                    export.failed -> "导出没成功"
                    else -> "导出完成"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column {
                Text(
                    export.bookName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                if (export.running) {
                    AdaptiveLinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${export.done} / ${export.total}  ${export.current}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                } else {
                    Text(export.message, fontSize = 13.sp)
                    if (export.savedPath.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            export.savedPath,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (export.running) TextButton(onClick = onCancel) { Text("取消") }
            else TextButton(onClick = onClose) { Text("好") }
        },
    )
}

@Composable
private fun AsyncImageBlur(url: String) {
    Box(Modifier.fillMaxWidth().height(260.dp)) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {}
        coil.compose.AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .blur(38.dp)
                .background(Color.Transparent),
            alpha = 0.22f,
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, MaterialTheme.colorScheme.background)
                )
            )
        )
    }
}

private val TOC_PREFIX_REGEX = Regex("""^(第[一二三四五六七八九十百千万\d]+[章节回话卷部篇集]|\d+[\.、\s]|序[曲章言]?|引子|楔子|尾声|终章|后记|番外|插[图画]|特典|人物)""")

private fun formatTocTitle(ch: Chapter): String {
    val name = ch.name.trim()
    if (name.isEmpty()) return "第${ch.index + 1}章"
    return if (TOC_PREFIX_REGEX.containsMatchIn(name)) name else "第${ch.index + 1}章 $name"
}
