package com.storm.shijuan.ui.comic

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.network.Offline
import com.storm.shijuan.data.source.comic.*
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.ui.CoverCache
import com.storm.shijuan.ui.components.AdaptiveDialog
import com.storm.shijuan.ui.components.BookCover
import com.storm.shijuan.ui.components.FinishedDateDialog
import com.storm.shijuan.ui.components.TinyTag
import com.storm.shijuan.ui.theme.PrismMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface ComicTocRefreshState {
    data object Loading : ComicTocRefreshState
    data class Updated(val delta: Int, val total: Int) : ComicTocRefreshState
    data class UpToDate(val total: Int) : ComicTocRefreshState
    data class Error(val message: String) : ComicTocRefreshState
}


@Composable
fun ComicDetailScreen(
    comic: Comic,
    store: Store,
    onBack: () -> Unit,
    onRead: (Comic, List<ComicChapter>, Int, Int) -> Unit = { _, _, _, _ -> },
    onShelfChanged: () -> Unit = {},
    onSearchSimilar: ((String) -> Unit)? = null,
) {
    var full by remember(comic.url) { mutableStateOf(comic) }
    var chapters by remember(comic.url) { mutableStateOf<List<ComicChapter>>(emptyList()) }
    var loading by remember(comic.url) { mutableStateOf(true) }
    var error by remember(comic.url) { mutableStateOf("") }
    var offlineNote by remember(comic.url) { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var shelfTick by remember { mutableStateOf(0) }
    var cacheDialog by remember { mutableStateOf(false) }
    var chapterPicker by remember { mutableStateOf(false) }
    var selectedChapters by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var orderAscending by remember(comic.url) { mutableStateOf(true) }
    var expandedIntro by remember(comic.url) { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(comic.url, tick) {
        loading = true
        error = ""
        offlineNote = ""
        // 先把本地目录摆出来：断网、站点抽风都能马上点进去看存过的话
        val local = withContext(Dispatchers.IO) { ComicDownloader.localChapters(comic) }
        if (local.isNotEmpty()) {
            chapters = local
            loading = false
        }
        if (!Offline.isOnline(ctx)) {
            if (local.isEmpty()) {
                error = "离线模式：这本还没缓存过，联网后再试"
            } else {
                offlineNote = "离线模式，使用本地已存目录"
            }
            loading = false
            return@LaunchedEffect
        }
        runCatching {
            withContext(Dispatchers.IO) {
                ComicRepo.detailAndChaptersWithFallback(comic)
            }
        }.onSuccess { (d, c, switched) ->
            full = d
            store.updateComicMetadata(d)
            if (c.isNotEmpty()) {
                chapters = c
                if (store.inComicShelf(d)) {
                    withContext(Dispatchers.IO) {
                        ComicDownloader.saveChapters(d, c)
                        CoverCache.ensureCached(ctx, d.cover)
                    }
                }
                error = ""
                offlineNote = if (switched) {
                    "原源「${comic.sourceName.ifBlank { comic.sourceId }}」暂无目录，已自动切换至「${d.sourceName}」"
                } else {
                    ""
                }
            } else if (local.isEmpty()) {
                error = "没解析到话数，可能站点结构变了"
            } else {
                offlineNote = "站点这次没给出目录，先用本地存下来的话数"
            }
        }.onFailure {
            if (local.isEmpty()) {
                error = it.message ?: "加载失败"
            } else {
                offlineNote = "网络没通，先用本地存下来的话数"
            }
        }
        loading = false
    }

    // 哪几话本地真的有图（离线能直接看）
    val cachedSet = remember(full.url, chapters.size, tick) {
        runCatching { ComicDownloader.cachedChapters(full) }.getOrDefault(emptySet())
    }

    val record = remember(full.url, chapters.size, tick) { store.comicRecordOf(full) ?: store.comicRecordOf(comic) }
    val startIdx = run {
        val base = (record?.chapterIndex ?: 0).coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
        // 离线时上次看到的那话要是没存过，就近落到已缓存的话上，别点进去空欢喜
        if (Offline.isOnline(ctx) || cachedSet.isEmpty() || base in cachedSet) base
        else cachedSet.filter { it <= base }.maxOrNull() ?: cachedSet.min()
    }

    val displayChapters = remember(chapters, orderAscending) {
        if (orderAscending) chapters else chapters.asReversed()
    }

    val finishedComicRec = remember(full.url, comic.url, store.finishedTick) {
        store.finishedRecordOf(full.url, isComic = true)
            ?: store.finishedRecordOf(comic.url, isComic = true)
    }
    var showFinishedComicDialog by remember { mutableStateOf(false) }
    if (showFinishedComicDialog) {
        FinishedDateDialog(
            title = full.name,
            initialDate = finishedComicRec?.finishedDate.orEmpty(),
            alreadyFinished = finishedComicRec != null,
            onDismiss = { showFinishedComicDialog = false },
            onConfirm = { pickedDate ->
                store.markComicFinished(full, pickedDate)
                android.widget.Toast.makeText(ctx, "已记录读完日期：$pickedDate", android.widget.Toast.LENGTH_SHORT).show()
            },
            onUnmark = {
                finishedComicRec?.let { store.unmarkFinishedByKey(it.key) }
                store.unmarkFinished(full.url, isComic = true)
                store.unmarkFinished(comic.url, isComic = true)
                android.widget.Toast.makeText(ctx, "已取消已读完标记", android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }

    var tocRefreshState by remember(comic.url) { mutableStateOf<ComicTocRefreshState?>(null) }
    var tocRefreshJob by remember(comic.url) { mutableStateOf<Job?>(null) }

    fun startTocRefresh() {
        tocRefreshJob?.cancel()
        if (!Offline.isOnline(ctx)) {
            tocRefreshState = ComicTocRefreshState.Error("当前处于离线模式，联网后再试")
            return
        }
        tocRefreshState = ComicTocRefreshState.Loading
        val target = full
        val currentChaptersCount = chapters.size
        tocRefreshJob = scope.launch {
            try {
                val oldCount = if (currentChaptersCount > 0) {
                    currentChaptersCount
                } else {
                    withContext(Dispatchers.IO) { ComicDownloader.localChapters(target).size }
                }
                val (updated, newChapters, switched) = withContext(Dispatchers.IO) {
                    Net.evictPageCacheForUrl(target.url)
                    Net.withForceRefresh {
                        ComicRepo.detailAndChaptersWithFallback(target)
                    }
                }
                if (newChapters.isEmpty()) {
                    tocRefreshState = ComicTocRefreshState.Error("未获取到章节目录，请稍后重试")
                    return@launch
                }
                full = updated
                store.updateComicMetadata(updated)
                chapters = newChapters
                error = ""
                offlineNote = if (switched) {
                    "原源「${comic.sourceName.ifBlank { comic.sourceId }}」暂无目录，已自动切换至「${updated.sourceName}」"
                } else {
                    ""
                }
                withContext(Dispatchers.IO) {
                    ComicDownloader.saveChapters(updated, newChapters)
                    if (store.inComicShelf(updated)) {
                        CoverCache.ensureCached(ctx, updated.cover)
                    }
                }
                val delta = newChapters.size - oldCount
                tocRefreshState = if (delta > 0) {
                    ComicTocRefreshState.Updated(delta = delta, total = newChapters.size)
                } else {
                    ComicTocRefreshState.UpToDate(total = newChapters.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val friendly = Net.friendlyError(t).ifBlank { t.message ?: "网络异常，请稍后重试" }
                tocRefreshState = ComicTocRefreshState.Error(friendly)
            }
        }
    }

    tocRefreshState?.let { state ->
        AdaptiveDialog(
            onDismissRequest = {
                tocRefreshJob?.cancel()
                tocRefreshJob = null
                tocRefreshState = null
            },
            title = {
                Text(
                    text = when (state) {
                        ComicTocRefreshState.Loading -> "正在更新目录…"
                        is ComicTocRefreshState.Updated -> "目录已更新"
                        is ComicTocRefreshState.UpToDate -> "目录已是最新"
                        is ComicTocRefreshState.Error -> "更新目录失败"
                    },
                )
            },
            text = {
                when (state) {
                    ComicTocRefreshState.Loading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "正在从源站拉取最新话数，请稍候",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    is ComicTocRefreshState.Updated -> {
                        Text(
                            text = "更新了 ${state.delta} 话（当前共 ${state.total} 话）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is ComicTocRefreshState.UpToDate -> {
                        Text(
                            text = "暂无新话更新（当前共 ${state.total} 话）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is ComicTocRefreshState.Error -> {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                when (state) {
                    ComicTocRefreshState.Loading -> Unit
                    is ComicTocRefreshState.Updated, is ComicTocRefreshState.UpToDate -> {
                        TextButton(onClick = { tocRefreshState = null }) {
                            Text("好的")
                        }
                    }
                    is ComicTocRefreshState.Error -> {
                        TextButton(onClick = { startTocRefresh() }) {
                            Text("重试")
                        }
                    }
                }
            },
            dismissButton = {
                when (state) {
                    ComicTocRefreshState.Loading -> {
                        TextButton(
                            onClick = {
                                tocRefreshJob?.cancel()
                                tocRefreshJob = null
                                tocRefreshState = null
                            },
                        ) {
                            Text("取消")
                        }
                    }
                    is ComicTocRefreshState.Error -> {
                        TextButton(onClick = { tocRefreshState = null }) {
                            Text("关闭")
                        }
                    }
                    is ComicTocRefreshState.Updated, is ComicTocRefreshState.UpToDate -> Unit
                }
            },
        )
    }

    val nyBgActive = com.storm.shijuan.ui.components.LocalNewYear2027BgActive.current
    Box(
        Modifier
            .fillMaxSize()
            .background(if (nyBgActive) Color.Transparent else MaterialTheme.colorScheme.background),
    ) {
        LazyColumn(
            contentPadding = PaddingValues(bottom = 32.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Box {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilledTonalIconButton(onClick = onBack, shape = CircleShape) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                        }
                        Spacer(Modifier.weight(1f))
                        FilledTonalIconButton(
                            onClick = { showFinishedComicDialog = true },
                            shape = CircleShape,
                        ) {
                            Icon(
                                imageVector = if (finishedComicRec != null) {
                                    androidx.compose.material.icons.Icons.Rounded.CheckCircle
                                } else {
                                    androidx.compose.material.icons.Icons.Rounded.TaskAlt
                                },
                                contentDescription = if (finishedComicRec != null) "编辑读完日期" else "标记已读完",
                                tint = if (finishedComicRec != null) Color(0xFFD49B35) else LocalContentColor.current,
                            )
                        }
                        FilledTonalIconButton(
                            onClick = { startTocRefresh() },
                            enabled = tocRefreshState !is ComicTocRefreshState.Loading,
                            shape = CircleShape,
                        ) {
                            Icon(Icons.Rounded.Refresh, "更新目录")
                        }
                        FilledTonalIconButton(
                            onClick = {
                                val shareText = com.storm.shijuan.data.core.ShijuanDeepLink.buildComicShareText(full)
                                val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_SUBJECT, "分享漫画《${full.name}》")
                                    putExtra(android.content.Intent.EXTRA_TEXT, shareText)
                                }
                                runCatching {
                                    ctx.startActivity(android.content.Intent.createChooser(sendIntent, "分享漫画《${full.name}》"))
                                }.onFailure {
                                    android.widget.Toast.makeText(ctx, "无法调起分享面板", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = CircleShape,
                        ) {
                            Icon(Icons.Rounded.Share, "分享拾卷专属链接")
                        }
                    }
                }
            }
            item {
                val inShelf = remember(full.url, shelfTick) { store.inComicShelf(full) }
                Row(Modifier.padding(horizontal = 18.dp)) {
                    BookCover(
                        cover = full.cover,
                        name = full.name,
                        modifier = Modifier
                            .width(112.dp)
                            .aspectRatio(0.72f)
                            .offset(y = (-46).dp),
                        corner = 12.dp,
                        finished = finishedComicRec != null,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).padding(top = 6.dp)) {
                        Text(full.name, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            listOfNotNull(
                                full.author.ifBlank { null },
                                full.status.ifBlank { null },
                                if (chapters.isNotEmpty()) "共 ${chapters.size} 话" else null,
                            ).joinToString("  "),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (full.latest.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "最新：${full.latest}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (finishedComicRec != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "已读完 · ${finishedComicRec.finishedDate}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFD49B35),
                                modifier = Modifier.clickable { showFinishedComicDialog = true },
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { if (chapters.isNotEmpty()) onRead(full, chapters, startIdx, record?.pageIndex ?: 0) },
                            enabled = chapters.isNotEmpty(),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                when {
                                    record != null && record.chapterName.isNotBlank() ->
                                        "继续看 ${record.chapterName.take(10)}"
                                    chapters.isNotEmpty() -> "从第 1 话开始"
                                    loading -> "加载中…"
                                    else -> "暂无内容"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        val dlTask = ComicDownloader.tasks.firstOrNull { it.key == ComicDownloader.keyOf(full) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (full.sourceId != "jm") {
                                OutlinedButton(
                                    onClick = {
                                        if (inShelf) {
                                            store.removeComicFromShelf(full)
                                        } else {
                                            store.addComicToShelf(full)
                                            val snapshot = full
                                            val chSnapshot = chapters
                                            scope.launch(Dispatchers.IO) {
                                                if (chSnapshot.isNotEmpty()) {
                                                    ComicDownloader.saveChapters(snapshot, chSnapshot)
                                                }
                                                CoverCache.ensureCached(ctx, snapshot.cover)
                                            }
                                        }
                                        shelfTick++
                                        onShelfChanged()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        if (inShelf) "已加入书架" else "加入书架",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    when {
                                        dlTask?.state == STATE_RUNNING -> ComicDownloader.pause(dlTask.key)
                                        dlTask?.state == STATE_PAUSED || dlTask?.state == STATE_ERROR -> ComicDownloader.resume(dlTask.key)
                                        else -> cacheDialog = true
                                    }
                                },
                                enabled = chapters.isNotEmpty() && !loading && Offline.isOnline(ctx),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                val online = Offline.isOnline(ctx)
                                val label = when {
                                    !online -> "离线不能缓存"
                                    else -> when (dlTask?.state) {
                                        STATE_RUNNING -> {
                                            val spd = if (dlTask.speedFormatted.isNotBlank()) " (${dlTask.speedFormatted})" else ""
                                            "暂停 ${dlTask.doneChapters}/${dlTask.total}$spd"
                                        }
                                        STATE_PAUSED -> "继续缓存"
                                        STATE_ERROR -> "重试缓存"
                                        else -> "缓存"
                                    }
                                }
                                if (dlTask?.state == STATE_RUNNING) {
                                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text(
                                    label,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            if (full.intro.isNotBlank()) {
                item {
                    var introHasOverflow by remember(comic.url, full.intro) { mutableStateOf(false) }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                            .animateContentSize(animationSpec = PrismMotion.ContentSizeSpring),
                    ) {
                        Text("简介", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            full.intro,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (expandedIntro) 40 else 3,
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
            item {
                Row(
                    Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("话数", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    Text("${chapters.size}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    TextButton(
                        onClick = { orderAscending = !orderAscending },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (orderAscending) "正序" else "倒序", fontSize = 12.sp)
                    }
                }
            }
            if (offlineNote.isNotBlank()) {
                item {
                    Text(
                        offlineNote,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    )
                }
            }
            item {
                if (cacheDialog) AdaptiveDialog(
                    onDismissRequest = { cacheDialog = false },
                    title = { Text("选择缓存方式") },
                    text = { Text("分卷下载可勾选或取消勾选章节（取消已缓存话数会删除本地缓存），全卷下载全部章节，更新下载只下载最新一话。") },
                    confirmButton = {
                        Column {
                            TextButton(onClick = { cacheDialog = false; ComicDownloader.start(full, chapters, force = true) }) { Text("全卷下载") }
                            TextButton(onClick = { cacheDialog = false; selectedChapters = cachedSet; chapterPicker = true }) { Text("分卷下载") }
                            TextButton(onClick = { cacheDialog = false; if (!ComicDownloader.startLatestIfMissing(full, chapters)) android.widget.Toast.makeText(ctx, "最新一话已经缓存，没有更新", android.widget.Toast.LENGTH_SHORT).show() }) { Text("更新下载") }
                        }
                    },
                )
                if (chapterPicker) AdaptiveDialog(
                    onDismissRequest = { chapterPicker = false },
                    title = { Text("选择章节（已缓存 ${cachedSet.size} 话）") },
                    text = {
                        LazyColumn(Modifier.heightIn(max = 480.dp)) {
                            items(chapters) { ch ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selectedChapters = if (ch.index in selectedChapters) selectedChapters - ch.index else selectedChapters + ch.index
                                    },
                                ) {
                                    Checkbox(
                                        checked = ch.index in selectedChapters,
                                        onCheckedChange = { checked ->
                                            selectedChapters = if (checked) selectedChapters + ch.index else selectedChapters - ch.index
                                        },
                                    )
                                    Text(ch.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            chapterPicker = false
                            val toDelete = cachedSet - selectedChapters
                            val toDownload = selectedChapters - cachedSet
                            if (toDelete.isNotEmpty()) {
                                ComicDownloader.deleteChapters(full, toDelete)
                                tick++
                            }
                            if (toDownload.isNotEmpty()) {
                                ComicDownloader.startSelected(full, chapters.filter { it.index in toDownload })
                            }
                            if (toDelete.isNotEmpty() && toDownload.isEmpty()) {
                                android.widget.Toast.makeText(ctx, "已删除 ${toDelete.size} 话本地缓存", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("确认") }
                    },
                    dismissButton = { TextButton(onClick = { chapterPicker = false }) { Text("取消") } },
                )
            }
            if (error.isNotBlank()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = { tick++ },
                            ) { Text("重试") }
                            if (onSearchSimilar != null) {
                                Button(
                                    onClick = { onSearchSimilar(comic.name) },
                                ) {
                                    Text("在其他源搜索")
                                }
                            }
                        }
                    }
                }
            }
            items(displayChapters.size, key = { idx -> "${displayChapters[idx].url}_${displayChapters[idx].index}" }) { idx ->
                val ch = displayChapters[idx]
                val cur = ch.index == startIdx && record != null
                val saved = ch.index in cachedSet
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            val online = Offline.isOnline(ctx)
                            if (!online && !saved) {
                                android.widget.Toast.makeText(
                                    ctx,
                                    "离线模式：这一话没缓存过，联网后再看",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                onRead(full, chapters, ch.index, if (ch.index == record?.chapterIndex) record.pageIndex else 0)
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ch.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (cur) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.weight(1f))
                    if (saved) {
                        Text(
                            "已存",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    if (cur) TinyTag("看到这")
                }
            }
        }
    }
}

/* ──────────────────────────── 漫画阅读器 ──────────────────────────── */

