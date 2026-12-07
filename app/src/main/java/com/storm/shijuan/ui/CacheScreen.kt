package com.storm.shijuan.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.CacheManager
import com.storm.shijuan.data.ComicCacheEntry
import com.storm.shijuan.data.ComicDownloader
import com.storm.shijuan.data.NovelCacheEntry
import com.storm.shijuan.data.STATE_DONE
import com.storm.shijuan.data.STATE_PAUSED
import com.storm.shijuan.data.STATE_RUNNING
import com.storm.shijuan.data.Store
import com.storm.shijuan.data.TtsAssetManager
import com.storm.shijuan.data.TtsCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 缓存管理：本机到底存了什么、存全没存全、不要了怎么删。
 *
 * 每次进来（和每次点「重新检查」）都是真去读磁盘：数文件、验图片头、比对目录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CacheScreen(
    store: Store,
    onBack: () -> Unit,
    onOpenComic: (com.storm.shijuan.data.Comic) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(true) }
    var comics by remember { mutableStateOf<List<ComicCacheEntry>>(emptyList()) }
    var novels by remember { mutableStateOf<List<NovelCacheEntry>>(emptyList()) }
    var confirmAll by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    var localAssets by remember { mutableStateOf(TtsAssetManager.listAssets(ctx)) }
    var catalog by remember { mutableStateOf<TtsCatalog?>(null) }
    var fetchingCatalog by remember { mutableStateOf(false) }
    var catalogError by remember { mutableStateOf("") }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var downloadBytes by remember { mutableStateOf(0L) }
    var downloadTotal by remember { mutableStateOf(-1L) }

    val assetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) { TtsAssetManager.importFromUri(ctx, uri) }
                res.onSuccess { f ->
                    localAssets = TtsAssetManager.listAssets(ctx)
                    Toast.makeText(ctx, "已导入：${f.name}", Toast.LENGTH_SHORT).show()
                }.onFailure { e ->
                    Toast.makeText(ctx, "导入失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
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

    val comicBytes = comics.sumOf { it.bytes }
    val novelBytes = novels.sumOf { it.bytes }
    val dlRunning = ComicDownloader.tasks.filter { it.state == STATE_RUNNING }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = onBack, shape = CircleShape) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("缓存管理", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "漫画 ${comics.size} 本 · 小说 ${novels.size} 本 · 共约 ${fmtBytes(comicBytes + novelBytes)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { tick++ }, enabled = !scanning) {
                Icon(Icons.Rounded.Refresh, "重新检查", Modifier.size(20.dp))
            }
        }

        val ttsEnabled = store.isTtsExperimentalEnabled
        if (tab == 2 && !ttsEnabled) tab = 0

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("漫画 ${comics.size}", fontSize = 12.sp) })
            FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("小说 ${novels.size}", fontSize = 12.sp) })
            if (ttsEnabled) {
                FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text("资源管理", fontSize = 12.sp) })
            }
            Spacer(Modifier.weight(1f))
            if (scanning) {
                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
            } else {
                TextButton(onClick = { confirmAll = true }) { Text("全部清空", fontSize = 12.sp) }
            }
        }

        if (dlRunning.isNotEmpty()) {
            Text(
                "正在缓存：${dlRunning.joinToString("、") { it.comic.name.take(8) + " " + (it.percent * 100).toInt() + "%" }}",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        HorizontalDivider(Modifier.padding(top = 4.dp))

        if (tab == 0) {
            if (comics.isEmpty() && !scanning) {
                EmptyState(
                    "没有漫画缓存",
                    "在漫画详情页点「缓存整本」，下完断网也能看。",
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(comics, key = { it.key }) { e ->
                        ComicCacheCard(
                            entry = e,
                            onOpen = { onOpenComic(e.comic) },
                            onRepair = {
                                scope.launch(Dispatchers.IO) { CacheManager.repair(e) }
                                tick++
                            },
                            onDelete = {
                                comics = comics.filterNot { it.key == e.key }
                                scope.launch(Dispatchers.IO) { CacheManager.deleteComic(e) }
                            },
                            onPause = {
                                scope.launch(Dispatchers.IO) { ComicDownloader.pause(e.key) }
                                tick++
                            },
                            onResume = {
                                scope.launch(Dispatchers.IO) { ComicDownloader.resume(e.key) }
                                tick++
                            },
                        )
                    }
                }
            }
        } else if (tab == 1) {
            if (novels.isEmpty() && !scanning) {
                EmptyState(
                    "没有小说缓存",
                    "在书里读过的章节会自动存到本机，断网也能接着看。",
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(novels, key = { it.book.url }) { e ->
                        NovelCacheCard(
                            entry = e,
                            onDelete = {
                                novels = novels.filterNot { it.book.url == e.book.url }
                                scope.launch(Dispatchers.IO) { CacheManager.deleteNovel(store, e) }
                            },
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item {
                    Card(shape = RoundedCornerShape(14.dp)) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                "拾卷增值资源管理",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "下载离线 TTS 音色包与原生 .so 库，或从本地导入已下载的资源文件。",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text("下载完怎么用？", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "拾卷听书调用的是手机「系统 TTS 引擎」。下载完 .tar.bz2 音色包后：\n" +
                                            "1. 点击下方文件右侧「导出」保存到 Download/ShijuanTTS（或点「分享」发给 SherpaTTS / MultiTTS）；\n" +
                                            "2. 在 SherpaTTS / MultiTTS 等本地语音引擎中导入该音色包；\n" +
                                            "3. 点击「系统 TTS 设置」将其设为默认语音引擎，回到拾卷即可生效。",
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = {
                                        if (fetchingCatalog) return@Button
                                        fetchingCatalog = true
                                        catalogError = ""
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                TtsAssetManager.fetchCatalog(TtsAssetManager.DEFAULT_PAGES_URL)
                                            }
                                            fetchingCatalog = false
                                            res.onSuccess { catalog = it }
                                                .onFailure { catalogError = "拉取失败：${it.message}" }
                                        }
                                    },
                                    enabled = !fetchingCatalog,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(if (fetchingCatalog) "拉取中…" else "获取在线资源", fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (!TtsAssetManager.openSystemTtsSettings(ctx)) {
                                            Toast.makeText(ctx, "请前往系统设置 → 无障碍 → 文字转语音设置", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("系统 TTS 设置", fontSize = 12.sp)
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { assetPicker.launch(arrayOf("*/*")) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(Icons.Rounded.FileOpen, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("本地导入", fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        runCatching {
                                            ctx.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(TtsAssetManager.DEFAULT_PAGES_URL))
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("网页下载 .so", fontSize = 12.sp)
                                }
                            }
                            if (catalogError.isNotBlank()) {
                                Text(catalogError, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                if (localAssets.isNotEmpty()) {
                    item {
                        Text(
                            "本机已下载 / 导入（${localAssets.size} 个）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    items(localAssets, key = { it.absolutePath }) { file ->
                        Card(shape = RoundedCornerShape(12.dp)) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(file.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(fmtBytes(file.length()), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                TtsAssetManager.exportToDownloads(ctx, file)
                                            }
                                            res.onSuccess { path ->
                                                Toast.makeText(ctx, "已导出到：$path", Toast.LENGTH_LONG).show()
                                            }.onFailure { e ->
                                                Toast.makeText(ctx, "导出失败：${e.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text("导出", fontSize = 12.sp)
                                }
                                TextButton(
                                    onClick = {
                                        runCatching { TtsAssetManager.shareAsset(ctx, file) }
                                            .onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text("分享", fontSize = 12.sp)
                                }
                                IconButton(
                                    onClick = {
                                        file.delete()
                                        localAssets = TtsAssetManager.listAssets(ctx)
                                    },
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }

                catalog?.let { cat ->
                    val allItems = cat.voices + cat.libs
                    if (allItems.isNotEmpty()) {
                        item {
                            Text(
                                "在线增值下载列表（${allItems.size} 项）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        items(allItems, key = { it.id }) { item ->
                            val exists = localAssets.any { it.name == item.fileName }
                            val isBusy = downloadingId == item.id
                            Card(shape = RoundedCornerShape(12.dp)) {
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("${item.name} [${item.badge}]", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                            Text("${item.desc} · ${item.size}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        TextButton(
                                            onClick = {
                                                if (downloadingId != null) return@TextButton
                                                downloadingId = item.id
                                                downloadBytes = 0L
                                                downloadTotal = -1L
                                                scope.launch {
                                                    val res = withContext(Dispatchers.IO) {
                                                        TtsAssetManager.downloadAsset(ctx, item) { dl, total ->
                                                            scope.launch {
                                                                downloadBytes = dl
                                                                downloadTotal = total
                                                            }
                                                        }
                                                    }
                                                    downloadingId = null
                                                    res.onSuccess { f ->
                                                        localAssets = TtsAssetManager.listAssets(ctx)
                                                        Toast.makeText(ctx, "已下载：${f.name}", Toast.LENGTH_SHORT).show()
                                                    }.onFailure { e ->
                                                        Toast.makeText(ctx, "下载失败：${e.message}", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            enabled = downloadingId == null,
                                        ) {
                                            Text(
                                                when {
                                                    isBusy -> if (downloadTotal > 0) "${(downloadBytes * 100 / downloadTotal).toInt()}%" else "下载中…"
                                                    exists -> "重新下载"
                                                    else -> "下载"
                                                },
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                    if (isBusy) {
                                        Spacer(Modifier.height(6.dp))
                                        if (downloadTotal > 0) {
                                            val frac = (downloadBytes.toFloat() / downloadTotal.toFloat()).coerceIn(0f, 1f)
                                            AdaptiveLinearProgressIndicator(
                                                progress = { frac },
                                                modifier = Modifier.fillMaxWidth().height(5.dp),
                                            )
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                "${fmtBytes(downloadBytes)} / ${fmtBytes(downloadTotal)} · ${(frac * 100).toInt()}%",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth().height(5.dp),
                                            )
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                "已下载 ${fmtBytes(downloadBytes)}…",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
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

    if (confirmAll) {
        AdaptiveDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("清空全部缓存？") },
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
                    } else if (currentTab == 1) {
                        novels = emptyList()
                    } else {
                        localAssets.forEach { it.delete() }
                        localAssets = emptyList()
                    }
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            when (currentTab) {
                                0 -> CacheManager.clearComics()
                                1 -> CacheManager.clearNovels(store)
                                else -> TtsAssetManager.listAssets(ctx).forEach { it.delete() }
                            }
                        }
                        val r = withContext(Dispatchers.IO) {
                            CacheManager.scanComics(store) to CacheManager.scanNovels(store)
                        }
                        comics = r.first
                        novels = r.second
                        localAssets = TtsAssetManager.listAssets(ctx)
                    }
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun ComicCacheCard(
    entry: ComicCacheEntry,
    onOpen: () -> Unit,
    onRepair: () -> Unit,
    onDelete: () -> Unit,
    onPause: () -> Unit = {},
    onResume: () -> Unit = {},
) {
    val task = ComicDownloader.tasks.firstOrNull { it.key == entry.key }
    val running = task?.state == STATE_RUNNING
    val isPaused = task?.state == STATE_PAUSED
    Card(shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookCover(
                    cover = entry.comic.cover,
                    name = entry.comic.name,
                    modifier = Modifier.width(44.dp).aspectRatio(0.74f),
                    corner = 8.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        entry.comic.name.ifBlank { "本地缓存" },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${entry.cachedCount}/${entry.total} 话 · ${entry.pages} 张 · ${fmtBytes(entry.bytes)}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TinyTag(
                            entry.summary(),
                            color = if (entry.ok) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.tertiary,
                        )
                        if (entry.comic.sourceName.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                entry.comic.sourceName,
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, "删除缓存", Modifier.size(18.dp))
                }
            }

            if (task != null && (running || isPaused)) {
                Spacer(Modifier.height(8.dp))
                AdaptiveLinearProgressIndicator(
                    progress = { task.percent },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    if (running) "下载中 ${task.doneChapters}/${task.total} 话 · ${task.currentChapter.take(14)}"
                    else "已暂停 ${task.doneChapters}/${task.total} 话 · 点击继续下载",
                    fontSize = 10.sp,
                    color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpen) { Text("去看", fontSize = 12.sp) }
                if (running) {
                    OutlinedButton(
                        onClick = onPause,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("暂停", fontSize = 12.sp)
                    }
                } else if (isPaused) {
                    Button(
                        onClick = onResume,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("继续下载", fontSize = 12.sp)
                    }
                } else if (!entry.ok && entry.chapters.isNotEmpty()) {
                    TextButton(onClick = onRepair) {
                        Text(if (task?.state == STATE_DONE) "补齐缺的" else "重新检查补齐", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun NovelCacheCard(entry: NovelCacheEntry, onDelete: () -> Unit) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    entry.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${entry.cached}/${entry.total} 章 · 约 ${fmtBytes(entry.bytes)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TinyTag(
                        entry.summary(),
                        color = if (entry.ok) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.tertiary,
                    )
                    if (entry.book.sourceName.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            entry.book.sourceName,
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, "删除缓存", Modifier.size(18.dp))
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
