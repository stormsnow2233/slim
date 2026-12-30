package com.storm.shijuan.ui.reader

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.storm.shijuan.data.core.ChineseConverter
import com.storm.shijuan.data.model.*
import com.storm.shijuan.data.network.Offline
import com.storm.shijuan.data.notes.*
import com.storm.shijuan.data.source.novel.*
import com.storm.shijuan.data.storage.ReaderFontManager
import com.storm.shijuan.data.storage.ReadingStatsStore
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.data.sync.CloudSyncManager
import com.storm.shijuan.data.sync.ObsidianVaultSync
import com.storm.shijuan.data.sync.RemoteBookProgressHint
import com.storm.shijuan.data.tts.TtsPlayer
import com.storm.shijuan.ui.components.*
import com.storm.shijuan.ui.notes.HighlightQuickPopover
import com.storm.shijuan.ui.notes.NoteEditorSheet
import com.storm.shijuan.ui.notes.QuoteCardSheet
import com.storm.shijuan.ui.sources.CloudflareVerifyDialog
import com.storm.shijuan.ui.theme.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import kotlin.math.roundToInt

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
    var showChapterComments by remember { mutableStateOf(false) }
    var tocSheetTab by remember { mutableIntStateOf(0) } // 0 = 目录, 1 = 本书笔记
    var showQuoteCard by remember { mutableStateOf(false) }
    var quoteCardInitialText by remember { mutableStateOf<String?>(null) }
    var quoteCardInitialAnnotation by remember { mutableStateOf<String?>(null) }
    var activeSelection by remember { mutableStateOf<ActiveReaderSelection?>(null) }
    var inspectedNote by remember { mutableStateOf<BookNoteEntry?>(null) }
    var noteEditorTarget by remember { mutableStateOf<ReaderNoteEditorTarget?>(null) }
    val bookNotes = remember(currentBook.url, store.notesTick) {
        store.notesStore.notesForBook(currentBook.url)
    }
    val chapterNotes = remember(bookNotes, index) {
        bookNotes.filter { it.chapterIndex == index }
    }
    val chapterHighlights = remember(chapterNotes) {
        chapterNotes.map { it.quote }
    }
    // 源站这本看不了时（章节页出错/收费），一键搜同名书换源
    var altLoading by remember { mutableStateOf(false) }
    var altBooks by remember { mutableStateOf<List<Book>>(emptyList()) }
    var prefs by remember { mutableStateOf(store.readerPrefs()) }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    var verifyTarget by remember { mutableStateOf<Source?>(null) }
    var remoteProgressPrompt by remember { mutableStateOf<RemoteBookProgressHint?>(null) }

    // 章内分页状态
    var pageCount by remember { mutableIntStateOf(0) }
    var pagerState by remember { mutableStateOf<ReaderPagerHandle?>(null) }
    var pageContents by remember(currentBook.url, index) { mutableStateOf<List<String>>(emptyList()) }
    var currentPage by remember { mutableIntStateOf(targetPageForChapter) }
    var sliderPage by remember { mutableStateOf<Int?>(null) }
    var lastSave by remember { mutableLongStateOf(0L) }
    var restoredScrollKey by remember { mutableStateOf<String?>(null) }
    var pendingScrollRatio by remember { mutableStateOf<Float?>(null) }
    var pendingPageRatio by remember { mutableStateOf<Float?>(null) }
    var ttsAutoContinue by remember { mutableStateOf(false) }

    val einkMode = LocalEinkMode.current
    val einkDark = LocalEinkDark.current
    val theme = if (einkMode) {
        if (einkDark) EinkDarkReaderTheme else EinkReaderTheme
    } else {
        ReaderThemes.getOrElse(prefs.themeIndex) { ReaderThemes[0] }
    }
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

    var fontOptions by remember(ctx) { mutableStateOf(ReaderFontManager.listOptions(ctx)) }
    var importingFont by remember { mutableStateOf(false) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !importingFont) {
            importingFont = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { ReaderFontManager.importFont(ctx, uri) }
                }
                importingFont = false
                result.onSuccess { added ->
                    fontOptions = ReaderFontManager.listOptions(ctx)
                    prefs = prefs.copy(fontId = added.id)
                    store.saveReaderPrefs(prefs)
                    Toast.makeText(ctx, "已导入字体「${added.displayName}」", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: "无法导入该字体文件", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun persistProgress() {
        val p = when {
            prefs.isPaged -> if (pageCount > 0) (currentPage + 1).toFloat() / pageCount else 0f
            scrollState.maxValue > 0 -> scrollState.value.toFloat() / scrollState.maxValue
            else -> 0f
        }
        if (!prefs.isPaged && !loading && scrollState.maxValue > 0) {
            store.saveBookScroll(currentBook.url, index, scrollState.value)
        }
        store.saveBookPage(currentBook.url, index, currentPage)
        onProgress(index, currentChapters.getOrNull(index)?.name.orEmpty(), p, currentPage, currentChapters.size)
    }

    // 先保存离开的正文页，切章滑动所用的占位页不进入阅读进度。
    fun switchChapter(newIndex: Int, newPage: Int? = null) {
        if (newIndex !in currentChapters.indices || newIndex == index) return
        persistProgress()
        val resolvedPage = newPage ?: store.loadBookPage(currentBook.url, newIndex)
        loading = true
        content = null
        pagerState = null
        pageCount = 0
        sliderPage = null
        lastSave = 0L
        restoredScrollKey = null
        targetPageForChapter = resolvedPage
        currentPage = resolvedPage
        index = newIndex
    }

    fun resolveRemoteChapterIndex(hint: RemoteBookProgressHint): Int {
        if (currentChapters.isEmpty()) return 0
        val clamped = hint.chapterIndex.coerceIn(0, currentChapters.lastIndex)
        val chName = hint.chapterName.trim()
        if (chName.isNotBlank() && currentChapters[clamped].name != chName) {
            return NovelAliasHelper.matchChapterIndex(chName, clamped, currentChapters)
                .coerceIn(0, currentChapters.lastIndex)
        }
        return clamped
    }

    suspend fun jumpToRemoteProgress(hint: RemoteBookProgressHint, showToast: Boolean) {
        withContext(Dispatchers.IO) {
            CloudSyncManager.applyRemoteBookProgress(store, hint)
        }
        val targetIdx = resolveRemoteChapterIndex(hint)
        val targetPage = hint.pageIndex.coerceAtLeast(0)
        if (targetIdx != index) {
            loading = true
            content = null
            pagerState = null
            pageCount = 0
            sliderPage = null
            lastSave = 0L
            restoredScrollKey = null
            targetPageForChapter = targetPage
            currentPage = targetPage
            index = targetIdx
        } else {
            targetPageForChapter = targetPage
            currentPage = targetPage
            store.saveBookPage(currentBook.url, index, targetPage)
            if (prefs.isPaged && pageCount > 0) {
                runCatching { pagerState?.scrollToPage(targetPage.coerceIn(0, pageCount - 1)) }
            }
        }
        val chTitle = currentChapters.getOrNull(targetIdx)?.name?.ifBlank { null }
            ?: hint.chapterName.ifBlank { "第 ${targetIdx + 1} 章" }
        if (showToast) {
            Toast.makeText(ctx, "已同步至「$chTitle」", Toast.LENGTH_SHORT).show()
        }
    }

    // 打开书籍时检查云端是否有更新阅读进度（参考静读天下专业版开书同步逻辑）
    LaunchedEffect(currentBook.url) {
        val hint = withContext(Dispatchers.IO) {
            CloudSyncManager.checkBookRemoteProgress(ctx, store, currentBook, index, currentPage)
        } ?: return@LaunchedEffect
        val resolvedIdx = resolveRemoteChapterIndex(hint)
        if (resolvedIdx == index && hint.pageIndex == currentPage) return@LaunchedEffect
        val cfg = store.cloudSyncConfig()
        if (cfg.promptBeforeJump) {
            remoteProgressPrompt = hint
        } else {
            jumpToRemoteProgress(hint, showToast = true)
        }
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
        restoredScrollKey = null
        scrollState.scrollTo(0)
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

                val chapErr = chapOutcome?.exceptionOrNull()
                if (isOk) {
                    content = loadedContent
                    store.saveContent(ch.url, text, currentBook.sourceId)
                    loading = false
                } else {
                    // 正文加载超时（30s）、内容失效、或 QQ 阅读订阅/字体加密章，尝试自动换源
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
                            val switchReason = when ((chapErr as? com.storm.shijuan.data.source.SourcePaywallException)?.kind) {
                                com.storm.shijuan.data.source.SourcePaywallException.Kind.SUBSCRIPTION -> "本章需订阅"
                                com.storm.shijuan.data.source.SourcePaywallException.Kind.FONT_ENCRYPTED -> "本章启用字体加密"
                                null -> "正文加载超时"
                            }
                            withContext(Dispatchers.Main) {
                                Toast.makeText(ctx, "${switchReason}，已自动换源至「${alt.sourceName}」", Toast.LENGTH_SHORT).show()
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
                        else chapErr?.message ?: "加载失败"
                        loading = false
                    }
                }
            }

            // 提前把下一章拉回来，翻到下一章基本不用等（跳过已知 VIP 锁章避免无效请求）
            val next = currentChapters.getOrNull(index + 1)
            val currentSrc = Sources.byId(currentBook.sourceId)
            if (currentSrc != null && next != null && !next.isVip) {
                BookRepo.prefetchChapter(currentSrc, next, store)
                if (!einkMode) {
                    currentChapters.getOrNull(index + 2)
                        ?.takeIf { !it.isVip }
                        ?.let { BookRepo.prefetchChapter(currentSrc, it, store) }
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

    // 阅读时长与字数统计（用于桌面小组件与应用内统计）
    ReadingSessionTimeTracker(
        bookId = currentBook.url,
        bookTitle = currentBook.name,
        isComic = false,
    )
    val countedPages = remember { HashSet<String>() }
    val scrollMaxRatios = remember { HashMap<String, Float>() }

    LaunchedEffect(currentBook.url, index, currentPage, pageContents, prefs.isPaged, loading) {
        if (prefs.isPaged && !loading && currentPage in pageContents.indices) {
            val pageKey = "${currentBook.url}|$index|$currentPage"
            if (countedPages.add(pageKey)) {
                val chars = ReadingStatsStore.countEffectiveChars(pageContents[currentPage])
                if (chars > 0) {
                    withContext(Dispatchers.IO) {
                        ReadingStatsStore.recordNovelWords(
                            context = ctx,
                            deltaWords = chars.toLong(),
                            bookId = currentBook.url,
                            bookTitle = currentBook.name,
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(currentBook.url, index, content?.text, prefs.isPaged, loading, scrollState.maxValue) {
        if (!prefs.isPaged && !loading && scrollState.maxValue == 0) {
            val text = content?.text.orEmpty()
            if (text.isNotBlank() && countedPages.add("${currentBook.url}|$index|short")) {
                val chars = ReadingStatsStore.countEffectiveChars(text)
                if (chars > 0) {
                    withContext(Dispatchers.IO) {
                        ReadingStatsStore.recordNovelWords(
                            context = ctx,
                            deltaWords = chars.toLong(),
                            bookId = currentBook.url,
                            bookTitle = currentBook.name,
                        )
                    }
                }
            }
        }
    }

    // 滚动模式：使用 snapshotFlow 监听 scrollState.value，debounce(500ms) 只在停下时写盘，IO 抛到 Dispatchers.IO
    LaunchedEffect(currentBook.url, index, prefs.pageMode, loading) {
        if (!prefs.isPaged && !loading) {
            val bookUrl = currentBook.url
            val bookName = currentBook.name
            val chapterIndex = index
            snapshotFlow { scrollState.value }
                .debounce(500L)
                .distinctUntilChanged()
                .collect { scrollVal ->
                    val max = scrollState.maxValue
                    if (max > 0) {
                        val ratio = (scrollVal.toFloat() / max).coerceIn(0f, 1f)
                        val chKey = "$bookUrl|$chapterIndex"
                        val prevMax = scrollMaxRatios[chKey] ?: 0f
                        if (ratio > prevMax + 0.01f) {
                            scrollMaxRatios[chKey] = ratio
                            val totalChars = ReadingStatsStore.countEffectiveChars(content?.text.orEmpty())
                            val deltaWords = ((ratio - prevMax) * totalChars).toLong()
                            if (deltaWords > 0L) {
                                withContext(Dispatchers.IO) {
                                    ReadingStatsStore.recordNovelWords(
                                        context = ctx,
                                        deltaWords = deltaWords,
                                        bookId = bookUrl,
                                        bookTitle = bookName,
                                    )
                                }
                            }
                        }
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
        if (prefs.isPaged && !loading && pagerState != null && currentPage in 0 until pageCount) {
            store.saveBookPage(currentBook.url, index, currentPage)
            saveProgress((currentPage + 1).toFloat() / pageCount, currentPage)
        }
    }

    // 滚动模式恢复保存的滚动高度（切换翻页方式时按比例换算）
    LaunchedEffect(scrollState.maxValue, index, currentBook.url, loading, prefs.pageMode) {
        if (!prefs.isPaged && !loading && scrollState.maxValue > 0) {
            val key = "${currentBook.url}|$index"
            val pending = pendingScrollRatio
            if (pending != null) {
                pendingScrollRatio = null
                restoredScrollKey = key
                val targetY = (pending * scrollState.maxValue).toInt().coerceIn(0, scrollState.maxValue)
                scrollState.scrollTo(targetY)
                withContext(Dispatchers.IO) {
                    store.saveBookScroll(currentBook.url, index, targetY)
                }
            } else if (restoredScrollKey != key) {
                restoredScrollKey = key
                val savedScroll = store.loadBookScroll(currentBook.url, index)
                if (savedScroll > 0) {
                    scrollState.scrollTo(savedScroll.coerceIn(0, scrollState.maxValue))
                }
            }
        }
    }

    fun startTtsForCurrentChapter() {
        val rawText = content?.text.orEmpty()
        if (rawText.isBlank()) return
        val ch = currentChapters.getOrNull(index)
        val key = "${currentBook.url}|${ch?.url ?: index}"
        val paras = Rules.htmlToParagraphs(rawText).lines().filter { it.isNotBlank() }
        TtsPlayer.startChapter(
            context = ctx,
            chapterKey = key,
            paragraphs = paras,
            store = store,
            bookTitle = currentBook.name,
            chapterTitle = ch?.name.orEmpty(),
        ) {
            if (index < currentChapters.lastIndex) {
                ttsAutoContinue = true
                switchChapter(index + 1)
            } else {
                TtsPlayer.stop()
            }
        }
    }

    LaunchedEffect(loading, content, index) {
        if (ttsAutoContinue && !loading && content != null) {
            ttsAutoContinue = false
            startTtsForCurrentChapter()
        }
    }

    // 听书自动翻页 / 自动跟随滚动：读到哪里翻到哪里
    LaunchedEffect(
        TtsPlayer.isActive,
        TtsPlayer.isPlaying,
        TtsPlayer.currentIndex,
        TtsPlayer.currentText,
        pageContents,
        scrollState.maxValue,
        prefs.pageMode,
    ) {
        if (!TtsPlayer.isActive || !TtsPlayer.isPlaying || TtsPlayer.totalCount <= 0) return@LaunchedEffect
        val segText = TtsPlayer.currentText.trim()
        if (prefs.isPaged) {
            val pager = pagerState ?: return@LaunchedEffect
            if (pageContents.isEmpty()) return@LaunchedEffect
            val snippet = segText.take(14).trim()
            val approx = (TtsPlayer.currentIndex.toFloat() / TtsPlayer.totalCount * pageContents.size)
                .toInt().coerceIn(0, pageContents.lastIndex)
            val matchedPage = if (snippet.length >= 2) {
                // 优先找包含当前句片段、且离当前进度最近的那一页
                val matches = pageContents.indices.filter { pageContents[it].contains(snippet) }
                matches.minByOrNull { kotlin.math.abs(it - approx) } ?: approx
            } else {
                approx
            }
            if (matchedPage != currentPage && matchedPage in 0 until pageContents.size) {
                currentPage = matchedPage
                targetPageForChapter = matchedPage
                runCatching { pager.animateScrollToPage(matchedPage) }
            }
        } else if (scrollState.maxValue > 0) {
            val ratio = (TtsPlayer.currentIndex.toFloat() / TtsPlayer.totalCount.coerceAtLeast(1)).coerceIn(0f, 1f)
            val targetY = (ratio * scrollState.maxValue).toInt().coerceIn(0, scrollState.maxValue)
            if (kotlin.math.abs(targetY - scrollState.value) > 80) {
                runCatching { scrollState.animateScrollTo(targetY) }
            }
        }
    }

    val saveOnExit = rememberUpdatedState(::persistProgress)
    DisposableEffect(Unit) {
        onDispose {
            saveOnExit.value()
            TtsPlayer.stop()
            CloudSyncManager.autoSyncOnPause(ctx, store, forceAfterReader = true)
        }
    }

    var ttsSheetMode by remember { mutableIntStateOf(0) } // 0=迷你条 1=全屏封面 2=全屏歌词正文
    LaunchedEffect(TtsPlayer.isActive) {
        if (!TtsPlayer.isActive) ttsSheetMode = 0
    }

    LaunchedEffect(index, currentPage) {
        activeSelection = null
    }
    BackHandler(enabled = activeSelection != null) {
        activeSelection = null
    }
    BackHandler(enabled = TtsPlayer.isActive && ttsSheetMode > 0) {
        ttsSheetMode = 0
    }
    BackHandler(enabled = showSettings || showToc || showChapterComments) {
        showSettings = false; showToc = false; showChapterComments = false
    }
    BackHandler(enabled = !showSettings && !showToc && !showChapterComments && showBar) { showBar = false }

    // 翻页模式下的边缘点击：先翻页，翻到头才切章（日漫模式左右方向对调）
    fun handleTap(x: Float, width: Int) {
        if (activeSelection != null) {
            activeSelection = null
            return
        }
        if (loading && (x < width * 0.30f || x > width * 0.70f)) return
        if (prefs.isPaged) {
            val isManga = prefs.pageMode == PAGE_MODE_MANGA
            val tapPrev = if (isManga) x > width * 0.70f else x < width * 0.30f
            val tapNext = if (isManga) x < width * 0.30f else x > width * 0.70f
            when {
                tapPrev -> {
                    val p = pagerState
                    if (p?.isScrollInProgress == true) return
                    if (p != null && p.settledPage > 0) {
                        scope.launch {
                            if (einkMode) p.scrollToPage(p.settledPage - 1)
                            else p.animateScrollToPage(p.settledPage - 1)
                        }
                    } else if (index > 0) switchChapter(index - 1)
                }
                tapNext -> {
                    val p = pagerState
                    if (p?.isScrollInProgress == true) return
                    if (p != null && p.settledPage < pageCount - 1) {
                        scope.launch {
                            if (einkMode) p.scrollToPage(p.settledPage + 1)
                            else p.animateScrollToPage(p.settledPage + 1)
                        }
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

    val readerBarView = androidx.compose.ui.platform.LocalView.current
    val outerBgColor = MaterialTheme.colorScheme.background
    val outerLightStatus = remember(outerBgColor) {
        ThemeColorGenerator.calculateLuminance(outerBgColor) >= 0.5f
    }
    val readerStatusSurface = if (showBar) theme.bar else theme.bg
    val readerLightStatus = ThemeColorGenerator.calculateLuminance(readerStatusSurface) > 0.55f
    if (!readerBarView.isInEditMode) {
        DisposableEffect(readerLightStatus, outerLightStatus) {
            val window = (ctx as? android.app.Activity)?.window
            val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, readerBarView) }
            controller?.isAppearanceLightStatusBars = readerLightStatus
            onDispose {
                controller?.isAppearanceLightStatusBars = outerLightStatus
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
        if (hasBackground && !einkMode) {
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
                    SlimLoadingIndicator(
                        message = "正在加载章节…",
                        tint = theme.text.copy(alpha = 0.6f),
                        textColor = theme.text.copy(alpha = 0.65f),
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
                    if (com.storm.shijuan.data.source.SourcePackBridge.shouldAutoSwitchOnError(currentBook.sourceId) && chapter != null) {
                        Button(
                            onClick = {
                                runCatching { uriHandler.openUri(chapter.url) }.onFailure {
                                    Toast.makeText(ctx, "无法打开原网页，请检查是否已安装浏览器", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) { Text("在浏览器打开本章") }
                        Spacer(Modifier.height(10.dp))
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
                    Button(
                        onClick = {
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
                        },
                    ) { Text("重试") }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { if (index < currentChapters.size - 1) switchChapter(index + 1) },
                        ) {
                            Text("下一章")
                        }
                        OutlinedButton(
                            onClick = { showToc = true },
                        ) {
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
                                    "《${b.name}》 ${Sources.byId(b.sourceId)?.name ?: b.sourceId}",
                                    fontSize = 12.sp, maxLines = 1,
                                )
                            }
                        }
                    }
                }

                prefs.isPaged -> {
                    // ── 章内左右/日漫/仿真翻页 ──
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
                        key(currentBook.url, index, prefs.fontSize, prefs.lineHeight, prefs.indent, prefs.convertSimplified, prefs.fontId, LocalGlobalFontId.current, prefs.marginH) {
                            PagedChapter(
                                bodyText = bodyText,
                                title = effectiveTitle,
                                prefs = prefs,
                                colors = theme,
                                initialPage = targetPageForChapter,
                                modifier = Modifier.fillMaxSize().padding(horizontal = prefs.marginH.dp, vertical = 4.dp),
                                hasNextChapter = index < currentChapters.lastIndex,
                                highlights = chapterHighlights,
                                chapterNotes = chapterNotes,
                                activeSelection = activeSelection,
                                onPagerReady = { p, count ->
                                    pagerState = p
                                    pageCount = count
                                    val pending = pendingPageRatio
                                    if (pending != null && count > 0) {
                                        pendingPageRatio = null
                                        val dest = (pending * (count - 1)).roundToInt().coerceIn(0, count - 1)
                                        currentPage = dest
                                        targetPageForChapter = dest
                                        scope.launch { runCatching { p.scrollToPage(dest) } }
                                    }
                                },
                                onPageChanged = { page ->
                                    currentPage = page
                                    targetPageForChapter = page
                                },
                                onNextChapter = { switchChapter(index + 1) },
                                onImageClick = { previewImageUrl = it },
                                onPagesContent = { pageContents = it },
                                onCenterTap = {
                                    when {
                                        activeSelection != null -> activeSelection = null
                                        inspectedNote != null -> inspectedNote = null
                                        else -> showBar = !showBar
                                    }
                                },
                                onTap = { x, w ->
                                    if (inspectedNote != null) {
                                        inspectedNote = null
                                    } else {
                                        handleTap(x, w)
                                    }
                                },
                                onNoteTap = { note ->
                                    showBar = false
                                    activeSelection = null
                                    inspectedNote = note
                                },
                                onTextLongPress = { pageIdx, pageText, charOffset, yFrac ->
                                    val range = ReaderTextSelection.findSentenceRange(pageText, charOffset)
                                    if (range != null) {
                                        showBar = false
                                        inspectedNote = null
                                        activeSelection = ActiveReaderSelection(
                                            sourceText = pageText,
                                            range = range,
                                            pageIndex = pageIdx,
                                            paragraphIndex = -1,
                                            anchorYFraction = yFrac,
                                        )
                                    }
                                },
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
                            .padding(horizontal = prefs.marginH.dp)
                    ) {
                        Spacer(Modifier.height(10.dp))
                        ChapterTitle(effectiveTitle, chapter?.volume.orEmpty(), prefs, theme)
                        BodyText(
                            text = effectiveText,
                            prefs = prefs,
                            theme = theme,
                            highlights = chapterHighlights,
                            chapterNotes = chapterNotes,
                            activeSelection = activeSelection,
                            onImageClick = { previewImageUrl = it },
                            onTap = { x, w ->
                                if (inspectedNote != null) {
                                    inspectedNote = null
                                } else {
                                    handleTap(x, w)
                                }
                            },
                            onNoteTap = { note ->
                                showBar = false
                                activeSelection = null
                                inspectedNote = note
                            },
                            onParagraphLongPress = { paraIdx, paraText, charOffset, yFrac ->
                                val range = ReaderTextSelection.findSentenceRange(paraText, charOffset)
                                if (range != null) {
                                    showBar = false
                                    inspectedNote = null
                                    activeSelection = ActiveReaderSelection(
                                        sourceText = paraText,
                                        range = range,
                                        pageIndex = -1,
                                        paragraphIndex = paraIdx,
                                        anchorYFraction = yFrac,
                                    )
                                }
                            },
                        )
                        Spacer(Modifier.height(24.dp))
                        FootNav(index, currentChapters.size, theme) { }
                        Spacer(Modifier.height(60.dp))
                    }
                }
            }
        }

        // ── 看板娘「SLIM酱」低频阅读小提示（护眼提醒 / 深夜关怀 / 章节里程碑，自动 4.5s 淡出，不遮挡正文） ──
        val mascotEnabled = LocalMascotEnabled.current
        if (mascotEnabled) {
            var mascotTipText by remember { mutableStateOf("") }
            var mascotTipVisible by remember { mutableStateOf(false) }
            var tipSeq by remember { mutableIntStateOf(0) }
            var chaptersTurned by remember(currentBook.url) { mutableIntStateOf(-1) }

            LaunchedEffect(tipSeq) {
                if (tipSeq > 0 && mascotTipVisible) {
                    delay(4500L)
                    mascotTipVisible = false
                }
            }
            LaunchedEffect(showBar) {
                if (showBar && mascotTipVisible) mascotTipVisible = false
            }
            // 每翻 5 章触发一次轻盈鼓励或实用技巧
            LaunchedEffect(index) {
                chaptersTurned++
                if (chaptersTurned > 0 && chaptersTurned % 5 == 0 && !showBar) {
                    val tip = if (chaptersTurned % 10 == 5) {
                        SlimMascotTips.chapterMilestoneTip(chaptersTurned)
                    } else {
                        SlimMascotTips.readingDiscoveryTips[
                            (chaptersTurned / 5) % SlimMascotTips.readingDiscoveryTips.size
                        ]
                    }
                    mascotTipText = tip
                    mascotTipVisible = true
                    tipSeq++
                }
            }
            // 深夜提醒（仅会话一次）与每 25 分钟护眼提醒
            LaunchedEffect(currentBook.url) {
                val cal = java.util.Calendar.getInstance()
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val minute = cal.get(java.util.Calendar.MINUTE)
                val isLateNight = (hour == 23 && minute >= 30) || hour in 0..4
                if (isLateNight) {
                    delay(20_000L)
                    if (!showBar && !loading && error.isBlank()) {
                        mascotTipText = SlimMascotTips.lateNightTip()
                        mascotTipVisible = true
                        tipSeq++
                    }
                }
                var elapsedMin = 0
                while (true) {
                    delay(25L * 60_000L)
                    elapsedMin += 25
                    if (!showBar && !loading && error.isBlank()) {
                        mascotTipText = SlimMascotTips.eyeCareTip(elapsedMin)
                        mascotTipVisible = true
                        tipSeq++
                    }
                }
            }

            SlimReaderTipOverlay(
                visible = mascotTipVisible && !showBar && !loading && error.isBlank(),
                text = mascotTipText,
                onDismiss = { mascotTipVisible = false },
                containerColor = theme.bar.copy(alpha = 0.96f),
                contentColor = theme.text,
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 26.dp),
            )
        }

        // ── 顶部栏 ──
        AnimatedVisibility(
            visible = showBar,
            enter = if (einkMode) androidx.compose.animation.EnterTransition.None else fadeIn() + slideInVertically { -it },
            exit = if (einkMode) androidx.compose.animation.ExitTransition.None else fadeOut() + slideOutVertically { -it },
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
                    Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, "目录", tint = theme.text)
                }
            }
        }

        // ── 底部栏 ──
        AnimatedVisibility(
            visible = showBar,
            enter = if (einkMode) androidx.compose.animation.EnterTransition.None else fadeIn() + slideInVertically { it },
            exit = if (einkMode) androidx.compose.animation.ExitTransition.None else fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(theme.bar)
                    .navigationBarsPadding()
                    .padding(vertical = 4.dp),
            ) {
                if (prefs.isPaged && pageCount > 1) {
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
                            vibrateOnSteps = true,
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
                    BarAction("目录", Icons.AutoMirrored.Rounded.FormatListBulleted, theme, true) { showToc = true }
                    BarAction("听书", Icons.Rounded.Headphones, theme, !loading && content != null) {
                        showBar = false
                        startTtsForCurrentChapter()
                    }
                    if (CommentRepo.supportsChapterComments(currentBook.sourceId) && chapter != null) {
                        BarAction("评论", Icons.Rounded.ChatBubbleOutline, theme, true) {
                            showBar = false
                            showChapterComments = true
                        }
                    }
                    BarAction("设置", Icons.Rounded.TextFields, theme, true) { showSettings = true }
                    BarAction("下一章", Icons.AutoMirrored.Rounded.KeyboardArrowRight, theme, index < currentChapters.size - 1) {
                        switchChapter(index + 1)
                    }
                }
            }
        }
    }

    ReaderTtsPlayerOverlay(
        store = store,
        currentBook = currentBook,
        chapterTitle = currentChapters.getOrNull(index)?.name.orEmpty(),
        theme = theme,
        einkMode = einkMode,
        showBar = showBar,
        ttsSheetMode = ttsSheetMode,
        onTtsSheetModeChange = { ttsSheetMode = it },
        onStopTts = { ttsAutoContinue = false; TtsPlayer.stop() },
    )

    // ── 设置面板 ──
    if (showSettings) {
        val isPrismSheet = LocalAppThemeStyle.current == AppThemeStyle.Prism
        val settingsSheetContent: @Composable ColumnScope.() -> Unit = {
            Column(
                Modifier
                    .verticalScroll(
                        rememberScrollState(),
                        enabled = LocalFlClashSheetScrollEnabled.current,
                    )
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 30.dp)
            ) {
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

                Spacer(Modifier.height(8.dp))
                Text("左右边距 ${prefs.marginH.roundToInt()} dp", style = MaterialTheme.typography.bodyMedium)
                AdaptiveSlider(
                    value = prefs.marginH,
                    onValueChange = { prefs = prefs.copy(marginH = it); store.saveReaderPrefs(prefs) },
                    valueRange = 4f..32f, steps = 13,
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

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "阅读字体",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !importingFont,
                        onClick = { fontPicker.launch(arrayOf("*/*")) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text(if (importingFont) "正在导入…" else "导入字体 (.ttf/.otf)", fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    fontOptions.forEach { opt ->
                        val selected = prefs.fontId == opt.id
                        val previewFamily = remember(opt.id) {
                            ReaderFontManager.resolveComposeFontFamily(ctx, opt.id)
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = BorderStroke(
                                width = if (selected) 1.2.dp else 0.8.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                                },
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    if (prefs.fontId != opt.id) {
                                        prefs = prefs.copy(fontId = opt.id)
                                        store.saveReaderPrefs(prefs)
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    start = 12.dp,
                                    end = if (opt.isCustom) 6.dp else 12.dp,
                                    top = 8.dp,
                                    bottom = 8.dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = opt.displayName,
                                    fontFamily = previewFamily,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                )
                                if (opt.isCustom) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                if (ReaderFontManager.deleteCustomFont(ctx, opt.id)) {
                                                    fontOptions = ReaderFontManager.listOptions(ctx)
                                                    if (prefs.fontId == opt.id) {
                                                        prefs = prefs.copy(fontId = ReaderFontManager.FONT_DEFAULT)
                                                        store.saveReaderPrefs(prefs)
                                                    }
                                                    Toast.makeText(ctx, "已删除字体「${opt.displayName}」", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "删除字体",
                                            modifier = Modifier.size(13.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))
                Text("翻页方式", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                PageTurnModeGrid(
                    items = listOf(
                        PAGE_MODE_SCROLL to "上下滚动",
                        PAGE_MODE_SLIDE to "左右翻页",
                        PAGE_MODE_MANGA to "日漫翻书",
                        PAGE_MODE_CURL to "仿真翻书",
                    ),
                    selectedItem = prefs.pageMode,
                    onSelect = { newMode ->
                        val oldMode = prefs.pageMode
                        if (oldMode != newMode) {
                            val wasPaged = oldMode != PAGE_MODE_SCROLL
                            val willBePaged = newMode != PAGE_MODE_SCROLL
                            when {
                                wasPaged && !willBePaged -> {
                                    val ratio = if (pageCount > 1) currentPage.toFloat() / (pageCount - 1) else 0f
                                    pendingScrollRatio = ratio.coerceIn(0f, 1f)
                                    pendingPageRatio = null
                                    pagerState = null
                                    pageCount = 0
                                    sliderPage = null
                                }
                                !wasPaged && willBePaged -> {
                                    val ratio = if (scrollState.maxValue > 0) scrollState.value.toFloat() / scrollState.maxValue else 0f
                                    pendingPageRatio = ratio.coerceIn(0f, 1f)
                                    pendingScrollRatio = null
                                    pagerState = null
                                    pageCount = 0
                                    sliderPage = null
                                }
                                wasPaged && willBePaged -> {
                                    targetPageForChapter = currentPage
                                    pendingScrollRatio = null
                                    pendingPageRatio = null
                                }
                            }
                            prefs = prefs.copy(pageMode = newMode)
                            store.saveReaderPrefs(prefs)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    when (prefs.pageMode) {
                        PAGE_MODE_SCROLL -> "上下滑动阅读，轻点左右两侧切章"
                        PAGE_MODE_MANGA -> "日漫模式：从右向左翻页（左滑回看、右滑翻页），轻点左侧进下一页"
                        PAGE_MODE_CURL -> "仿真翻书：3D 卷页动画，翻到本章最后一页继续滑才进下一章"
                        else -> "左右滑动在章内翻页，翻到本章最后一页继续滑才进下一章"
                    },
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
        if (isPrismSheet) {
            FlClashModalBottomSheet(
                onDismissRequest = { showSettings = false },
                contentScroll = false,
                content = settingsSheetContent,
            )
        } else {
            AdaptiveModalBottomSheet(onDismissRequest = { showSettings = false }) {
                settingsSheetContent()
            }
        }
    }

    // ── 目录 & 本书笔记 ──
    if (showToc) {
        val isPrismSheet = LocalAppThemeStyle.current == AppThemeStyle.Prism
        val tocSheetContent: @Composable ColumnScope.() -> Unit = {
            var noteSearchKw by remember { mutableStateOf("") }
            var noteOnlyAnno by remember { mutableStateOf(false) }
            var noteSelectedChar by remember { mutableStateOf<String?>(null) }
            var noteSelectedTag by remember { mutableStateOf<String?>(null) }
            val bookChars = remember(bookNotes) { bookNotes.flatMap { it.characterNames }.distinct() }
            val bookGenTags = remember(bookNotes) { bookNotes.flatMap { it.generalTags }.distinct() }
            val filteredBookNotes = remember(bookNotes, noteSearchKw, noteOnlyAnno, noteSelectedChar, noteSelectedTag) {
                NoteQueryEngine.filter(
                    entries = bookNotes,
                    query = NoteSearchQuery(
                        keyword = noteSearchKw,
                        character = noteSelectedChar,
                        tag = noteSelectedTag,
                        onlyWithAnnotation = noteOnlyAnno,
                    ),
                )
            }
            val currentExportMeta = remember(currentBook) {
                BookExportMeta(
                    bookUrl = currentBook.url,
                    title = currentBook.name,
                    author = currentBook.author,
                    sourceName = currentBook.sourceName.ifBlank { Sources.byId(currentBook.sourceId)?.name.orEmpty() },
                    cover = currentBook.cover,
                )
            }

            Column(
                Modifier
                    .fillMaxHeight(if (isPrismSheet) 1f else 0.86f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                ) {
                    MiuixSegmentedPicker(
                        items = listOf(
                            0 to "目录 (${currentChapters.size})",
                            1 to "本书笔记 (${bookNotes.size})",
                        ),
                        selectedItem = tocSheetTab,
                        onSelect = { tocSheetTab = it },
                    )
                }

                if (tocSheetTab == 0) {
                    LaunchedEffect(tocSheetTab) {
                        runCatching { tocState.scrollToItem(index) }
                    }
                    LazyColumn(
                        state = tocState,
                        userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                        modifier = Modifier.weight(1f),
                    ) {
                        items(currentChapters, key = { it.url + it.index }) { ch ->
                            val chNoteCount = remember(bookNotes, ch.index) {
                                bookNotes.count { it.chapterIndex == ch.index }
                            }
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
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        ch.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (ch.index == index) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onBackground,
                                        fontWeight = if (ch.index == index) FontWeight.Medium else FontWeight.Normal,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (chNoteCount > 0) {
                                        Spacer(Modifier.width(6.dp))
                                        TinyTag("${chNoteCount}笔记", MaterialTheme.colorScheme.primary)
                                    }
                                    if (ch.isVip) {
                                        Spacer(Modifier.width(6.dp))
                                        TinyTag("VIP", Color(0xFFD97706))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // ── 本书笔记 Tab ──
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = noteSearchKw,
                            onValueChange = { noteSearchKw = it },
                            placeholder = { Text("搜原文 / 批注 / 人物 / 章节", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) },
                            trailingIcon = if (noteSearchKw.isNotBlank()) {
                                {
                                    IconButton(onClick = { noteSearchKw = "" }) {
                                        Icon(Icons.Rounded.Close, "清空", Modifier.size(16.dp))
                                    }
                                }
                            } else null,
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // 筛选与导出快捷栏
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = noteOnlyAnno,
                            onClick = { noteOnlyAnno = !noteOnlyAnno },
                            label = { Text("仅看批注", fontSize = 11.5.sp) },
                        )
                        bookChars.forEach { chName ->
                            val sel = noteSelectedChar == chName
                            FilterChip(
                                selected = sel,
                                onClick = { noteSelectedChar = if (sel) null else chName },
                                label = { Text("人物/$chName", fontSize = 11.5.sp) },
                            )
                        }
                        bookGenTags.forEach { tag ->
                            val sel = noteSelectedTag == tag
                            FilterChip(
                                selected = sel,
                                onClick = { noteSelectedTag = if (sel) null else tag },
                                label = { Text("#$tag", fontSize = 11.5.sp) },
                            )
                        }
                    }

                    // 本书一键导出 MD / HTML / 同步 Obsidian
                    if (bookNotes.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val md = NotesExporter.renderBookMarkdown(currentExportMeta, bookNotes)
                                    val fileName = NotesExporter.sanitizeBookFileName(currentBook.name, currentBook.author, "md")
                                    NotesExporter.shareBytes(ctx, fileName, "text/markdown", md.toByteArray(Charsets.UTF_8))
                                        .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("导出 MD", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    val html = NotesExporter.renderBookHtml(currentExportMeta, bookNotes)
                                    val fileName = NotesExporter.sanitizeBookFileName(currentBook.name, currentBook.author, "html")
                                    NotesExporter.shareBytes(ctx, fileName, "text/html", html.toByteArray(Charsets.UTF_8))
                                        .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("导出 HTML", fontSize = 12.sp)
                            }
                            if (store.obsidianConfig().isConfigured) {
                                FilledTonalButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            val res = ObsidianVaultSync.syncBook(ctx, store, currentBook.url)
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(
                                                    ctx,
                                                    res.getOrElse { "同步失败：${it.message}" },
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("同步 OB", fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (filteredBookNotes.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (bookNotes.isEmpty()) "长按阅读正文即可划线、写批注与打标签" else "没有匹配的笔记",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    } else {
                        LazyColumn(
                            userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            items(filteredBookNotes, key = { it.id }) { note ->
                                val isEinkCard = LocalEinkMode.current
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isEinkCard) MaterialTheme.colorScheme.surface
                                    else MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(
                                        width = if (isEinkCard) 1.dp else 0.7.dp,
                                        color = if (isEinkCard) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showToc = false
                                            if (note.chapterIndex != index && note.chapterIndex in currentChapters.indices) {
                                                switchChapter(note.chapterIndex, store.loadBookPage(currentBook.url, note.chapterIndex))
                                            }
                                        },
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isEinkCard) MaterialTheme.colorScheme.onSurface
                                                        else Color(note.color.accentArgb)
                                                    )
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = note.chapterTitle.ifBlank {
                                                    currentChapters.getOrNull(note.chapterIndex)?.name
                                                        ?: "第 ${note.chapterIndex + 1} 章"
                                                },
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            IconButton(
                                                onClick = {
                                                    showToc = false
                                                    noteEditorTarget = ReaderNoteEditorTarget(
                                                        quote = note.quote,
                                                        existingNote = note,
                                                        paraOffset = note.paraOffset,
                                                        charOffset = note.charOffset,
                                                        initialColor = note.color,
                                                    )
                                                },
                                                modifier = Modifier.size(26.dp),
                                            ) {
                                                Icon(Icons.Rounded.Edit, "编辑批注", Modifier.size(15.dp))
                                            }
                                        }
                                        Text(
                                            text = note.quote,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (note.hasAnnotation) {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                            ) {
                                                Text(
                                                    text = note.annotation,
                                                    fontSize = 13.sp,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 4,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                                )
                                            }
                                        }
                                        if (note.tags.isNotEmpty()) {
                                            Row(
                                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                note.characterNames.forEach { ch ->
                                                    TinyTag("人物/$ch", MaterialTheme.colorScheme.primary)
                                                }
                                                note.generalTags.forEach { t ->
                                                    TinyTag("#$t", MaterialTheme.colorScheme.secondary)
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

    // ── 本章评论 ──
    val commentsChapter = chapter
    if (showChapterComments && commentsChapter != null && CommentRepo.supportsChapterComments(currentBook.sourceId)) {
        ChapterCommentsBottomSheet(
            book = currentBook,
            chapter = commentsChapter,
            store = store,
            onDismiss = { showChapterComments = false },
        )
    }

    // ── 长按正文悬浮文本选择菜单（复制 / 划线 / 批注 / 5 色 / 书摘卡片） ──
    val currentSel = activeSelection
    val selText = currentSel?.selectedText.orEmpty()
    val selMatchedNote = remember(selText, chapterNotes) {
        ReaderTextSelection.findMatchingNote(selText, chapterNotes)
    }
    val isSelHighlighted = selMatchedNote != null
    val canExpandPrev = remember(currentSel) {
        currentSel != null && ReaderTextSelection.expandPrevSentence(currentSel.sourceText, currentSel.range) != currentSel.range
    }
    val canExpandNext = remember(currentSel) {
        currentSel != null && ReaderTextSelection.expandNextSentence(currentSel.sourceText, currentSel.range) != currentSel.range
    }

    fun currentChapterTitle(): String =
        content?.title?.ifBlank { null } ?: chapter?.name?.ifBlank { null } ?: "第 ${index + 1} 章"

    fun upsertSelectionHighlight(color: NoteHighlightColor) {
        if (selText.isBlank()) return
        val existing = selMatchedNote
        val entry = if (existing != null) {
            existing.copy(
                color = color,
                bookTitle = currentBook.name.ifBlank { existing.bookTitle },
                bookAuthor = currentBook.author.ifBlank { existing.bookAuthor },
                sourceId = currentBook.sourceId.ifBlank { existing.sourceId },
                bookCover = currentBook.cover.ifBlank { existing.bookCover },
                chapterTitle = currentChapterTitle(),
                updatedAt = System.currentTimeMillis(),
            )
        } else {
            BookNoteEntry(
                bookUrl = currentBook.url,
                bookTitle = currentBook.name,
                bookAuthor = currentBook.author,
                sourceId = currentBook.sourceId,
                bookCover = currentBook.cover,
                chapterIndex = index,
                chapterTitle = currentChapterTitle(),
                quote = selText,
                paraOffset = currentSel?.paragraphIndex ?: -1,
                charOffset = currentSel?.range?.first ?: -1,
                color = color,
            )
        }
        store.notesStore.upsertNote(entry)
    }

    ReaderSelectionMenu(
        visible = currentSel != null && selText.isNotBlank(),
        isHighlighted = isSelHighlighted,
        hasAnnotation = selMatchedNote?.hasAnnotation == true,
        selectedColor = selMatchedNote?.color ?: NoteHighlightColor.AMBER,
        canExpandPrev = canExpandPrev,
        canExpandNext = canExpandNext,
        anchorYFraction = currentSel?.anchorYFraction ?: 0.5f,
        onCopy = {
            if (selText.isNotBlank()) {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("shijuan_quote", selText))
                Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
            }
            activeSelection = null
        },
        onShare = {
            if (selText.isNotBlank()) {
                quoteCardInitialText = selText
                quoteCardInitialAnnotation = selMatchedNote?.annotation?.takeIf { it.isNotBlank() }
                activeSelection = null
                showQuoteCard = true
            }
        },
        onToggleHighlight = {
            if (selText.isNotBlank()) {
                val existing = selMatchedNote
                if (existing != null) {
                    store.notesStore.deleteNote(existing.id)
                    Toast.makeText(ctx, "已取消划线", Toast.LENGTH_SHORT).show()
                } else {
                    upsertSelectionHighlight(NoteHighlightColor.AMBER)
                    Toast.makeText(ctx, "已划线", Toast.LENGTH_SHORT).show()
                }
            }
            activeSelection = null
        },
        onPickColor = { pickedColor ->
            if (selText.isNotBlank()) {
                upsertSelectionHighlight(pickedColor)
                Toast.makeText(ctx, "已标记为${pickedColor.label}", Toast.LENGTH_SHORT).show()
            }
            activeSelection = null
        },
        onAnnotate = {
            if (selText.isNotBlank()) {
                val target = ReaderNoteEditorTarget(
                    quote = selMatchedNote?.quote ?: selText,
                    existingNote = selMatchedNote,
                    paraOffset = currentSel?.paragraphIndex ?: -1,
                    charOffset = currentSel?.range?.first ?: -1,
                    initialColor = selMatchedNote?.color ?: NoteHighlightColor.AMBER,
                )
                activeSelection = null
                noteEditorTarget = target
            }
        },
        onExpandPrev = {
            currentSel?.let { sel ->
                activeSelection = sel.copy(range = ReaderTextSelection.expandPrevSentence(sel.sourceText, sel.range))
            }
        },
        onExpandNext = {
            currentSel?.let { sel ->
                activeSelection = sel.copy(range = ReaderTextSelection.expandNextSentence(sel.sourceText, sel.range))
            }
        },
        onExpandParagraph = {
            currentSel?.let { sel ->
                activeSelection = sel.copy(range = ReaderTextSelection.expandParagraph(sel.sourceText, sel.range))
            }
        },
        onDismiss = { activeSelection = null },
    )

    // ── 点击已有划线弹出的轻量操作条（预览批注 / 改色 / 编辑 / 书摘卡片 / 删除） ──
    HighlightQuickPopover(
        note = inspectedNote,
        onChangeColor = { note, newColor ->
            val updated = store.notesStore.upsertNote(
                note.copy(color = newColor, updatedAt = System.currentTimeMillis())
            )
            inspectedNote = updated
        },
        onEdit = { note ->
            inspectedNote = null
            noteEditorTarget = ReaderNoteEditorTarget(
                quote = note.quote,
                existingNote = note,
                paraOffset = note.paraOffset,
                charOffset = note.charOffset,
                initialColor = note.color,
            )
        },
        onShareCard = { note ->
            inspectedNote = null
            quoteCardInitialText = note.quote
            quoteCardInitialAnnotation = note.annotation.takeIf { it.isNotBlank() }
            showQuoteCard = true
        },
        onCopy = { note ->
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clipText = if (note.hasAnnotation) "${note.quote}\n\n批注：${note.annotation}" else note.quote
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("shijuan_note", clipText))
            Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
            inspectedNote = null
        },
        onDelete = { note ->
            store.notesStore.deleteNote(note.id)
            inspectedNote = null
            Toast.makeText(ctx, "已删除划线与批注", Toast.LENGTH_SHORT).show()
        },
        onDismiss = { inspectedNote = null },
    )

    // ── 批注与标签编辑底部弹窗 ──
    noteEditorTarget?.let { target ->
        val bookChars = remember(currentBook.url, store.notesTick) {
            store.notesStore.charactersForBook(currentBook.url)
        }
        val genTags = remember(store.notesTick) {
            store.notesStore.availableGeneralTags()
        }
        NoteEditorSheet(
            quote = target.quote,
            chapterTitle = target.existingNote?.chapterTitle?.ifBlank { null } ?: currentChapterTitle(),
            existingNote = target.existingNote,
            initialColor = target.initialColor,
            bookCharacters = bookChars,
            availableGeneralTags = genTags,
            onAddCustomGeneralTag = { store.notesStore.addCustomGeneralTag(it) },
            onSave = { annotation, color, tags ->
                val base = target.existingNote
                val entry = if (base != null) {
                    base.copy(
                        annotation = annotation,
                        color = color,
                        tags = tags,
                        bookTitle = currentBook.name.ifBlank { base.bookTitle },
                        bookAuthor = currentBook.author.ifBlank { base.bookAuthor },
                        sourceId = currentBook.sourceId.ifBlank { base.sourceId },
                        bookCover = currentBook.cover.ifBlank { base.bookCover },
                        chapterTitle = base.chapterTitle.ifBlank { currentChapterTitle() },
                        updatedAt = System.currentTimeMillis(),
                    )
                } else {
                    BookNoteEntry(
                        bookUrl = currentBook.url,
                        bookTitle = currentBook.name,
                        bookAuthor = currentBook.author,
                        sourceId = currentBook.sourceId,
                        bookCover = currentBook.cover,
                        chapterIndex = index,
                        chapterTitle = currentChapterTitle(),
                        quote = target.quote,
                        paraOffset = target.paraOffset,
                        charOffset = target.charOffset,
                        annotation = annotation,
                        color = color,
                        tags = tags,
                    )
                }
                store.notesStore.upsertNote(entry)
                noteEditorTarget = null
                Toast.makeText(ctx, if (annotation.isNotBlank()) "批注已保存" else "划线已保存", Toast.LENGTH_SHORT).show()
            },
            onDelete = target.existingNote?.let { existing ->
                {
                    store.notesStore.deleteNote(existing.id)
                    noteEditorTarget = null
                    Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
                }
            },
            onOpenQuoteCard = { q, anno ->
                noteEditorTarget = null
                quoteCardInitialText = q
                quoteCardInitialAnnotation = anno.takeIf { it.isNotBlank() }
                showQuoteCard = true
            },
            onDismiss = { noteEditorTarget = null },
        )
    }

    val quoteRawText = content?.text
    if (showQuoteCard && (!quoteRawText.isNullOrBlank() || !quoteCardInitialText.isNullOrBlank())) {
        QuoteCardSheet(
            chapterContent = quoteRawText.orEmpty(),
            bookName = currentBook.name,
            author = currentBook.author,
            chapterName = content?.title?.ifBlank { null } ?: chapter?.name.orEmpty(),
            initialQuote = quoteCardInitialText,
            initialAnnotation = quoteCardInitialAnnotation,
            onDismiss = {
                showQuoteCard = false
                quoteCardInitialText = null
                quoteCardInitialAnnotation = null
            },
        )
    }

    // ── 云端更新进度跳转确认弹窗（参考静读天下专业版） ──
    remoteProgressPrompt?.let { hint ->
        val targetIdx = resolveRemoteChapterIndex(hint)
        val localLabel = currentChapters.getOrNull(index)?.name?.ifBlank { "第 ${index + 1} 章" }
            ?: "第 ${index + 1} 章"
        val remoteLabel = currentChapters.getOrNull(targetIdx)?.name?.ifBlank { null }
            ?: hint.chapterName.ifBlank { "第 ${targetIdx + 1} 章" }
        val timeText = if (hint.remoteLastReadAt > 0L) {
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(hint.remoteLastReadAt))
        } else ""
        val sourceLine = buildString {
            if (hint.remoteDevice.isNotBlank()) append("来自 ${hint.remoteDevice}")
            if (timeText.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(timeText)
            }
        }
        AdaptiveDialog(
            onDismissRequest = { remoteProgressPrompt = null },
            title = { Text("发现云端新进度") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (sourceLine.isNotBlank()) {
                        Text(
                            sourceLine,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "云端进度：$remoteLabel" + if (hint.pageIndex > 0) "（第 ${hint.pageIndex + 1} 页）" else "",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "当前本机：$localLabel" + if (currentPage > 0) "（第 ${currentPage + 1} 页）" else "",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val h = hint
                    remoteProgressPrompt = null
                    scope.launch { jumpToRemoteProgress(h, showToast = true) }
                }) {
                    Text("同步并跳转")
                }
            },
            dismissButton = {
                TextButton(onClick = { remoteProgressPrompt = null }) {
                    Text("保留本机")
                }
            },
        )
    }

    // ── 轻小说插图全屏缩放预览（参考 MewX 双击缩放与手势操作） ──
    if (previewImageUrl != null) {
        ImageViewerDialog(previewImageUrl!!) { previewImageUrl = null }
    }
}

