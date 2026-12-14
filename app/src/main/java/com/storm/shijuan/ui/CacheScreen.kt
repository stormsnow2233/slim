package com.storm.shijuan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
 * 下载管理（仿 EhViewer 卡片样式）：本机缓存的漫画与小说、阅读进度、下载状态与清理。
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
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    var tab by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(true) }
    var comics by remember { mutableStateOf<List<ComicCacheEntry>>(emptyList()) }
    var novels by remember { mutableStateOf<List<NovelCacheEntry>>(emptyList()) }
    var confirmAll by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tick) {
        scanning = true
        val r = withContext(Dispatchers.IO) {
            CacheManager.scanComics(store) to CacheManager.scanNovels(store)
        }
        comics = r.first
        novels = r.second
        scanning = false
    }

    val comicBytes = comics.sumOf { it.bytes }
    val novelBytes = novels.sumOf { it.bytes }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 顶部栏：< 下载 + 统计 + 刷新/清空
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 8.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = onBack, shape = CircleShape) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("下载", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "漫画 ${comics.size} 本 · 小说 ${novels.size} 本 · ${fmtBytes(comicBytes + novelBytes)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (scanning) {
                CircularProgressIndicator(
                    Modifier.padding(end = 8.dp).size(18.dp),
                    strokeWidth = 2.dp,
                )
            } else {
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
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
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
                            isMiuix = isMiuix,
                            onCardClick = { onOpenComic(e.comic) },
                            onStatusClick = {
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
                            onDelete = {
                                comics = comics.filterNot { it.key == e.key }
                                scope.launch(Dispatchers.IO) { CacheManager.deleteComic(e) }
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
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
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
                            isMiuix = isMiuix,
                            onCardClick = { onOpenNovel(e.book) },
                            onStatusClick = { onOpenNovel(e.book) },
                            onDelete = {
                                novels = novels.filterNot { it.book.url == e.book.url }
                                scope.launch(Dispatchers.IO) { CacheManager.deleteNovel(store, e) }
                            },
                        )
                    }
                }
            }
        }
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
private fun EhDownloadCard(
    cover: String,
    title: String,
    author: String,
    subInfo: String,
    readProgress: Float,
    status: EhDownloadStatus,
    isMiuix: Boolean,
    onCardClick: () -> Unit,
    onStatusClick: () -> Unit,
    onDelete: () -> Unit,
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
        modifier = Modifier
            .fillMaxWidth()
            .height(122.dp)
            .clip(cardShape)
            .clickable(onClick = onCardClick),
    ) {
        Row(Modifier.fillMaxSize()) {
            // 左侧书封面
            BookCover(
                cover = cover,
                name = title,
                modifier = Modifier
                    .width(86.dp)
                    .fillMaxHeight()
                    .padding(8.dp),
                corner = 10.dp,
            )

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

                // 右上角轻量删除按钮
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                        .size(28.dp),
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "删除",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    )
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
