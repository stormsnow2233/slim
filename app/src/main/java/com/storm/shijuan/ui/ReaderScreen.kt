package com.storm.shijuan.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.system.Os
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.storm.shijuan.data.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun ReaderScreen(
    book: Book,
    chapters: List<Chapter>,
    startIndex: Int,
    initialPage: Int = 0,
    store: Store,
    onBack: () -> Unit,
    onSwitchBook: (Book) -> Unit = {},
    onProgress: (Int, String, Float, Int, Int) -> Unit,
) {
    var currentBook by remember(book.url) { mutableStateOf(book) }
    var currentChapters by remember(book.url) { mutableStateOf(chapters) }
    val triedSources = remember(book.name) { mutableSetOf(book.sourceId) }
    var index by remember { mutableIntStateOf(startIndex.coerceIn(0, maxOf(0, currentChapters.size - 1))) }
    var targetPageForChapter by remember {
        mutableIntStateOf(if (initialPage > 0) initialPage else store.loadBookPage(currentBook.url, startIndex))
    }
    var content by remember { mutableStateOf<Content?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var showBar by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    // 源站这本看不了时（章节页出错/收费），一键搜同名书换源
    var altLoading by remember { mutableStateOf(false) }
    var altBooks by remember { mutableStateOf<List<Book>>(emptyList()) }
    var prefs by remember { mutableStateOf(store.readerPrefs()) }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    var verifyTarget by remember { mutableStateOf<Source?>(null) }

    // 章内分页状态
    var pageCount by remember { mutableIntStateOf(0) }
    var pagerState by remember { mutableStateOf<PagerState?>(null) }
    var currentPage by remember { mutableIntStateOf(targetPageForChapter) }
    var sliderPage by remember { mutableStateOf<Int?>(null) }
    var lastSave by remember { mutableLongStateOf(0L) }

    val theme = ReaderThemes.getOrElse(prefs.themeIndex) { ReaderThemes[0] }
    val ctx = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val tocState = rememberLazyListState()
    val chapter = currentChapters.getOrNull(index)

    val backgroundFile = remember(ctx) { File(ctx.filesDir, "reader-background") }
    var hasBackground by remember(backgroundFile) { mutableStateOf(backgroundFile.isFile) }
    var backgroundRevision by remember(backgroundFile) { mutableIntStateOf(0) }
    var importingBackground by remember { mutableStateOf(false) }
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !importingBackground) {
            importingBackground = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { importReaderBackground(ctx, uri, backgroundFile) }
                }
                importingBackground = false
                result.onSuccess {
                    backgroundRevision++
                    hasBackground = true
                }.onFailure {
                    Toast.makeText(ctx, "无法使用这张图片，请选择 25 MB 以内的有效图片", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun persistProgress() {
        val p = when {
            prefs.pageMode == 1 -> if (pageCount > 0) (currentPage + 1).toFloat() / pageCount else 0f
            scrollState.maxValue > 0 -> scrollState.value.toFloat() / scrollState.maxValue
            else -> 0f
        }
        if (prefs.pageMode != 1 && !loading && scrollState.maxValue > 0) {
            store.saveBookScroll(currentBook.url, index, scrollState.value)
        }
        store.saveBookPage(currentBook.url, index, currentPage)
        onProgress(index, currentChapters.getOrNull(index)?.name.orEmpty(), p, currentPage, currentChapters.size)
    }

    // 先保存离开的正文页，切章滑动所用的占位页不进入阅读进度。
    fun switchChapter(newIndex: Int, newPage: Int = 0) {
        if (newIndex !in currentChapters.indices || newIndex == index) return
        persistProgress()
        loading = true
        content = null
        pagerState = null
        pageCount = 0
        sliderPage = null
        lastSave = 0L
        targetPageForChapter = newPage
        currentPage = newPage
        index = newIndex
    }

    // 加载章节 + 30s超时自动换源 + 后台预取下一章
    LaunchedEffect(index, currentBook.url) {
        val ch = currentChapters.getOrNull(index) ?: return@LaunchedEffect
        loading = true
        error = ""
        content = null
        pageCount = 0
        pagerState = null
        currentPage = targetPageForChapter
        val savedScroll = store.loadBookScroll(currentBook.url, index)
        if (savedScroll <= 0) scrollState.scrollTo(0)
        withContext(Dispatchers.IO) {
            val src = Sources.byId(currentBook.sourceId)
            val cached = store.loadContent(ch.url, currentBook.sourceId)
            if (cached != null && !BookRepo.isTranscodeOrPiracyError(cached) && !BookRepo.isSoftError(cached)) {
                content = Content(ch.name, cached)
                loading = false
            } else if (src == null) {
                error = "这个书源已被删除或停用，换个源看这本"; loading = false
            } else {
                // 30s 内尝试加载正文
                val chapOutcome = withTimeoutOrNull(30_000L) {
                    BookRepo.getChapter(src, ch)
                }
                val loadedContent = chapOutcome?.getOrNull()
                val text = loadedContent?.text.orEmpty()
                val isOk = loadedContent != null && text.isNotBlank() &&
                    !BookRepo.isTranscodeOrPiracyError(text) &&
                    !BookRepo.isSoftError(text)

                if (isOk) {
                    content = loadedContent
                    store.saveContent(ch.url, text, currentBook.sourceId)
                    loading = false
                } else if (chapOutcome?.exceptionOrNull() is QqReading.SubscriptionRequired) {
                    error = chapOutcome.exceptionOrNull()?.message.orEmpty()
                    loading = false
                    return@withContext
                } else {
                    // 正文加载超时（30s）或内容失效，尝试自动换源
                    var switched = false
                    val candidates = currentBook.altSources.filter { it.sourceId !in triedSources && it.url.isNotBlank() }
                    for (alt in candidates) {
                        triedSources.add(alt.sourceId)
                        val altSrc = Sources.byId(alt.sourceId) ?: continue
                        // 获取备选源目录
                        val altTocOutcome = withTimeoutOrNull(10_000L) {
                            runCatching { BookRepo.getToc(altSrc, alt) }.getOrNull()
                        }
                        val altChapters = altTocOutcome?.getOrNull()?.chapters.orEmpty()
                        if (altChapters.isEmpty()) continue

                        // 智能对齐章节
                        val targetIdx = NovelAliasHelper.matchChapterIndex(ch.name, index, altChapters)
                        val altCh = altChapters.getOrNull(targetIdx) ?: continue

                        // 尝试拉取备选源正文（20s以内）
                        val altContentOutcome = withTimeoutOrNull(20_000L) {
                            BookRepo.getChapter(altSrc, altCh)
                        }
                        val altText = altContentOutcome?.getOrNull()?.text.orEmpty()
                        if (altText.isNotBlank() && !BookRepo.isTranscodeOrPiracyError(altText) && !BookRepo.isSoftError(altText)) {
                            // 换源成功！
                            store.saveContent(altCh.url, altText, alt.sourceId)
                            store.saveToc(alt.url, altChapters)
                            val newBook = alt.copy(altSources = currentBook.altSources)
                            store.rememberBook(newBook)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(ctx, "正文加载超时，已自动换源至「${alt.sourceName}」", Toast.LENGTH_SHORT).show()
                                currentBook = newBook
                                currentChapters = altChapters
                                index = targetIdx
                                content = Content(altCh.name, altText)
                                loading = false
                            }
                            switched = true
                            break
                        }
                    }

                    if (!switched) {
                        error = if (!Offline.isOnline(ctx)) "离线模式：这一章没缓存过，联网后再看"
                        else if (chapOutcome == null) "正文加载超时（30s），已自动重试备选源均未成功"
                        else chapOutcome.exceptionOrNull()?.message ?: "加载失败"
                        loading = false
                    }
                }
            }

            // 提前把下一章拉回来，翻到下一章基本不用等
            val next = currentChapters.getOrNull(index + 1)
            val currentSrc = Sources.byId(currentBook.sourceId)
            if (currentSrc != null && next != null) {
                BookRepo.prefetchChapter(currentSrc, next, store)
                if (currentChapters.getOrNull(index + 2) != null) {
                    currentChapters.getOrNull(index + 2)?.let { BookRepo.prefetchChapter(currentSrc, it, store) }
                }
            }
        }
    }

    // 阅读进度回传（节流）
    fun saveProgress(p: Float, page: Int = currentPage) {
        val now = System.currentTimeMillis()
        if (now - lastSave < 1200) return
        lastSave = now
        onProgress(index, chapter?.name ?: "", p, page, currentChapters.size)
    }

    // 滚动模式：使用 snapshotFlow 监听 scrollState.value，debounce(500ms) 只在停下时写盘，IO 抛到 Dispatchers.IO
    LaunchedEffect(currentBook.url, index, prefs.pageMode, loading) {
        if (prefs.pageMode != 1 && !loading) {
            val bookUrl = currentBook.url
            val chapterIndex = index
            snapshotFlow { scrollState.value }
                .debounce(500L)
                .distinctUntilChanged()
                .collect { scrollVal ->
                    val max = scrollState.maxValue
                    if (max > 0) {
                        val ratio = scrollVal.toFloat() / max
                        withContext(Dispatchers.IO) {
                            store.saveBookScroll(bookUrl, chapterIndex, scrollVal)
                        }
                        saveProgress(ratio, 0)
                    }
                }
        }
    }

    // 翻页模式下按页数算进度并实时持久化当前页码
    LaunchedEffect(currentBook.url, index, pagerState, currentPage, pageCount, prefs.pageMode, loading) {
        if (prefs.pageMode == 1 && !loading && pagerState != null && currentPage in 0 until pageCount) {
            store.saveBookPage(currentBook.url, index, currentPage)
            saveProgress((currentPage + 1).toFloat() / pageCount, currentPage)
        }
    }

    // 滚动模式恢复保存的滚动高度
    LaunchedEffect(scrollState.maxValue, index) {
        if (prefs.pageMode != 1 && scrollState.maxValue > 0) {
            val savedScroll = store.loadBookScroll(currentBook.url, index)
            if (savedScroll > 0 && scrollState.value == 0) {
                scrollState.scrollTo(savedScroll.coerceIn(0, scrollState.maxValue))
            }
        }
    }

    val saveOnExit = rememberUpdatedState(::persistProgress)
    DisposableEffect(Unit) { onDispose { saveOnExit.value() } }

    BackHandler(enabled = showSettings || showToc) {
        showSettings = false; showToc = false
    }
    BackHandler(enabled = !showSettings && !showToc && showBar) { showBar = false }

    // 翻页模式下的边缘点击：先翻页，翻到头才切章
    fun handleTap(x: Float, width: Int) {
        if (loading && (x < width * 0.30f || x > width * 0.70f)) return
        if (prefs.pageMode == 1) {
            when {
                x < width * 0.30f -> {
                    val p = pagerState
                    if (p?.isScrollInProgress == true) return
                    if (p != null && p.settledPage > 0) {
                        scope.launch { p.animateScrollToPage(p.settledPage - 1) }
                    } else if (index > 0) switchChapter(index - 1)
                }
                x > width * 0.70f -> {
                    val p = pagerState
                    if (p?.isScrollInProgress == true) return
                    if (p != null && p.settledPage < pageCount - 1) {
                        scope.launch { p.animateScrollToPage(p.settledPage + 1) }
                    } else if (index < currentChapters.size - 1) switchChapter(index + 1)
                }
                else -> showBar = !showBar
            }
        } else {
            when {
                x < width * 0.28f -> if (index > 0) switchChapter(index - 1) else showBar = true
                x > width * 0.72f -> if (index < currentChapters.size - 1) switchChapter(index + 1) else showBar = true
                else -> showBar = !showBar
            }
        }
    }

    val readerTap = rememberUpdatedState(::handleTap)
    Box(
        Modifier
            .fillMaxSize()
            .background(theme.bg)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { offset -> readerTap.value(offset.x, size.width) })
            }
    ) {
        if (hasBackground) {
            key(backgroundRevision) {
                val request = remember(backgroundFile, ctx) {
                    ImageRequest.Builder(ctx)
                        .data(backgroundFile)
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Box(Modifier.matchParentSize().background(theme.bg.copy(alpha = 0.62f)))
        }

        if (verifyTarget != null) {
            CloudflareVerifyDialog(
                url = verifyTarget!!.base,
                sourceName = verifyTarget!!.name,
                store = store,
                onDismiss = { verifyTarget = null },
                onVerified = {
                    verifyTarget = null
                    val ch = chapters.getOrNull(index)
                    if (ch != null) {
                        loading = true
                        error = ""
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val src = Sources.byId(book.sourceId)
                                if (src != null) {
                                    BookRepo.getChapter(src, ch).onSuccess {
                                        content = it; error = ""; store.saveContent(ch.url, it.text, book.sourceId)
                                    }.onFailure { error = it.message ?: "加载失败" }
                                }
                                loading = false
                            }
                        }
                    }
                }
            )
        }

        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(statusBarHeight()))

            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        Modifier.size(24.dp), strokeWidth = 2.dp,
                        color = theme.text.copy(alpha = 0.5f),
                    )
                }

                error.isNotBlank() -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val isRestricted = error.contains("403") || error.contains("Cloudflare") || book.sourceId == "wenku8"
                    Text("这章没加载出来", color = theme.text, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(error, color = theme.text.copy(alpha = 0.6f), fontSize = 12.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    if (currentBook.sourceId == QqReading.ID && chapter != null) {
                        Button(onClick = {
                            runCatching { uriHandler.openUri(chapter.url) }.onFailure {
                                Toast.makeText(ctx, "无法打开 QQ 阅读，请检查是否已安装浏览器", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("在 QQ 阅读打开本章") }
                    }
                    if (isRestricted) {
                        Button(
                            onClick = { verifyTarget = Sources.byId(book.sourceId) },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        ) {
                            Icon(Icons.Rounded.Security, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("完成安全验证 (Cloudflare)")
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    Button(onClick = {
                        val ch = chapter ?: return@Button
                        loading = true
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val src = Sources.byId(currentBook.sourceId)
                                if (src != null) {
                                    BookRepo.getChapter(src, ch).onSuccess {
                                        content = it; error = ""; store.saveContent(ch.url, it.text, src.id)
                                    }.onFailure { error = it.message ?: "加载失败" }
                                }
                                loading = false
                            }
                        }
                    }) { Text("重试") }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { if (index < currentChapters.size - 1) switchChapter(index + 1) }) {
                            Text("下一章")
                        }
                        OutlinedButton(onClick = { showToc = true }) {
                            Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("选择章节")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (altBooks.isEmpty()) {
                        TextButton(enabled = !altLoading, onClick = {
                            altLoading = true
                            scope.launch {
                                val key = currentBook.name.trim().take(24)
                                val found = withContext(Dispatchers.IO) {
                                    val on = store.enabledSources()
                                    val srcs = Sources.all.filter { it.id in on && it.id != currentBook.sourceId }
                                    val got = mutableListOf<Book>()
                                    BookRepo.searchAll(srcs, key) { r ->
                                        if (r.ok) r.books
                                            .filter { it.name.replace(Regex("\\s"), "").contains(key.take(6).replace(Regex("\\s"), ""), true) }
                                            .take(2).let { got.addAll(it) }
                                    }
                                    got.distinctBy { it.sourceId + it.url }.take(5)
                                }
                                altBooks = found
                                altLoading = false
                            }
                        }) {
                            Text(if (altLoading) "正在找其它源…" else "换个源看这本", fontSize = 12.sp)
                        }
                    } else {
                        Text("别的源也收着这本：", color = theme.text.copy(alpha = 0.5f), fontSize = 11.sp)
                        Spacer(Modifier.height(6.dp))
                        altBooks.forEach { b ->
                            TextButton(onClick = { onSwitchBook(b) }) {
                                Text(
                                    "《${b.name}》· ${Sources.byId(b.sourceId)?.name ?: b.sourceId}",
                                    fontSize = 12.sp, maxLines = 1,
                                )
                            }
                        }
                    }
                }

                prefs.pageMode == 1 -> {
                    // ── 章内左右滑动翻页 ──
                    val rawText = content?.text.orEmpty()
                    val rawTitle = content?.title ?: chapter?.name ?: ""
                    val effectiveText = remember(rawText, prefs.convertSimplified) {
                        if (prefs.convertSimplified) ChineseConverter.toSimplified(rawText) else rawText
                    }
                    val effectiveTitle = remember(rawTitle, prefs.convertSimplified) {
                        if (prefs.convertSimplified) ChineseConverter.toSimplified(rawTitle) else rawTitle
                    }
                    val bodyText = remember(effectiveText, prefs.indent) {
                        TextPaginator.normalize(effectiveText, prefs.indent)
                    }
                    Box(Modifier.fillMaxSize()) {
                        key(currentBook.url, index, prefs.fontSize, prefs.lineHeight, prefs.indent, prefs.convertSimplified) {
                            PagedChapter(
                                bodyText = bodyText,
                                title = effectiveTitle,
                                prefs = prefs,
                                colors = theme,
                                initialPage = targetPageForChapter,
                                modifier = Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 8.dp),
                                hasNextChapter = index < currentChapters.lastIndex,
                                onPagerReady = { p, count ->
                                    pagerState = p
                                    pageCount = count
                                },
                                onPageChanged = { page ->
                                    currentPage = page
                                    targetPageForChapter = page
                                },
                                onNextChapter = { switchChapter(index + 1) },
                                onImageClick = { previewImageUrl = it },
                            )
                        }
                        Text(
                            "${currentPage + 1} / $pageCount",
                            color = theme.text.copy(alpha = 0.32f),
                            fontSize = 10.sp,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 6.dp),
                        )
                    }
                }

                else -> {
                    val rawText = content?.text.orEmpty()
                    val rawTitle = content?.title ?: chapter?.name ?: ""
                    val effectiveText = remember(rawText, prefs.convertSimplified) {
                        if (prefs.convertSimplified) ChineseConverter.toSimplified(rawText) else rawText
                    }
                    val effectiveTitle = remember(rawTitle, prefs.convertSimplified) {
                        if (prefs.convertSimplified) ChineseConverter.toSimplified(rawTitle) else rawTitle
                    }
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 22.dp)
                    ) {
                        Spacer(Modifier.height(10.dp))
                        ChapterTitle(effectiveTitle, chapter?.volume.orEmpty(), prefs, theme)
                        BodyText(effectiveText, prefs, theme, onImageClick = { previewImageUrl = it })
                        Spacer(Modifier.height(24.dp))
                        FootNav(index, currentChapters.size, theme) { }
                        Spacer(Modifier.height(60.dp))
                    }
                }
            }
        }

        // ── 顶部栏 ──
        AnimatedVisibility(
            visible = showBar,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(theme.bar)
                    .statusBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    onBack()
                }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = theme.text)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        currentBook.name, color = theme.text, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${index + 1} / ${currentChapters.size}",
                        color = theme.text.copy(alpha = 0.6f), fontSize = 11.sp,
                    )
                }
                IconButton(onClick = { showToc = true }) {
                    Icon(Icons.Rounded.FormatListBulleted, "目录", tint = theme.text)
                }
            }
        }

        // ── 底部栏 ──
        AnimatedVisibility(
            visible = showBar,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(theme.bar)
                    .navigationBarsPadding()
                    .padding(vertical = 4.dp),
            ) {
                if (prefs.pageMode == 1 && pageCount > 1) {
                    val shownPage = (sliderPage ?: currentPage).coerceIn(0, pageCount - 1)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${shownPage + 1} / $pageCount",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = theme.text.copy(alpha = 0.75f),
                            modifier = Modifier.width(58.dp),
                        )
                        AdaptiveSlider(
                            value = shownPage.toFloat(),
                            onValueChange = {
                                // 拖动期间只更新轻量状态，避免每个触摸事件都驱动 Pager 重组和布局。
                                sliderPage = it.roundToInt().coerceIn(0, pageCount - 1)
                            },
                            onValueChangeFinished = {
                                val target = (sliderPage ?: currentPage).coerceIn(0, pageCount - 1)
                                sliderPage = null
                                val pager = pagerState
                                scope.launch { pager?.scrollToPage(target) }
                            },
                            vibrateOnSteps = false,
                            valueRange = 0f..(pageCount - 1).toFloat(),
                            steps = (pageCount - 2).coerceAtLeast(0),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BarAction("上一章", Icons.AutoMirrored.Rounded.KeyboardArrowLeft, theme, index > 0) {
                        switchChapter(index - 1)
                    }
                    BarAction("目录", Icons.Rounded.FormatListBulleted, theme, true) { showToc = true }
                    BarAction("设置", Icons.Rounded.TextFields, theme, true) { showSettings = true }
                    BarAction("下一章", Icons.AutoMirrored.Rounded.KeyboardArrowRight, theme, index < currentChapters.size - 1) {
                        switchChapter(index + 1)
                    }
                }
            }
        }
    }

    // ── 设置面板 ──
    if (showSettings) {
        ModalBottomSheet(onDismissRequest = { showSettings = false }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 30.dp)) {
                Text("阅读设置", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(18.dp))

                Text("字号 ${prefs.fontSize.toInt()}", style = MaterialTheme.typography.bodyMedium)
                AdaptiveSlider(
                    value = prefs.fontSize,
                    onValueChange = { prefs = prefs.copy(fontSize = it); store.saveReaderPrefs(prefs) },
                    valueRange = 14f..30f, steps = 15,
                )

                Spacer(Modifier.height(8.dp))
                Text("行距 ${String.format("%.2f", prefs.lineHeight)}", style = MaterialTheme.typography.bodyMedium)
                AdaptiveSlider(
                    value = prefs.lineHeight,
                    onValueChange = { prefs = prefs.copy(lineHeight = it); store.saveReaderPrefs(prefs) },
                    valueRange = 1.2f..2.4f, steps = 11,
                )

                Spacer(Modifier.height(10.dp))
                Text("阅读配色", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ReaderThemes.forEachIndexed { i, t ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(t.bg)
                                    .clickable {
                                        prefs = prefs.copy(themeIndex = i)
                                        store.saveReaderPrefs(prefs)
                                    }
                            ) {
                                if (i == prefs.themeIndex) {
                                    Icon(
                                        Icons.Rounded.Check, null,
                                        Modifier.size(18.dp).align(Alignment.Center), tint = t.text,
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(t.name, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !importingBackground,
                        onClick = { backgroundPicker.launch(arrayOf("image/*")) },
                    ) {
                        Text(when {
                            importingBackground -> "正在导入背景…"
                            hasBackground -> "更换背景图片"
                            else -> "自定义背景图片"
                        })
                    }
                    if (hasBackground) {
                        TextButton(enabled = !importingBackground, onClick = {
                            if (!backgroundFile.exists() || backgroundFile.delete()) {
                                hasBackground = false
                            } else {
                                Toast.makeText(ctx, "无法移除背景图片", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("恢复纯色") }
                    }
                }

                Spacer(Modifier.height(18.dp))
                Text("翻页方式", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                MiuixSegmentedPicker(
                    items = listOf(0 to "上下滚动", 1 to "左右翻页"),
                    selectedItem = prefs.pageMode,
                    onSelect = {
                        if (prefs.pageMode != it) {
                            pagerState = null
                            pageCount = 0
                            sliderPage = null
                        }
                        prefs = prefs.copy(pageMode = it)
                        store.saveReaderPrefs(prefs)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (prefs.pageMode == 1) "左右滑动在章内翻页，翻到本章最后一页继续滑才进下一章"
                    else "上下滑动阅读，轻点左右两侧切章",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )

                val rawText = content?.text.orEmpty()
                val isTraditional = remember(rawText) { ChineseConverter.isTraditional(rawText) }
                if (isTraditional || prefs.convertSimplified) {
                    Spacer(Modifier.height(16.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("简繁转换", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (prefs.convertSimplified) "当前已转换为简体中文" else "检测到正文为繁体中文，可转为简体",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            )
                        }
                        AdaptiveSwitch(
                            checked = prefs.convertSimplified,
                            onCheckedChange = {
                                prefs = prefs.copy(convertSimplified = it)
                                store.saveReaderPrefs(prefs)
                            },
                        )
                    }
                }
            }
        }
    }

    // ── 目录 ──
    if (showToc) {
        ModalBottomSheet(onDismissRequest = { showToc = false }) {
            Column(Modifier.fillMaxHeight(0.85f)) {
                Text(
                    "目录 · ${currentChapters.size} 章",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                )
                LaunchedEffect(Unit) {
                    runCatching { tocState.scrollToItem(index) }
                }
                LazyColumn(state = tocState, modifier = Modifier.weight(1f)) {
                    items(chapters, key = { it.url + it.index }) { ch ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showToc = false
                                    switchChapter(ch.index, store.loadBookPage(currentBook.url, ch.index))
                                }
                                .padding(horizontal = 22.dp, vertical = 10.dp)
                        ) {
                            if (ch.volume.isNotBlank()) {
                                Text(
                                    ch.volume,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(bottom = 2.dp)
                                )
                            }
                            Text(
                                ch.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (ch.index == index) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onBackground,
                                fontWeight = if (ch.index == index) FontWeight.Medium else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        }
    }

    // ── 轻小说插图全屏缩放预览（参考 MewX 双击缩放与手势操作） ──
    if (previewImageUrl != null) {
        ImageViewerDialog(previewImageUrl!!) { previewImageUrl = null }
    }
}

private fun importReaderBackground(context: Context, uri: Uri, destination: File) {
    val staged = File.createTempFile("reader-background-", ".tmp", destination.parentFile)
    try {
        val input = context.contentResolver.openInputStream(uri) ?: error("无法读取背景图片")
        input.use { source ->
            staged.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read == -1) break
                    total += read
                    require(total <= 25L * 1024 * 1024)
                    output.write(buffer, 0, read)
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(staged.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        // 暂存与目标在同一目录，校验通过后才原子替换上一张背景。
        Os.rename(staged.path, destination.path)
    } finally {
        staged.delete()
    }
}

@Composable
private fun ChapterTitle(title: String, volume: String = "", prefs: ReaderPrefs, theme: ReaderTheme) {
    if (title.isBlank()) return
    Column(Modifier.padding(top = 8.dp, bottom = 14.dp)) {
        if (volume.isNotBlank()) {
            Text(
                volume,
                color = theme.text.copy(alpha = 0.55f),
                fontSize = (prefs.fontSize * 0.72f).sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        Text(
            title,
            color = theme.text,
            fontSize = (prefs.fontSize + 3).sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = (prefs.fontSize * prefs.lineHeight).sp,
        )
    }
}

@Composable
private fun BodyText(
    text: String,
    prefs: ReaderPrefs,
    theme: ReaderTheme,
    onImageClick: (String) -> Unit = {}
) {
    val paragraphs = remember(text) {
        text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }
    val imgRegex = remember { Regex("^<!--image-->([\\s\\S]*?)<!--image-->$") }

    Column {
        paragraphs.forEach { p ->
            val match = imgRegex.find(p)
            if (match != null) {
                val imgUrl = match.groupValues[1].trim()
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(8.dp),
                        colors = CardDefaults.cardColors(containerColor = theme.bar.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onImageClick(imgUrl) }
                    ) {
                        val ref = when {
                            imgUrl.contains("wenku8", ignoreCase = true) || imgUrl.contains("777743", ignoreCase = true) -> "https://www.wenku8.cc/"
                            imgUrl.contains("sfacg", ignoreCase = true) -> "https://m.sfacg.com/"
                            imgUrl.contains("esjzone", ignoreCase = true) -> "https://www.esjzone.cc/"
                            imgUrl.contains("faloo", ignoreCase = true) -> "https://wap.faloo.com/"
                            else -> ""
                        }
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(imgUrl)
                                .addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36")
                                .apply {
                                    if (ref.isNotBlank()) addHeader("Referer", ref)
                                }
                                .crossfade(true)
                                .build(),
                            contentDescription = "插图",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 560.dp)
                        )
                    }
                }
            } else {
                Text(
                    text = if (prefs.indent) "　　$p" else p,
                    color = theme.text,
                    fontSize = prefs.fontSize.sp,
                    lineHeight = (prefs.fontSize * prefs.lineHeight).sp,
                    modifier = Modifier.padding(bottom = (prefs.fontSize * 0.45f).dp),
                )
            }
        }
    }
}

@Composable
private fun ImageViewerDialog(
    imageUrl: String,
    onDismiss: () -> Unit
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, offsetChange, _ ->
        scale = (scale * zoomChange).coerceIn(0.8f, 5f)
        offset += offsetChange
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.94f))
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1.2f) 1f else 2.5f
                            offset = Offset.Zero
                        },
                        onTap = { onDismiss() }
                    )
                }
        ) {
            val ref = when {
                imageUrl.contains("wenku8", ignoreCase = true) || imageUrl.contains("777743", ignoreCase = true) -> "https://www.wenku8.cc/"
                imageUrl.contains("sfacg", ignoreCase = true) -> "https://m.sfacg.com/"
                imageUrl.contains("esjzone", ignoreCase = true) -> "https://www.esjzone.cc/"
                imageUrl.contains("faloo", ignoreCase = true) -> "https://wap.faloo.com/"
                else -> ""
            }
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(imageUrl)
                    .addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36")
                    .apply {
                        if (ref.isNotBlank()) addHeader("Referer", ref)
                    }
                    .crossfade(true)
                    .build(),
                contentDescription = "全屏插图",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    )
                    .transformable(state = transformState)
            )

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = androidx.compose.ui.graphics.Color.White,
                )
            }
        }
    }
}

@Composable
private fun FootNav(index: Int, total: Int, theme: ReaderTheme, onPrev: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (index >= total - 1) "—— 全书完 ——" else "—— 第 ${index + 1} / $total 章 ——",
            color = theme.text.copy(alpha = 0.45f),
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun BarAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    theme: ReaderTheme,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Icon(
            icon, label,
            tint = theme.text.copy(alpha = if (enabled) 0.9f else 0.3f),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 10.sp, color = theme.text.copy(alpha = if (enabled) 0.7f else 0.3f))
    }
}

@Composable
private fun statusBarHeight(): androidx.compose.ui.unit.Dp {
    val cfg = LocalConfiguration.current
    return WindowInsets.statusBars.getTop(LocalDensity.current).dp
}
