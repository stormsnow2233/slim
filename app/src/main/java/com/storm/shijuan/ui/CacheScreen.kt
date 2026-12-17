package com.storm.shijuan.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.storm.shijuan.data.Book
import com.storm.shijuan.data.CacheManager
import com.storm.shijuan.data.Comic
import com.storm.shijuan.data.ComicCacheEntry
import com.storm.shijuan.data.ComicDownloader
import com.storm.shijuan.data.NovelCacheEntry
import com.storm.shijuan.data.NovelDownloader
import com.storm.shijuan.data.STATE_DONE
import com.storm.shijuan.data.STATE_ERROR
import com.storm.shijuan.data.STATE_PAUSED
import com.storm.shijuan.data.STATE_RUNNING
import com.storm.shijuan.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class EhDownloadStatus { DONE, LOADING, FAILED }

private data class EhFabActionItem(
    val label: String,
    val icon: ImageVector,
    val isDestructive: Boolean = false,
    val autoClose: Boolean = true,
    val onClick: () -> Unit,
)

/** MD3 Expressive 锯齿花瓣形状 */
private fun StarburstShape(teeth: Int = 10, innerRatio: Float = 0.80f) = GenericShape { size, _ ->
    val cx = size.width / 2f
    val cy = size.height / 2f
    val rOuter = minOf(cx, cy)
    val rInner = rOuter * innerRatio
    val steps = teeth * 12
    for (i in 0..steps) {
        val angle = (2.0 * Math.PI * i / steps) - Math.PI / 2.0
        val wave = (cos(teeth * angle) + 1.0) / 2.0
        val r = rInner + (rOuter - rInner) * wave.toFloat()
        val x = cx + r * cos(angle).toFloat()
        val y = cy + r * sin(angle).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/**
 * 下载管理（仿 EhViewer 下载页 + Shizuku 底层大水印状态 + 错峰弹性 FabLayout）：
 * - 顶部栏带「▶ 全部开始」与「⋮ 更多操作」
 * - 卡片最底层为大尺寸右下角裁切状态图形（MIUIX：圆环线框大图标；MD3：锯齿花瓣大图标）
 * - 卡片左侧贴边竖封面，右侧书名 / 进度文案 / 速率 / 通栏进度条 / 作者 / 右下角「▶ / ⏸」按钮
 * - 长按进入多选，右下角主 FAB `+` 旋转为 `×` 并逐个错峰弹出子按钮
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CacheScreen(
    store: Store,
    onBack: () -> Unit,
    onOpenComic: (Comic) -> Unit,
    onOpenNovel: (Book) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val pagerState = rememberPagerState(pageCount = { 2 })
    val tab = pagerState.currentPage
    var scanning by remember { mutableStateOf(true) }
    var comics by remember { mutableStateOf<List<ComicCacheEntry>>(emptyList()) }
    var novels by remember { mutableStateOf<List<NovelCacheEntry>>(emptyList()) }
    var confirmAll by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var fabExpanded by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    val selectionMode = selectedKeys.isNotEmpty()
    val completedComicsCount = ComicDownloader.tasks.count { it.state == STATE_DONE }
    val completedNovelsCount = NovelDownloader.tasks.count { it.state == STATE_DONE }

    BackHandler(enabled = selectionMode || fabExpanded) {
        if (selectionMode) selectedKeys = emptySet()
        fabExpanded = false
    }

    LaunchedEffect(pagerState.currentPage) {
        selectedKeys = emptySet()
        fabExpanded = false
    }

    LaunchedEffect(tick, completedComicsCount, completedNovelsCount) {
        scanning = comics.isEmpty() && novels.isEmpty()
        val r = withContext(Dispatchers.IO) {
            CacheManager.scanComics(store) to CacheManager.scanNovels(store)
        }
        comics = r.first
        novels = r.second
        scanning = false
    }

    fun toggleSelect(key: String) {
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    fun startAllCurrentTab() {
        scope.launch(Dispatchers.IO) {
            if (tab == 0) {
                comics.forEach { e ->
                    val task = ComicDownloader.tasks.firstOrNull { it.key == e.key }
                    when {
                        task?.state == STATE_PAUSED || task?.state == STATE_ERROR -> ComicDownloader.resume(e.key)
                        !e.ok && e.chapters.isNotEmpty() -> CacheManager.repair(e)
                    }
                }
            } else {
                novels.forEach { e ->
                    val task = NovelDownloader.taskOf(e.book)
                    if (task != null && (task.state == STATE_PAUSED || task.state == STATE_ERROR)) {
                        NovelDownloader.resume(task.key)
                    }
                }
            }
        }
    }

    fun pauseAllCurrentTab() {
        scope.launch(Dispatchers.IO) {
            if (tab == 0) {
                ComicDownloader.tasks.filter { it.state == STATE_RUNNING }.forEach { ComicDownloader.pause(it.key) }
            } else {
                NovelDownloader.tasks.filter { it.state == STATE_RUNNING }.forEach { NovelDownloader.pause(it.key) }
            }
        }
    }

    val comicBytes = comics.sumOf { it.bytes }
    val novelBytes = novels.sumOf { it.bytes }
    val activeCount = if (tab == 0) comics.size else novels.size

    val isMd2 = LocalMd2Mode.current
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            val cacheMenuBlock: @Composable () -> Unit = {
                if (!selectionMode) {
                    IconButton(onClick = { startAllCurrentTab() }) {
                        Icon(Icons.Rounded.PlayArrow, "全部开始下载")
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Rounded.MoreVert, "更多选项")
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false },
                            shape = adaptiveDialogShape(14.dp),
                            containerColor = MaterialTheme.colorScheme.surface,
                        ) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp)) },
                                text = { Text("全部开始") },
                                onClick = {
                                    showMoreMenu = false
                                    startAllCurrentTab()
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Rounded.Pause, null, Modifier.size(20.dp)) },
                                text = { Text("全部暂停") },
                                onClick = {
                                    showMoreMenu = false
                                    pauseAllCurrentTab()
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Rounded.Refresh, null, Modifier.size(20.dp)) },
                                text = { Text("重新检查磁盘") },
                                onClick = {
                                    showMoreMenu = false
                                    tick++
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Rounded.DeleteSweep, null, Modifier.size(20.dp)) },
                                text = { Text("清空当前列表") },
                                onClick = {
                                    showMoreMenu = false
                                    confirmAll = true
                                },
                            )
                        }
                    }
                }
            }
            val pageFraction = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)

            if (isMd2) {
                val barFg = md2BarContentColor()
                val indicatorColor = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
                    MaterialTheme.colorScheme.primary
                } else Color.White
                Md2TopAppBar(
                    title = if (selectionMode) "已选 ${selectedKeys.size} 项" else "下载($activeCount)",
                    subtitle = if (selectionMode) "点击勾选更多，右下角批量操作"
                    else "漫画 ${comics.size}  小说 ${novels.size}  ${fmtBytes(comicBytes + novelBytes)}",
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (selectionMode) selectedKeys = emptySet() else onBack()
                            },
                        ) {
                            Icon(
                                if (selectionMode) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                                if (selectionMode) "退出多选" else "返回",
                            )
                        }
                    },
                    actions = {
                        if (scanning) {
                            CircularProgressIndicator(
                                Modifier.padding(end = 8.dp).size(18.dp),
                                strokeWidth = 2.dp,
                                color = barFg,
                            )
                        }
                        cacheMenuBlock()
                    },
                    bottomContent = {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val halfW = maxWidth / 2f
                            Column(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().height(46.dp)) {
                                    listOf("漫画 (${comics.size})", "小说 (${novels.size})").forEachIndexed { idx, label ->
                                        val selected = tab == idx
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                                .combinedClickable(
                                                    onClick = { scope.launch { pagerState.animateScrollToPage(idx) } },
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 14.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = barFg.copy(alpha = if (selected) 1f else 0.72f),
                                            )
                                        }
                                    }
                                }
                                Box(Modifier.fillMaxWidth().height(2.5.dp)) {
                                    Box(
                                        Modifier
                                            .offset(x = halfW * pageFraction)
                                            .width(halfW)
                                            .fillMaxHeight()
                                            .background(indicatorColor),
                                    )
                                }
                            }
                        }
                    },
                )
            } else {
                // 顶部栏（仿 EhViewer）：←  下载(N)          [▶] [⋮]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            if (selectionMode) {
                                selectedKeys = emptySet()
                            } else {
                                onBack()
                            }
                        },
                    ) {
                        Icon(
                            if (selectionMode) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                            if (selectionMode) "退出多选" else "返回",
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (selectionMode) "已选 ${selectedKeys.size} 项" else "下载($activeCount)",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (selectionMode) "点击勾选更多，右下角批量操作"
                            else "漫画 ${comics.size}  小说 ${novels.size}  ${fmtBytes(comicBytes + novelBytes)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (scanning) {
                        CircularProgressIndicator(
                            Modifier.padding(end = 8.dp).size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    cacheMenuBlock()
                }

                // 圆角分段切换（点击或左右滑动页面均可联动切换）：漫画 | 小说
                val segmentOuterShape = RoundedCornerShape(if (isMiuix) 18.dp else 24.dp)
                val segmentInnerShape = RoundedCornerShape(if (isMiuix) 14.dp else 20.dp)
                Surface(
                    shape = segmentOuterShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                ) {
                    BoxWithConstraints(
                        Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                    ) {
                        val halfW = maxWidth / 2f
                        // 跟随手指滑动的指示底块
                        Surface(
                            shape = segmentInnerShape,
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = if (!isMiuix) 2.dp else 0.dp,
                            shadowElevation = if (isMiuix) 1.dp else 0.dp,
                            modifier = Modifier
                                .offset(x = halfW * pageFraction)
                                .width(halfW)
                                .height(34.dp),
                        ) {}

                        Row(Modifier.fillMaxWidth()) {
                            listOf("漫画 (${comics.size})", "小说 (${novels.size})").forEachIndexed { idx, label ->
                                val selected = tab == idx
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .clip(segmentInnerShape)
                                        .combinedClickable(
                                            onClick = { scope.launch { pagerState.animateScrollToPage(idx) } },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) { page ->
                if (page == 0) {
                    if (comics.isEmpty() && !scanning) {
                        EmptyState(
                            "没有漫画下载",
                            "在漫画详情页点「缓存整本」，下完断网也能看。",
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 6.dp,
                                bottom = 96.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(comics, key = { it.key }) { e ->
                                val task = ComicDownloader.tasks.firstOrNull { it.key == e.key }
                                val isRunning = task?.state == STATE_RUNNING
                                val status = when {
                                    isRunning -> EhDownloadStatus.LOADING
                                    task?.state == STATE_PAUSED || task?.state == STATE_ERROR -> EhDownloadStatus.FAILED
                                    e.ok || task?.state == STATE_DONE -> EhDownloadStatus.DONE
                                    else -> EhDownloadStatus.FAILED
                                }
                                val downloadProgress = when {
                                    isRunning && task.total > 0 -> (task.doneChapters.toFloat() / task.total).coerceIn(0f, 1f)
                                    e.total > 0 -> (e.cachedCount.toFloat() / e.total).coerceIn(0f, 1f)
                                    e.ok -> 1f
                                    else -> 0f
                                }
                                val leftMeta = if (isRunning) {
                                    "${task.doneChapters}/${task.total} 话  ${(downloadProgress * 100).toInt()}%"
                                } else {
                                    "${e.cachedCount}/${e.total} 话  ${(downloadProgress * 100).toInt()}%"
                                }
                                val rightMeta = when {
                                    isRunning -> task.speedFormatted.ifBlank { "下载中…" }
                                    task?.state == STATE_PAUSED -> "已暂停 ${fmtBytes(e.bytes)}"
                                    task?.state == STATE_ERROR -> "失败 ${fmtBytes(e.bytes)}"
                                    e.ok -> "已完成 ${fmtBytes(e.bytes)}"
                                    else -> "未下全 ${fmtBytes(e.bytes)}"
                                }

                                EhDownloadCard(
                                    cover = e.comic.cover,
                                    title = e.comic.name.ifBlank { "本地漫画" },
                                    author = e.comic.author.ifBlank { e.comic.sourceName.ifBlank { "未知作者" } },
                                    leftMeta = leftMeta,
                                    rightMeta = rightMeta,
                                    readProgress = downloadProgress,
                                    status = status,
                                    isDownloading = isRunning,
                                    selected = e.key in selectedKeys,
                                    isMiuix = isMiuix,
                                    onCardClick = {
                                        if (selectionMode) toggleSelect(e.key) else onOpenComic(e.comic)
                                    },
                                    onCardLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        toggleSelect(e.key)
                                    },
                                    onActionClick = {
                                        if (selectionMode) {
                                            toggleSelect(e.key)
                                            return@EhDownloadCard
                                        }
                                        if (isRunning) {
                                            scope.launch(Dispatchers.IO) { ComicDownloader.pause(e.key) }
                                        } else if (task?.state == STATE_PAUSED || task?.state == STATE_ERROR) {
                                            scope.launch(Dispatchers.IO) { ComicDownloader.resume(e.key) }
                                        } else if (e.chapters.isNotEmpty()) {
                                            scope.launch(Dispatchers.IO) { CacheManager.repair(e) }
                                        } else {
                                            onOpenComic(e.comic)
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else {
                    if (novels.isEmpty() && !scanning) {
                        EmptyState(
                            "没有小说下载",
                            "在书里读过或缓存的章节会存到本机。",
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 6.dp,
                                bottom = 96.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(novels, key = { it.book.url }) { e ->
                                val task = NovelDownloader.taskOf(e.book)
                                val isRunning = task?.state == STATE_RUNNING
                                val status = when {
                                    isRunning -> EhDownloadStatus.LOADING
                                    task?.state == STATE_PAUSED || task?.state == STATE_ERROR -> EhDownloadStatus.FAILED
                                    e.ok -> EhDownloadStatus.DONE
                                    else -> EhDownloadStatus.FAILED
                                }
                                val downloadProgress = when {
                                    isRunning && task.total > 0 -> (task.doneChapters.toFloat() / task.total).coerceIn(0f, 1f)
                                    e.total > 0 -> (e.cached.toFloat() / e.total).coerceIn(0f, 1f)
                                    e.ok -> 1f
                                    else -> 0f
                                }
                                val leftMeta = if (isRunning) {
                                    "${task.doneChapters}/${task.total} 章  ${(downloadProgress * 100).toInt()}%"
                                } else {
                                    "${e.cached}/${e.total} 章  ${(downloadProgress * 100).toInt()}%"
                                }
                                val rightMeta = when {
                                    isRunning -> task.speedFormatted.ifBlank { "缓存中…" }
                                    task?.state == STATE_PAUSED -> "已暂停 ${fmtBytes(e.bytes)}"
                                    task?.state == STATE_ERROR -> "失败 ${fmtBytes(e.bytes)}"
                                    e.ok -> "已完成 ${fmtBytes(e.bytes)}"
                                    else -> "部分缓存 ${fmtBytes(e.bytes)}"
                                }

                                EhDownloadCard(
                                    cover = e.book.cover,
                                    title = e.title,
                                    author = e.book.author.ifBlank { e.book.sourceName.ifBlank { "未知作者" } },
                                    leftMeta = leftMeta,
                                    rightMeta = rightMeta,
                                    readProgress = downloadProgress,
                                    status = status,
                                    isDownloading = isRunning,
                                    selected = e.book.url in selectedKeys,
                                    isMiuix = isMiuix,
                                    onCardClick = {
                                        if (selectionMode) toggleSelect(e.book.url) else onOpenNovel(e.book)
                                    },
                                    onCardLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        toggleSelect(e.book.url)
                                    },
                                    onActionClick = {
                                        if (selectionMode) {
                                            toggleSelect(e.book.url)
                                            return@EhDownloadCard
                                        }
                                        if (isRunning) {
                                            scope.launch(Dispatchers.IO) { NovelDownloader.pause(task.key) }
                                        } else if (task != null && (task.state == STATE_PAUSED || task.state == STATE_ERROR)) {
                                            scope.launch(Dispatchers.IO) { NovelDownloader.resume(task.key) }
                                        } else {
                                            onOpenNovel(e.book)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 仿 EhViewer FabLayout：常驻右下角主 FAB（`+` 旋转为 `×`），展开或长按多选时错峰弹出次级 FAB
        val allKeys = if (tab == 0) comics.map { it.key }.toSet() else novels.map { it.book.url }.toSet()
        val allSelected = allKeys.isNotEmpty() && selectedKeys.containsAll(allKeys)

        val fabActions = if (selectionMode) {
            buildList {
                add(
                    EhFabActionItem(
                        label = if (allSelected) "取消全选" else "全选",
                        icon = Icons.Rounded.DoneAll,
                        autoClose = false,
                        onClick = {
                            selectedKeys = if (allSelected) emptySet() else allKeys
                        },
                    )
                )
                add(
                    EhFabActionItem(
                        label = "开始下载",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = {
                            val keys = selectedKeys
                            selectedKeys = emptySet()
                            scope.launch(Dispatchers.IO) {
                                if (tab == 0) {
                                    comics.filter { it.key in keys }.forEach { e ->
                                        val task = ComicDownloader.tasks.firstOrNull { it.key == e.key }
                                        if (task?.state == STATE_PAUSED || task?.state == STATE_ERROR) {
                                            ComicDownloader.resume(e.key)
                                        } else if (e.chapters.isNotEmpty()) {
                                            CacheManager.repair(e)
                                        }
                                    }
                                } else {
                                    novels.filter { it.book.url in keys }.forEach { e ->
                                        val task = NovelDownloader.taskOf(e.book)
                                        if (task != null && (task.state == STATE_PAUSED || task.state == STATE_ERROR)) {
                                            NovelDownloader.resume(task.key)
                                        }
                                    }
                                }
                            }
                        },
                    )
                )
                add(
                    EhFabActionItem(
                        label = "暂停",
                        icon = Icons.Rounded.Pause,
                        onClick = {
                            val keys = selectedKeys
                            selectedKeys = emptySet()
                            scope.launch(Dispatchers.IO) {
                                if (tab == 0) {
                                    keys.forEach { ComicDownloader.pause(it) }
                                } else {
                                    novels.filter { it.book.url in keys }.forEach { e ->
                                        NovelDownloader.pause(e.book)
                                    }
                                }
                            }
                        },
                    )
                )
                add(
                    EhFabActionItem(
                        label = "删除",
                        icon = Icons.Rounded.Delete,
                        isDestructive = true,
                        autoClose = false,
                        onClick = { confirmDeleteSelected = true },
                    )
                )
            }
        } else {
            listOf(
                EhFabActionItem(
                    label = "全部开始",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = { startAllCurrentTab() },
                ),
                EhFabActionItem(
                    label = "全部暂停",
                    icon = Icons.Rounded.Pause,
                    onClick = { pauseAllCurrentTab() },
                ),
                EhFabActionItem(
                    label = "清空列表",
                    icon = Icons.Rounded.DeleteSweep,
                    isDestructive = true,
                    onClick = { confirmAll = true },
                ),
            )
        }

        EhFabLayout(
            expanded = selectionMode || fabExpanded,
            isMiuix = isMiuix,
            actions = fabActions,
            autoCancel = !selectionMode,
            onMainClick = {
                if (selectionMode) {
                    selectedKeys = emptySet()
                    fabExpanded = false
                } else {
                    fabExpanded = !fabExpanded
                }
            },
            onDismiss = {
                if (!selectionMode) fabExpanded = false
            },
        )
    }

    if (confirmDeleteSelected) {
        val count = selectedKeys.size
        AdaptiveDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text("删除选中的 $count 项？") },
            text = { Text("会删掉选中书籍的本机离线内容，书架和阅读进度保留。") },
            confirmButton = {
                TextButton(onClick = {
                    val keys = selectedKeys
                    confirmDeleteSelected = false
                    selectedKeys = emptySet()
                    if (tab == 0) {
                        val targets = comics.filter { it.key in keys }
                        comics = comics.filterNot { it.key in keys }
                        scope.launch(Dispatchers.IO) {
                            targets.forEach { CacheManager.deleteComic(it) }
                        }
                    } else {
                        val targets = novels.filter { it.book.url in keys }
                        novels = novels.filterNot { it.book.url in keys }
                        scope.launch(Dispatchers.IO) {
                            targets.forEach { CacheManager.deleteNovel(store, it) }
                        }
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteSelected = false }) { Text("取消") } },
        )
    }

    if (confirmAll) {
        AdaptiveDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("清空全部下载？") },
            text = {
                Text(
                    "会把本机存的漫画图片和小说正文都删掉，书架和阅读进度保留。" +
                        "删了就只能联网重新看，已下线的书也补不回来。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    selectedKeys = emptySet()
                    fabExpanded = false
                    val currentTab = tab
                    if (currentTab == 0) {
                        comics = emptyList()
                    } else {
                        novels = emptyList()
                    }
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            if (currentTab == 0) CacheManager.clearComics()
                            else CacheManager.clearNovels(store)
                        }
                        val r = withContext(Dispatchers.IO) {
                            CacheManager.scanComics(store) to CacheManager.scanNovels(store)
                        }
                        comics = r.first
                        novels = r.second
                    }
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("取消") } },
        )
    }
}

/**
 * 仿 EhViewer `FabLayout.kt`：
 * - 主 FAB 旋转 `-135° <-> 0°`（`+` 与 `×` 无缝变形）
 * - 次级 Mini FAB 初始藏于主 FAB 正下方中心，展开时错峰带弹簧阻尼向上扇出
 */
@Composable
private fun EhFabLayout(
    expanded: Boolean,
    isMiuix: Boolean,
    actions: List<EhFabActionItem>,
    autoCancel: Boolean,
    onMainClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val intervalPx = remember(density) { with(density) { 56.dp.roundToPx() } }
    val primaryOffsetPx = remember(density) { with(density) { 10.dp.roundToPx() } }

    val mainRotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -135f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "mainFabRot",
    )

    // 为每个次级按钮分配错峰弹簧进度，靠近主 FAB 的先启动，上方的随后错峰跟进
    val itemProgressList = actions.indices.map { idx ->
        val anim = remember(idx) { Animatable(0f) }
        val reverseIndex = actions.lastIndex - idx
        LaunchedEffect(expanded, idx) {
            if (expanded) {
                delay(reverseIndex * 42L)
                anim.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.65f,
                        stiffness = 380f,
                    ),
                )
            } else {
                delay(idx * 25L)
                anim.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing),
                )
            }
        }
        anim.value
    }

    if (expanded && autoCancel) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { onDismiss() }
                },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(end = 18.dp, bottom = 18.dp),
        contentAlignment = Alignment.BottomEnd,
    ) {
        // 次级 Mini FAB 在主 FAB 之前绘制（Z 轴更低），起步时隐藏在主 FAB 正后方，再逐个错峰向上弹出
        actions.forEachIndexed { idx, action ->
            val p = itemProgressList[idx].coerceIn(0f, 1.18f)
            val clampedAlpha = p.coerceIn(0f, 1f)
            if (clampedAlpha > 0.01f) {
                val slotFromBottom = actions.size - idx
                val distancePx = lerp(0, intervalPx * slotFromBottom + primaryOffsetPx, p)
                val fabScale = lerp(0.5f, 1f, clampedAlpha)
                val labelAlpha = ((clampedAlpha - 0.35f) / 0.65f).coerceIn(0f, 1f)

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .padding(end = 4.dp, bottom = 4.dp)
                        .offset { IntOffset(0, -distancePx) },
                ) {
                    if (labelAlpha > 0.02f) {
                        val isMd2 = LocalMd2Mode.current
                        Surface(
                            onClick = {
                                action.onClick()
                                if (action.autoClose) onDismiss()
                            },
                            shape = if (isMd2) Md2ButtonShape else RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = if (isMd2) 0.dp else 3.dp,
                            shadowElevation = 3.dp,
                            modifier = Modifier.graphicsLayer {
                                alpha = labelAlpha
                                translationX = lerp(16f, 0f, labelAlpha)
                            },
                        ) {
                            Text(
                                text = action.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    val isMd2Mini = LocalMd2Mode.current
                    SmallFloatingActionButton(
                        onClick = {
                            action.onClick()
                            if (action.autoClose) onDismiss()
                        },
                        shape = when {
                            isMd2Mini -> CircleShape
                            isMiuix -> RoundedCornerShape(14.dp)
                            else -> FloatingActionButtonDefaults.smallShape
                        },
                        containerColor = when {
                            isMd2Mini && action.isDestructive -> MaterialTheme.colorScheme.error
                            isMd2Mini -> MaterialTheme.colorScheme.surface
                            action.isDestructive -> MaterialTheme.colorScheme.errorContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        },
                        contentColor = when {
                            isMd2Mini && action.isDestructive -> Color.White
                            isMd2Mini -> MaterialTheme.colorScheme.onSurface
                            action.isDestructive -> MaterialTheme.colorScheme.onErrorContainer
                            else -> MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        elevation = FloatingActionButtonDefaults.elevation(
                            defaultElevation = if (isMd2Mini) 4.dp else 6.dp,
                        ),
                        modifier = Modifier.graphicsLayer {
                            alpha = clampedAlpha
                            scaleX = fabScale
                            scaleY = fabScale
                        },
                    ) {
                        Icon(action.icon, contentDescription = action.label)
                    }
                }
            }
        }

        // 主 FAB（最顶层）：+ 旋转到 ×
        val isMd2Main = LocalMd2Mode.current
        FloatingActionButton(
            onClick = onMainClick,
            shape = when {
                isMd2Main -> CircleShape
                isMiuix -> RoundedCornerShape(18.dp)
                else -> FloatingActionButtonDefaults.shape
            },
            containerColor = if (isMd2Main) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
            contentColor = if (isMd2Main) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onPrimary,
            elevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = if (isMd2Main) 6.dp else 6.dp,
            ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = if (expanded) "收起或退出" else "下载操作",
                modifier = Modifier.graphicsLayer {
                    rotationZ = mainRotation
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EhDownloadCard(
    cover: String,
    title: String,
    author: String,
    leftMeta: String,
    rightMeta: String,
    readProgress: Float,
    status: EhDownloadStatus,
    isDownloading: Boolean,
    selected: Boolean,
    isMiuix: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onActionClick: () -> Unit,
) {
    val isMd2 = LocalMd2Mode.current
    val cardShape = when {
        isMd2 -> Md2CardShape
        isMiuix -> RoundedCornerShape(18.dp)
        else -> RoundedCornerShape(14.dp)
    }
    val watermarkColor = when (status) {
        EhDownloadStatus.DONE -> Color(0xFF22C55E)
        EhDownloadStatus.LOADING -> MaterialTheme.colorScheme.primary
        EhDownloadStatus.FAILED -> MaterialTheme.colorScheme.error
    }

    Card(
        shape = cardShape,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isMd2) 2.dp else 0.dp),
        colors = when {
            isMd2 && selected -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            )
            isMd2 -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            )
            selected -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
            )
            else -> CardDefaults.cardColors()
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(118.dp)
            .clip(cardShape)
            .combinedClickable(
                onClick = onCardClick,
                onLongClick = onCardLongClick,
            ),
    ) {
        // Card 内使用 Box：第 1 层是背景右下角超大裁切状态水印，第 2 层才是前景内容
        Box(Modifier.fillMaxSize()) {
            // ── 最底层（Z 轴最底端）：大尺寸右下角裁切状态水印（参考 Shizuku 图一） ──
            if (isMiuix || isMd2) {
                Canvas(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 12.dp, y = 14.dp)
                        .size(96.dp)
                        .alpha(if (isMd2) 0.18f else 0.24f),
                ) {
                    val strokePx = 7.dp.toPx()
                    val r = size.minDimension / 2f - strokePx / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(
                        color = watermarkColor,
                        radius = r,
                        center = center,
                        style = Stroke(width = strokePx),
                    )
                    when (status) {
                        EhDownloadStatus.DONE -> {
                            val path = Path().apply {
                                moveTo(size.width * 0.28f, size.height * 0.52f)
                                lineTo(size.width * 0.44f, size.height * 0.68f)
                                lineTo(size.width * 0.74f, size.height * 0.35f)
                            }
                            drawPath(
                                path = path,
                                color = watermarkColor,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                        EhDownloadStatus.LOADING -> {
                            val dotR = 4.dp.toPx()
                            listOf(0.32f, 0.50f, 0.68f).forEach { fx ->
                                drawCircle(
                                    color = watermarkColor,
                                    radius = dotR,
                                    center = Offset(size.width * fx, size.height * 0.50f),
                                )
                            }
                        }
                        EhDownloadStatus.FAILED -> {
                            val d = size.minDimension * 0.22f
                            drawLine(
                                color = watermarkColor,
                                start = Offset(center.x - d, center.y - d),
                                end = Offset(center.x + d, center.y + d),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                color = watermarkColor,
                                start = Offset(center.x + d, center.y - d),
                                end = Offset(center.x - d, center.y + d),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
            } else {
                // MD3 主题：Expressive 锯齿花瓣超大底层水印
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 14.dp, y = 14.dp)
                        .size(100.dp)
                        .alpha(0.22f)
                        .clip(StarburstShape(teeth = 10, innerRatio = 0.80f))
                        .background(watermarkColor.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when (status) {
                            EhDownloadStatus.DONE -> Icons.Rounded.Check
                            EhDownloadStatus.LOADING -> Icons.Rounded.MoreHoriz
                            EhDownloadStatus.FAILED -> Icons.Rounded.Close
                        },
                        contentDescription = null,
                        tint = watermarkColor,
                        modifier = Modifier.size(44.dp),
                    )
                }
            }

            // ── 前景内容层（覆盖在状态水印之上，参考 EhViewer 图二） ──
            Row(Modifier.fillMaxSize()) {
                // 左侧全高贴边封面
                Box(
                    modifier = Modifier
                        .width(84.dp)
                        .fillMaxHeight(),
                ) {
                    BookCover(
                        cover = cover,
                        name = title,
                        modifier = Modifier.fillMaxSize(),
                        corner = 0.dp,
                    )
                    if (selected) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                        )
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(6.dp)
                                .size(22.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }

                // 右侧内容列：标题 + (左进度/右速率状态) + 通栏进度条 + (作者标签 / 右下角 ▶ 暂停按钮)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Column {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = leftMeta,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            Text(
                                text = rightMeta,
                                fontSize = 11.sp,
                                color = if (isDownloading) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        AnimatedVisibility(
                            visible = isDownloading,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Column {
                                Spacer(Modifier.height(4.dp))
                                AdaptiveLinearProgressIndicator(
                                    progress = { readProgress },
                                    modifier = Modifier.fillMaxWidth().height(4.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = author,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onActionClick,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = if (isDownloading) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isDownloading) "暂停下载" else "开始下载",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun fmtBytes(b: Long): String = when {
    b >= 1024L * 1024 * 1024 -> "%.1fG".format(b / 1024.0 / 1024 / 1024)
    b >= 1024L * 1024 -> "%.1fM".format(b / 1024.0 / 1024)
    b >= 1024 -> "%.0fK".format(b / 1024.0)
    else -> "${b}B"
}
