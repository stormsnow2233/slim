package com.storm.shijuan.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.Book
import com.storm.shijuan.data.CacheManager
import com.storm.shijuan.data.Comic
import com.storm.shijuan.data.ComicCacheEntry
import com.storm.shijuan.data.ComicDownloader
import com.storm.shijuan.data.NovelCacheEntry
import com.storm.shijuan.data.STATE_DONE
import com.storm.shijuan.data.STATE_ERROR
import com.storm.shijuan.data.STATE_PAUSED
import com.storm.shijuan.data.STATE_RUNNING
import com.storm.shijuan.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.sin

private enum class EhDownloadStatus { DONE, LOADING, FAILED }

/** MD3 Expressive 锯齿花瓣徽章形状 */
private fun StarburstShape(teeth: Int = 10, innerRatio: Float = 0.78f) = GenericShape { size, _ ->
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
 * 下载管理（仿 EhViewer 卡片样式 + 长按多选右下角弹出操作按钮）：
 * 本机缓存的漫画与小说、阅读进度、下载状态与批量管理。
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
    var tab by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(true) }
    var comics by remember { mutableStateOf<List<ComicCacheEntry>>(emptyList()) }
    var novels by remember { mutableStateOf<List<NovelCacheEntry>>(emptyList()) }
    var confirmAll by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var tick by remember { mutableIntStateOf(0) }

    val selectionMode = selectedKeys.isNotEmpty()

    BackHandler(enabled = selectionMode) {
        selectedKeys = emptySet()
    }

    LaunchedEffect(tab) {
        selectedKeys = emptySet()
    }

    LaunchedEffect(tick) {
        scanning = true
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

    val comicBytes = comics.sumOf { it.bytes }
    val novelBytes = novels.sumOf { it.bytes }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            // 顶部栏：< 下载 + 统计（多选时显示已选数量）+ 刷新/清空
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 8.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(
                    onClick = {
                        if (selectionMode) selectedKeys = emptySet() else onBack()
                    },
                    shape = CircleShape,
                ) {
                    Icon(
                        if (selectionMode) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                        if (selectionMode) "退出多选" else "返回",
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (selectionMode) "已选 ${selectedKeys.size} 项" else "下载",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (selectionMode) "点击继续多选，或用右下角按钮批量操作"
                        else "漫画 ${comics.size} 本 · 小说 ${novels.size} 本 · ${fmtBytes(comicBytes + novelBytes)}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (scanning) {
                    CircularProgressIndicator(
                        Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else if (!selectionMode) {
                    TextButton(onClick = { confirmAll = true }) {
                        Text("清空", fontSize = 12.sp)
                    }
                }
                IconButton(onClick = { tick++ }, enabled = !scanning) {
                    Icon(Icons.Rounded.Refresh, "重新检查", Modifier.size(20.dp))
                }
            }

            // 圆角分段切换：漫画 | 小说
            val segmentOuterShape = RoundedCornerShape(if (isMiuix) 18.dp else 24.dp)
            val segmentInnerShape = RoundedCornerShape(if (isMiuix) 14.dp else 20.dp)
            Surface(
                shape = segmentOuterShape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("漫画 (${comics.size})", "小说 (${novels.size})").forEachIndexed { idx, label ->
                        val selected = tab == idx
                        Surface(
                            onClick = { tab = idx },
                            shape = segmentInnerShape,
                            color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                            tonalElevation = if (selected && !isMiuix) 2.dp else 0.dp,
                            shadowElevation = if (selected && isMiuix) 1.dp else 0.dp,
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                Modifier.padding(vertical = 9.dp),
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

            if (tab == 0) {
                if (comics.isEmpty() && !scanning) {
                    EmptyState(
                        "没有漫画下载",
                        "在漫画详情页点「缓存整本」，下完断网也能看。",
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = if (selectionMode) 260.dp else 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(comics, key = { it.key }) { e ->
                            val task = ComicDownloader.tasks.firstOrNull { it.key == e.key }
                            val status = when {
                                task?.state == STATE_RUNNING -> EhDownloadStatus.LOADING
                                task?.state == STATE_PAUSED || task?.state == STATE_ERROR -> EhDownloadStatus.FAILED
                                e.ok || task?.state == STATE_DONE -> EhDownloadStatus.DONE
                                else -> EhDownloadStatus.FAILED
                            }
                            val rec = store.comicRecordOf(e.comic)
                            val readProgress = if (rec != null && e.total > 0) {
                                ((rec.chapterIndex + 1).toFloat() / e.total).coerceIn(0f, 1f)
                            } else 0f
                            val subInfo = if (task?.state == STATE_RUNNING) {
                                "下载中 ${task.doneChapters}/${task.total} 话 · ${fmtBytes(e.bytes)}"
                            } else {
                                "${e.cachedCount}/${e.total} 话 · ${fmtBytes(e.bytes)}"
                            }

                            EhDownloadCard(
                                cover = e.comic.cover,
                                title = e.comic.name.ifBlank { "本地漫画" },
                                author = e.comic.author.ifBlank { e.comic.sourceName.ifBlank { "未知作者" } },
                                subInfo = subInfo,
                                readProgress = readProgress,
                                status = status,
                                selected = e.key in selectedKeys,
                                isMiuix = isMiuix,
                                onCardClick = {
                                    if (selectionMode) toggleSelect(e.key) else onOpenComic(e.comic)
                                },
                                onCardLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    toggleSelect(e.key)
                                },
                                onStatusClick = {
                                    if (selectionMode) {
                                        toggleSelect(e.key)
                                        return@EhDownloadCard
                                    }
                                    when (status) {
                                        EhDownloadStatus.DONE -> onOpenComic(e.comic)
                                        EhDownloadStatus.LOADING -> {
                                            scope.launch(Dispatchers.IO) { ComicDownloader.pause(e.key) }
                                            tick++
                                        }
                                        EhDownloadStatus.FAILED -> {
                                            if (task?.state == STATE_PAUSED) {
                                                scope.launch(Dispatchers.IO) { ComicDownloader.resume(e.key) }
                                            } else if (e.chapters.isNotEmpty()) {
                                                scope.launch(Dispatchers.IO) { CacheManager.repair(e) }
                                            } else {
                                                onOpenComic(e.comic)
                                            }
                                            tick++
                                        }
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
                        "在书里读过或缓存的章节会存到本机，断网也能接着看。",
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = if (selectionMode) 220.dp else 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(novels, key = { it.book.url }) { e ->
                            val rec = store.recordOf(e.book)
                            val readProgress = when {
                                rec != null -> rec.progress.coerceIn(0f, 1f)
                                e.total > 0 -> (store.loadBookProgress(e.book.url).chapterIndex.toFloat() / e.total).coerceIn(0f, 1f)
                                else -> 0f
                            }
                            val status = if (e.ok) EhDownloadStatus.DONE else EhDownloadStatus.FAILED

                            EhDownloadCard(
                                cover = e.book.cover,
                                title = e.title,
                                author = e.book.author.ifBlank { e.book.sourceName.ifBlank { "未知作者" } },
                                subInfo = "${e.cached}/${e.total} 章 · ${fmtBytes(e.bytes)}",
                                readProgress = readProgress,
                                status = status,
                                selected = e.book.url in selectedKeys,
                                isMiuix = isMiuix,
                                onCardClick = {
                                    if (selectionMode) toggleSelect(e.book.url) else onOpenNovel(e.book)
                                },
                                onCardLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    toggleSelect(e.book.url)
                                },
                                onStatusClick = {
                                    if (selectionMode) toggleSelect(e.book.url) else onOpenNovel(e.book)
                                },
                            )
                        }
                    }
                }
            }
        }

        // 仿 EhViewer 长按多选后右下角弹出的操作按钮组
        AnimatedVisibility(
            visible = selectionMode,
            enter = slideInVertically(initialOffsetY = { it / 2 }) + scaleIn(initialScale = 0.85f) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it / 2 }) + scaleOut(targetScale = 0.85f) + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 18.dp, bottom = 20.dp),
        ) {
            val allKeys = if (tab == 0) comics.map { it.key }.toSet() else novels.map { it.book.url }.toSet()
            val allSelected = allKeys.isNotEmpty() && selectedKeys.containsAll(allKeys)

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                EhFabAction(
                    label = if (allSelected) "取消全选" else "全选",
                    icon = Icons.Rounded.SelectAll,
                    onClick = {
                        selectedKeys = if (allSelected) emptySet() else allKeys
                    },
                )

                if (tab == 0) {
                    EhFabAction(
                        label = "开始",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = {
                            val targets = comics.filter { it.key in selectedKeys }
                            selectedKeys = emptySet()
                            scope.launch(Dispatchers.IO) {
                                targets.forEach { e ->
                                    val task = ComicDownloader.tasks.firstOrNull { it.key == e.key }
                                    if (task?.state == STATE_PAUSED) {
                                        ComicDownloader.resume(e.key)
                                    } else if (!e.ok && e.chapters.isNotEmpty()) {
                                        CacheManager.repair(e)
                                    }
                                }
                            }
                            tick++
                        },
                    )

                    EhFabAction(
                        label = "暂停",
                        icon = Icons.Rounded.Pause,
                        onClick = {
                            val keys = selectedKeys
                            selectedKeys = emptySet()
                            scope.launch(Dispatchers.IO) {
                                keys.forEach { k -> ComicDownloader.pause(k) }
                            }
                            tick++
                        },
                    )
                }

                EhFabAction(
                    label = "删除",
                    icon = Icons.Rounded.Delete,
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    onClick = { confirmDeleteSelected = true },
                )

                FloatingActionButton(
                    onClick = { selectedKeys = emptySet() },
                    shape = if (isMiuix) RoundedCornerShape(18.dp) else FloatingActionButtonDefaults.shape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Rounded.Close, "退出多选")
                }
            }
        }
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

@Composable
private fun EhFabAction(
    label: String,
    icon: ImageVector,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        SmallFloatingActionButton(
            onClick = onClick,
            containerColor = containerColor,
            contentColor = contentColor,
        ) {
            Icon(icon, contentDescription = label)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EhDownloadCard(
    cover: String,
    title: String,
    author: String,
    subInfo: String,
    readProgress: Float,
    status: EhDownloadStatus,
    selected: Boolean,
    isMiuix: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onStatusClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(if (isMiuix) 18.dp else 14.dp)
    val badgeBg = when (status) {
        EhDownloadStatus.DONE -> MaterialTheme.colorScheme.primaryContainer
        EhDownloadStatus.LOADING -> MaterialTheme.colorScheme.secondaryContainer
        EhDownloadStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
    }
    val badgeFg = when (status) {
        EhDownloadStatus.DONE -> MaterialTheme.colorScheme.onPrimaryContainer
        EhDownloadStatus.LOADING -> MaterialTheme.colorScheme.onSecondaryContainer
        EhDownloadStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
    }
    val statusIcon = when (status) {
        EhDownloadStatus.DONE -> Icons.Rounded.Check
        EhDownloadStatus.LOADING -> Icons.Rounded.MoreHoriz
        EhDownloadStatus.FAILED -> Icons.Rounded.Close
    }
    val statusDesc = when (status) {
        EhDownloadStatus.DONE -> "已完成"
        EhDownloadStatus.LOADING -> "下载中"
        EhDownloadStatus.FAILED -> "未完成或已暂停"
    }

    Card(
        shape = cardShape,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = if (selected) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
            )
        } else {
            CardDefaults.cardColors()
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(122.dp)
            .clip(cardShape)
            .combinedClickable(
                onClick = onCardClick,
                onLongClick = onCardLongClick,
            ),
    ) {
        Row(Modifier.fillMaxSize()) {
            // 左侧书封面
            Box(
                modifier = Modifier
                    .width(86.dp)
                    .fillMaxHeight()
                    .padding(8.dp),
            ) {
                BookCover(
                    cover = cover,
                    name = title,
                    modifier = Modifier.fillMaxSize(),
                    corner = 10.dp,
                )
                if (selected) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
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

            // 右侧信息与贴边/锯齿状态徽标
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 4.dp, top = 10.dp, bottom = 10.dp, end = 66.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = author,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subInfo,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // 阅读进度条 + 百分比
                    Column {
                        AdaptiveLinearProgressIndicator(
                            progress = { readProgress },
                            modifier = Modifier.fillMaxWidth().height(5.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "${(readProgress * 100).toInt()}%",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // 右下角大状态徽标：MIUIX 用贴边大圆角块，MD3 用 Expressive 锯齿花瓣徽章
                if (isMiuix) {
                    Surface(
                        onClick = onStatusClick,
                        shape = RoundedCornerShape(topStart = 28.dp),
                        color = badgeBg,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(width = 58.dp, height = 50.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = statusIcon,
                                contentDescription = statusDesc,
                                tint = badgeFg,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                } else {
                    Surface(
                        onClick = onStatusClick,
                        shape = StarburstShape(teeth = 10, innerRatio = 0.78f),
                        color = badgeBg,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 8.dp, bottom = 8.dp)
                            .size(46.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = statusIcon,
                                contentDescription = statusDesc,
                                tint = badgeFg,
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
