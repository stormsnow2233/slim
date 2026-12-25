package com.storm.shijuan.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import com.storm.shijuan.data.Comic
import kotlin.math.roundToInt
import com.storm.shijuan.data.ComicChapter
import com.storm.shijuan.data.ComicHit
import com.storm.shijuan.data.ComicDownloader
import com.storm.shijuan.data.ComicRepo
import com.storm.shijuan.data.DownloadTask
import com.storm.shijuan.data.Offline
import com.storm.shijuan.data.PAGE_MODE_CURL
import com.storm.shijuan.data.PAGE_MODE_MANGA
import com.storm.shijuan.data.PAGE_MODE_SLIDE
import com.storm.shijuan.data.ReadingStatsStore
import com.storm.shijuan.data.STATE_DONE
import com.storm.shijuan.data.STATE_ERROR
import com.storm.shijuan.data.STATE_PAUSED
import com.storm.shijuan.data.STATE_RUNNING
import com.storm.shijuan.data.ShelfUpdateManager
import com.storm.shijuan.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext


/** 漫画界面状态容器：页面切换/进入阅读器返回后保留搜索词、选源和列表结果，避免搜索后打开漫画返回时掉回书架或清空结果 */
class ComicSearchState {
    var query by mutableStateOf("")
    var list by mutableStateOf<List<Comic>>(emptyList())
    var hits by mutableStateOf<List<ComicHit>>(emptyList())
    var fromRank by mutableStateOf(true)
    var picked by mutableStateOf("all")
    var tab by mutableIntStateOf(0)
    var searchToken by mutableIntStateOf(0)
    var error by mutableStateOf("")
    var tick by mutableIntStateOf(0)
    var rankLoaded by mutableStateOf(false)
    var lastRankTick by mutableIntStateOf(-1)
    val gridState = androidx.compose.foundation.lazy.grid.LazyGridState()
}

/* ──────────────────────────── 漫画首页 ──────────────────────────── */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComicScreen(
    store: Store,
    onOpen: (Comic) -> Unit,
    onOpenDrawer: () -> Unit = {},
    offline: Boolean = false,
    onOpenCache: () -> Unit = {},
    state: ComicSearchState = remember { ComicSearchState() },
) {
    var query by state::query
    var list by state::list
    var hits by state::hits
    var fromRank by state::fromRank
    var picked by state::picked
    var tab by state::tab
    var searchToken by state::searchToken
    var error by state::error
    var tick by state::tick
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX

    val records = remember(tick, store.comicTick) {
        store.comicRecords().filter { it.comic.sourceId != "jm" }
    }

    // 顶部三个入口：探索 / 书架 / 缓存
    var shelfTick by remember { mutableStateOf(0) }
    val shelfList = remember(tab, shelfTick, store.comicTick) {
        store.comicShelf().filter { it.sourceId != "jm" }
    }
    val dlTasks = ComicDownloader.tasks
    // 首次进入优先渲染本地缓存榜单（0 秒出内容），后台静默刷新
    val cachedHits = remember { store.cachedComicHits() }
    if (hits.isEmpty() && cachedHits.isNotEmpty()) {
        hits = cachedHits
        list = ComicRepo.merge(cachedHits)
        fromRank = true
    }
    // 封面补全的触发器：列表先出来，封面随后一批批填上
    var coverToken by remember { mutableStateOf(0) }

    LaunchedEffect(tick, query.isNotBlank()) {
        if (offline) return@LaunchedEffect
        if (query.isNotBlank()) return@LaunchedEffect
        if (state.rankLoaded && tick == state.lastRankTick && hits.isNotEmpty()) return@LaunchedEffect
        state.lastRankTick = tick
        if (hits.isEmpty()) loading = true
        error = ""
        val activeSources = ComicRepo.sources
        coroutineScope {
            activeSources.forEach { src ->
                launch(Dispatchers.IO) {
                    val t0 = System.currentTimeMillis()
                    val hit = runCatching {
                        val future = ComicRepo.pool.submit(java.util.concurrent.Callable { src.home() })
                        runCatching { future.get(15, java.util.concurrent.TimeUnit.SECONDS) }.getOrElse {
                            future.cancel(true)
                            emptyList()
                        }
                    }.fold(
                        onSuccess = { clist ->
                            if (clist.isEmpty()) {
                                ComicHit(src.id, src.name, emptyList(), false, System.currentTimeMillis() - t0, "无数据")
                            } else {
                                ComicHit(src.id, src.name, clist, true, System.currentTimeMillis() - t0)
                            }
                        },
                        onFailure = {
                            ComicHit(src.id, src.name, emptyList(), false, System.currentTimeMillis() - t0, it.message ?: "失败")
                        },
                    )
                    withContext(Dispatchers.Main) {
                        // 谁先回谁先上！增量刷新列表，无需等待其它慢源
                        hits = (hits.filterNot { it.sourceId == hit.sourceId } + hit)
                        list = ComicRepo.merge(hits)
                        fromRank = true
                        loading = false
                        if (hit.ok && hit.list.isNotEmpty()) {
                            store.saveComicHits(hits)
                            coverToken++
                        }
                    }
                }
            }
        }
        if (list.isNotEmpty()) state.rankLoaded = true
        if (list.isEmpty()) error = "榜单没解析出内容，换个时间再试"
        loading = false
    }

    // 搜索触发：用 searchToken 驱动（复用状态容器里的 gridState，详情页返回时保持滚动位置不回顶）
    val gridState = state.gridState
    LaunchedEffect(searchToken) {
        val kw = query.trim()
        if (searchToken == 0) return@LaunchedEffect
        if (kw.isEmpty()) return@LaunchedEffect
        val myToken = searchToken
        val myTag = "comic_search_$myToken"
        if (myToken > 1) ComicRepo.cancelSearch("comic_search_${myToken - 1}")
        loading = true
        error = ""
        gridState.scrollToItem(0)
        hits = emptyList()
        list = emptyList()
        fromRank = false
        val allSources = ComicRepo.sources.map { it.id }
        try {
            withContext(Dispatchers.IO) {
                ComicRepo.searchAll(kw, allSources, tag = myTag) { hit ->
                    // 增量流式渲染：任一源出结果立刻呈现在屏幕上，且防旧搜索覆盖新结果
                    scope.launch(Dispatchers.Main) {
                        if (searchToken != myToken) return@launch
                        val updatedHits = hits.filterNot { it.sourceId == hit.sourceId } + hit
                        hits = updatedHits
                        val merged = ComicRepo.merge(updatedHits, kw)
                        list = merged
                        if (merged.isNotEmpty()) {
                            loading = false
                            coverToken++
                        }
                    }
                }
            }
            if (searchToken == myToken) {
                loading = false
                if (list.isEmpty()) {
                    error = if (hits.all { !it.ok }) "几个源都连不上，检查一下网络" else "没搜到「$kw」，换个关键词"
                }
                coverToken++
            }
        } finally {
            ComicRepo.cancelSearch(myTag)
            if (searchToken == myToken) loading = false
        }
    }

    // 封面按源并发补，补好一个就地刷新，不影响已经显示出来的列表
    LaunchedEffect(coverToken) {
        if (coverToken == 0) return@LaunchedEffect
        val snapshot = hits
        val pend = snapshot.filter { it.ok && it.list.any { c -> c.cover.isBlank() } }
        if (pend.isEmpty()) return@LaunchedEffect
        coroutineScope {
            pend.forEach { h ->
                launch(Dispatchers.IO) {
                    val src = ComicRepo.byIdOrNull(h.sourceId) ?: return@launch
                    val future = ComicRepo.pool.submit(java.util.concurrent.Callable { src.fillCovers(h.list) })
                    val got = runCatching { future.get(15, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()
                    if (got != null && got.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            val updated = h.copy(list = got)
                            val nextHits = hits.map { if (it.sourceId == updated.sourceId) updated else it }
                            hits = nextHits
                            list = ComicRepo.merge(nextHits, query)
                            if (query.isBlank()) store.saveComicHits(nextHits)
                        }
                    }
                }
            }
        }
    }

    // 当前选中源要展示的列表（支持智能相关度排序）
    val shown = remember(hits, picked, query) {
        if (picked == "all") ComicRepo.merge(hits, query)
        else hits.firstOrNull { it.sourceId == picked }?.list ?: emptyList()
    }

    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DrawerButton(onClick = onOpenDrawer)
            Spacer(Modifier.width(10.dp))
            Text(
                "漫画",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(6.dp))

        run {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜漫画名，回车开始") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                singleLine = true,
                shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    searchToken++
                }),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (query.isNotBlank()) {
                            IconButton(onClick = {
                                query = ""
                                error = ""
                                tick++
                            }) {
                                Icon(Icons.Rounded.Delete, "清除", Modifier.size(18.dp))
                            }
                        }
                        IconButton(onClick = { searchToken++ }) {
                            Icon(Icons.Rounded.Search, "搜索", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isMiuix) {
                top.yukonga.miuix.kmp.basic.SmallTitle(
                    text = if (fromRank) "热门榜" else "搜索结果",
                    insideMargin = PaddingValues(0.dp),
                )
            } else {
                Text(
                    if (fromRank) "热门榜" else "搜索结果",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (loading) "加载中…" else "${shown.size} 部",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                if (query.isBlank()) tick++ else searchToken++
            }) {
                Icon(Icons.Rounded.Refresh, "刷新", Modifier.size(19.dp))
            }
        }

        if (store.isDevModeEnabled) {
            var showComicDevLog by remember { mutableStateOf(false) }
            val devLogCtx = LocalContext.current
            Surface(
                shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp),
                color = if (isPrism) prismCardColor() else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "开发者 漫画源详情 (${hits.size}/${ComicRepo.sources.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { showComicDevLog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) { Text("完整日志", fontSize = 12.sp) }
                    }
                    val hitMap = hits.associateBy { it.sourceId }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        ComicRepo.sources.forEach { src ->
                            val h = hitMap[src.id]
                            val txt = when {
                                h == null -> if (loading) "请求中…" else "未触发"
                                h.ok -> "成功 ${h.list.size}部 ${h.ms}ms"
                                else -> "失败 ${h.ms}ms ${h.error}"
                            }
                            val col = when {
                                h == null -> MaterialTheme.colorScheme.onSurfaceVariant
                                h.ok -> Color(0xFF4C7A54)
                                else -> MaterialTheme.colorScheme.error
                            }
                            Text(
                                "${src.name}: $txt",
                                fontSize = 11.sp,
                                color = col,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (showComicDevLog) {
                val rev = com.storm.shijuan.data.DevLog.revision
                val logLines = remember(rev) { com.storm.shijuan.data.DevLog.entries() }
                AdaptiveDialog(
                    onDismissRequest = { showComicDevLog = false },
                    title = { Text("完整运行日志 (${logLines.size} 条)", fontSize = 16.sp) },
                    text = {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 380.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                if (logLines.isEmpty()) "暂无日志" else logLines.joinToString("\n"),
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showComicDevLog = false }) { Text("关闭") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { com.storm.shijuan.data.DevLog.clear() }) { Text("清空") }
                            TextButton(onClick = {
                                copyTextToClipboard(devLogCtx, com.storm.shijuan.data.DevLog.dumpText(), "拾卷日志")
                            }) { Text("复制") }
                        }
                    },
                )
            }
        }



        if (error.isNotBlank() && shown.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { if (query.isBlank()) tick++ else searchToken++ },
                    ) {
                        Text("重试")
                    }
                }
            }
        }

        if (loading && shown.isEmpty() && error.isBlank()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                SlimLoadingIndicator(message = "正在加载漫画…")
            }
        } else {
            LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            state = gridState,
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            if (fromRank && records.isNotEmpty()) {
                item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "继续看",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(records, key = { it.comic.url }) { rec ->
                                Column(
                                    Modifier.width(78.dp).clickable {
                                        onOpen(rec.comic)
                                    }
                                ) {
                                    BookCover(
                                        cover = rec.comic.cover,
                                        name = rec.comic.name,
                                        modifier = Modifier.fillMaxWidth().aspectRatio(0.74f),
                                        corner = 9.dp,
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    Text(
                                        rec.comic.name,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        rec.chapterName,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    }
                }
            }

            itemsIndexed(shown, key = { _, c -> c.url }) { i, c ->
                val comicItem: @Composable () -> Unit = {
                Column(
                    Modifier.clickable { onOpen(c) }
                        .then(if (isMiuix) Modifier.padding(8.dp) else Modifier)
                ) {
                    BookCover(
                        cover = c.cover,
                        name = c.name,
                        modifier = Modifier.fillMaxWidth().aspectRatio(0.74f),
                        corner = 10.dp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        c.name,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (c.author.isNotBlank()) {
                        Text(
                            "作者：${c.author}",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (c.latest.isNotBlank()) {
                        Text(
                            c.latest,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (picked == "all") {
                        Text(
                            c.sourceName,
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                            maxLines = 1,
                        )
                    }
                }
                }
                if (isMiuix) {
                    top.yukonga.miuix.kmp.basic.Card(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                    ) { comicItem() }
                } else {
                    comicItem()
                }
            }
        }
        }
    }
}

/* ──────────────────── 漫画书架 ──────────────────── */

@Composable
private fun ComicShelfGrid(
    items: List<Comic>,
    store: Store,
    onOpen: (Comic) -> Unit,
    onChanged: () -> Unit,
    offline: Boolean = false,
) {
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (offline) "离线模式：没有缓存过的漫画" else "漫画书架还空着",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (offline) "联网后进漫画详情页点「缓存整本」，下载完断网也能看"
                    else "在详情页点「加入书架」，看过的也会自动进这里",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(items, key = { _, c -> c.sourceId + c.url }) { _, c ->
            val cached = remember(c.url) { ComicDownloader.cachedChapters(c).size }
            Column(Modifier.clickable { onOpen(c) }) {
                Box {
                    BookCover(
                        cover = c.cover,
                        name = c.name,
                        modifier = Modifier.fillMaxWidth().aspectRatio(0.74f),
                        corner = 10.dp,
                    )
                    if (cached > 0) {
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(5.dp)
                                .background(Color(0xCC000000), RoundedCornerShape(6.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Text("已存 $cached", fontSize = 9.sp, color = Color.White)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    c.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        c.sourceName,
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    Text(
                        "移出",
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable {
                            store.removeComicFromShelf(c)
                            onChanged()
                        },
                    )
                }
            }
        }
    }
}

/* ──────────────────── 缓存下载管理 ──────────────────── */

@Composable
private fun DownloadPanel(
    tasks: List<DownloadTask>,
    onOpenComic: (Comic) -> Unit,
    onOpenCache: () -> Unit = {},
) {
    if (tasks.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("还没有缓存任务", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text(
                    "进漫画详情页，右上角 ⋮ → 缓存整本",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(onClick = onOpenCache) { Text("下载管理", fontSize = 12.sp) }
            }
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            OutlinedButton(
                onClick = onOpenCache,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("下载管理 (占用 / 进度 / 删除)", fontSize = 12.sp)
            }
        }
        items(tasks, key = { it.key }) { t ->
            val isPrismCard = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
            Card(
                shape = if (isPrismCard) prismShape(16.dp) else RoundedCornerShape(14.dp),
                colors = if (isPrismCard) CardDefaults.cardColors(containerColor = prismCardColor()) else CardDefaults.cardColors(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BookCover(
                            cover = t.comic.cover,
                            name = t.comic.name,
                            modifier = Modifier.width(46.dp).aspectRatio(0.74f),
                            corner = 8.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.comic.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when (t.state) {
                                    STATE_RUNNING -> {
                                        val spd = if (t.speedFormatted.isNotBlank()) "  ${t.speedFormatted}" else ""
                                        "${t.currentChapter.ifBlank { "准备中…" }}$spd"
                                    }
                                    STATE_PAUSED -> "已暂停"
                                    STATE_DONE -> "已缓存完 ${t.pagesDone} 张"
                                    STATE_ERROR -> t.error.ifBlank { "出错了" }
                                    else -> "等待中"
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        when (t.state) {
                            STATE_RUNNING -> TextButton(onClick = { ComicDownloader.pause(t.key) }) { Text("暂停", fontSize = 12.sp) }
                            STATE_PAUSED, STATE_ERROR -> TextButton(onClick = { ComicDownloader.resume(t.key) }) { Text("继续", fontSize = 12.sp) }
                            STATE_DONE -> TextButton(onClick = { onOpenComic(t.comic) }) { Text("去看", fontSize = 12.sp) }
                        }
                        IconButton(onClick = { ComicDownloader.remove(t.key) }) {
                            Icon(Icons.Rounded.Delete, "删除", Modifier.size(18.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    AdaptiveLinearProgressIndicator(
                        progress = { t.percent },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                    )
                    Spacer(Modifier.height(5.dp))
                    Row {
                        Text(
                            "${t.doneChapters}/${t.total} 话  ${t.pagesDone} 张" +
                                (if (t.bytes > 0) "  ${fmtSize(t.bytes)}" else "") +
                                (if (t.speedFormatted.isNotBlank()) "  ${t.speedFormatted}" else ""),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        Text("${(t.percent * 100).toInt()}%", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun fmtSize(b: Long): String = when {
    b >= 1024L * 1024 * 1024 -> "%.1fG".format(b / 1024.0 / 1024 / 1024)
    b >= 1024L * 1024 -> "%.1fM".format(b / 1024.0 / 1024)
    b >= 1024 -> "%.0fK".format(b / 1024.0)
    else -> "${b}B"
}

/* ──────────────────────────── 漫画详情 ──────────────────────────── */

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
                    val rec = store.comicRecordOf(d) ?: store.comicRecordOf(comic)
                    ShelfUpdateManager.onDetailChaptersLoaded(
                        store = store,
                        isComic = true,
                        sourceId = d.sourceId,
                        url = d.url,
                        name = d.name,
                        knownLocalCount = local.size,
                        currentReadCount = rec?.let { it.chapterIndex + 1 } ?: 0,
                        remoteCount = c.size,
                        latestChapterName = c.lastOrNull()?.name.orEmpty(),
                    )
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

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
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
                            onClick = {
                                val shareText = com.storm.shijuan.data.ShijuanDeepLink.buildComicShareText(full)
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
                val comicUpdateBadge = remember(full.url, full.sourceId, inShelf, store.shelfUpdateTick) {
                    if (inShelf) store.shelfUpdateForComic(full)?.badgeText().orEmpty() else ""
                }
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
                        updatedBadgeText = comicUpdateBadge,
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
                                            if (chSnapshot.isNotEmpty()) {
                                                ShelfUpdateManager.recordBaseline(
                                                    store = store,
                                                    isComic = true,
                                                    sourceId = snapshot.sourceId,
                                                    url = snapshot.url,
                                                    name = snapshot.name,
                                                    totalChapters = chSnapshot.size,
                                                    latestChapterName = chSnapshot.lastOrNull()?.name.orEmpty(),
                                                )
                                            }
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

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ComicReaderScreen(
    comic: Comic,
    chapters: List<ComicChapter>,
    startIndex: Int,
    store: Store,
    onBack: () -> Unit,
    initialPage: Int = 0,
) {
    var activeComic by remember(comic.url) { mutableStateOf(comic) }
    var activeChapters by remember(comic.url) { mutableStateOf(chapters) }
    var index by remember(comic.url, startIndex) { mutableIntStateOf(startIndex.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))) }
    var targetPage by remember(comic.url) { mutableIntStateOf(initialPage) }
    var images by remember(activeComic.url, index) { mutableStateOf<List<String>>(emptyList()) }
    var pageHeaders by remember(activeComic.url) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember(activeComic.url, index) { mutableStateOf(true) }
    var error by remember(activeComic.url, index) { mutableStateOf("") }
    var attempt by remember(activeComic.url, index) { mutableIntStateOf(0) }
    var chrome by remember { mutableStateOf(true) }
    var showSettings by remember { mutableStateOf(false) }
    var showSourceSwitcher by remember { mutableStateOf(false) }
    var searchingAltSources by remember { mutableStateOf(false) }
    var altComics by remember { mutableStateOf<List<Comic>>(emptyList()) }
    var altSourceError by remember { mutableStateOf("") }
    val einkMode = LocalEinkMode.current
    var mode by remember { mutableStateOf(store.comicMode()) }
    val isCurlMode = (mode == "curl" && !einkMode)
    var zoomable by remember { mutableStateOf(store.comicZoom()) }
    var fromCache by remember { mutableStateOf(false) }
    // 整页缩放（PDF 阅读器那种），不是单张图各缩各的
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var zoomOffset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }

    val scope = rememberCoroutineScope()
    val listState = key(activeComic.url, index) {
        androidx.compose.foundation.lazy.rememberLazyListState()
    }
    val pagerState = key(activeComic.url, index) {
        androidx.compose.foundation.pager.rememberPagerState(
            initialPage = 0,
            pageCount = { images.size }
        )
    }
    var curlPage by remember(activeComic.url, index) { mutableIntStateOf(0) }
    var curlViewRef by remember(activeComic.url, index) { mutableStateOf<BookCurlView?>(null) }

    fun currentComicPage(): Int = when {
        isCurlMode -> curlPage
        mode != "scroll" -> pagerState.currentPage
        else -> listState.firstVisibleItemIndex
    }

    val defaultHeaders = remember(activeComic.sourceId) { ComicRepo.imageHeaders(activeComic) }
    val activeHeaders = if (pageHeaders.isNotEmpty()) pageHeaders else defaultHeaders

    // HorizontalPager keeps the adjacent page composed; the lazy list prefetches as it scrolls.
    // Enqueuing the same URLs separately races the visible image for the same connection.
    val ctx = LocalContext.current

    LaunchedEffect(images, fromCache) {
        if (images.isEmpty() || fromCache) return@LaunchedEffect
        // 下一话的图地址也顺手要回来
        ComicRepo.prefetchPages(activeComic, activeChapters.getOrNull(index + 1))
    }

    // 章节图片加载完成或切换翻页方式后，精确定位目标页码，保持阅读进度不变
    LaunchedEffect(images, index, mode, einkMode) {
        if (images.isNotEmpty()) {
            val dest = if (targetPage < 0) images.size - 1 else targetPage.coerceIn(0, images.size - 1)
            when {
                isCurlMode -> {
                    curlPage = dest
                    curlViewRef?.jumpToPage(dest)
                }
                mode != "scroll" -> runCatching { pagerState.scrollToPage(dest) }
                else -> runCatching { listState.scrollToItem(dest) }
            }
            store.putComicRecord(activeComic, index, activeChapters.getOrNull(index)?.name.orEmpty(), dest)
        }
    }

    // 漫画阅读时长与页数统计（用于桌面小组件与应用内统计）
    ReadingSessionTimeTracker(
        bookId = activeComic.url,
        bookTitle = activeComic.name,
        isComic = true,
    )
    val countedComicPages = remember { HashSet<String>() }

    LaunchedEffect(images.size, mode, einkMode, activeHeaders, index) {
        if (images.isEmpty()) return@LaunchedEffect
        snapshotFlow { currentComicPage() }.collect { p ->
            if (p in images.indices) {
                targetPage = p
                store.putComicRecord(activeComic, index, activeChapters.getOrNull(index)?.name.orEmpty(), p)
                val pageKey = "${activeComic.url}|$index|$p"
                if (countedComicPages.add(pageKey)) {
                    withContext(Dispatchers.IO) {
                        ReadingStatsStore.recordComicPages(
                            context = ctx,
                            deltaPages = 1L,
                            bookId = activeComic.url,
                            bookTitle = activeComic.name,
                        )
                    }
                }
            }
        }
    }

    val chapter = activeChapters.getOrNull(index)

    fun switchComicChapter(newIndex: Int, fallbackLastPage: Boolean = false) {
        if (newIndex !in activeChapters.indices || newIndex == index) return
        val curPage = currentComicPage()
        if (images.isNotEmpty() && curPage in images.indices) {
            store.putComicRecord(activeComic, index, activeChapters.getOrNull(index)?.name.orEmpty(), curPage)
        }
        val saved = store.loadComicChapterPage(activeComic.url, newIndex)
        targetPage = if (saved > 0) saved else if (fallbackLastPage) -1 else 0
        index = newIndex
    }

    // 点屏幕：左边上一页、右边下一页，到头了才切话（日漫模式左右方向对调）；中间叫出/隐藏工具栏
    fun tapAt(x: Float, width: Int) {
        if (width <= 0) { chrome = !chrome; return }
        val f = x / width
        if (isCurlMode) {
            val tapPrev = f < 0.30f
            val tapNext = f > 0.70f
            when {
                tapPrev -> when {
                    curlPage > 0 -> curlViewRef?.animateToPage(curlPage - 1)
                    index > 0 -> switchComicChapter(index - 1, fallbackLastPage = true)
                    else -> chrome = !chrome
                }
                tapNext -> when {
                    curlPage < images.size - 1 -> curlViewRef?.animateToPage(curlPage + 1)
                    index < activeChapters.size - 1 -> switchComicChapter(index + 1)
                    else -> chrome = !chrome
                }
                else -> chrome = !chrome
            }
        } else if (mode != "scroll") {
            val isManga = mode == "manga"
            val tapPrev = if (isManga) f > 0.70f else f < 0.30f
            val tapNext = if (isManga) f < 0.30f else f > 0.70f
            when {
                tapPrev -> when {
                    pagerState.currentPage > 0 ->
                        scope.launch {
                            if (einkMode) pagerState.scrollToPage(pagerState.currentPage - 1)
                            else pagerState.animateScrollToPage(pagerState.currentPage - 1)
                        }
                    index > 0 -> switchComicChapter(index - 1, fallbackLastPage = true)
                    else -> chrome = !chrome
                }
                tapNext -> when {
                    pagerState.currentPage < images.size - 1 ->
                        scope.launch {
                            if (einkMode) pagerState.scrollToPage(pagerState.currentPage + 1)
                            else pagerState.animateScrollToPage(pagerState.currentPage + 1)
                        }
                    index < activeChapters.size - 1 -> switchComicChapter(index + 1)
                    else -> chrome = !chrome
                }
                else -> chrome = !chrome
            }
        } else {
            // 上下滚动模式：单击屏幕只呼出/隐藏工具栏，避免滑动看漫画时误触左右边缘切话
            chrome = !chrome
        }
    }

    LaunchedEffect(index, attempt) {
        val ch = activeChapters.getOrNull(index) ?: return@LaunchedEffect
        loading = true
        error = ""
        images = emptyList() // 清空上一话图片，防止换章时老章节残影或末页闪现
        pageHeaders = emptyMap()
        zoomScale = 1f
        zoomOffset = androidx.compose.ui.geometry.Offset.Zero
        // 本地缓存优先：这一话存过就直接读文件，不碰网络
        val local = runCatching { ComicDownloader.localPages(activeComic, index) }.getOrDefault(emptyList())
        val online = Offline.isOnline(ctx)
        val completeLocal = local.isNotEmpty() && ComicDownloader.isChapterComplete(activeComic, index)
        if (local.isNotEmpty() && (completeLocal || !online)) {
            images = local.map { "file://" + it.absolutePath }
            fromCache = true
            loading = false
            return@LaunchedEffect
        }
        if (!online) {
            // 断网又没存过：别去撞网络，直接说清楚
            images = emptyList()
            error = "离线模式：这一话没缓存过，联网后再看"
            loading = false
            return@LaunchedEffect
        }
        fromCache = false
        runCatching { withContext(Dispatchers.IO) { ComicRepo.pages(activeComic, ch) } }
            .onSuccess {
                images = it.images
                val merged = defaultHeaders.toMutableMap()
                if (it.headers.isNotEmpty()) merged.putAll(it.headers)
                if (it.referer.isNotBlank()) merged["Referer"] = it.referer
                pageHeaders = merged
            }
            .onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                // 网络没拿到但本地有半话的图：先给用户看，别白屏
                if (local.isNotEmpty()) {
                    images = local.map { f -> "file://" + f.absolutePath }
                    fromCache = true
                } else if (attempt < 2) {
                    // 自动重试最多2次：移动端网络偶发抖动无感自愈，免去用户手动点击重试
                    kotlinx.coroutines.delay(400)
                    attempt++
                    return@LaunchedEffect
                } else {
                    val raw = it.message.orEmpty().trim()
                    error = if (raw.isBlank() || raw == "IllegalStateException" || raw.contains("java.lang.")) {
                        "这一话加载失败，请检查网络或切换漫画源"
                    } else {
                        raw
                    }
                }
            }
        loading = false
    }

    val comicBarView = androidx.compose.ui.platform.LocalView.current
    val comicBarCtx = androidx.compose.ui.platform.LocalContext.current
    val comicOuterBg = MaterialTheme.colorScheme.background
    val comicOuterSurface = MaterialTheme.colorScheme.surface
    val comicOuterLightStatus = remember(comicOuterBg) {
        ThemeColorGenerator.calculateLuminance(comicOuterBg) >= 0.5f
    }
    val comicReaderLightStatus = ThemeColorGenerator.calculateLuminance(comicOuterSurface) > 0.55f
    if (!comicBarView.isInEditMode) {
        DisposableEffect(comicReaderLightStatus, comicOuterLightStatus) {
            val window = (comicBarCtx as? android.app.Activity)?.window
            val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, comicBarView) }
            controller?.isAppearanceLightStatusBars = comicReaderLightStatus
            onDispose {
                controller?.isAppearanceLightStatusBars = comicOuterLightStatus
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            // 点击：左边上一页、右边下一页、中间开关工具栏
            .pointerInput(mode, images.size, activeChapters.size, zoomable) {
                val onDouble: ((androidx.compose.ui.geometry.Offset) -> Unit)? = if (zoomable) {
                    { _: androidx.compose.ui.geometry.Offset ->
                        if (zoomScale > 1f) {
                            zoomScale = 1f
                            zoomOffset = androidx.compose.ui.geometry.Offset.Zero
                        } else {
                            zoomScale = 2.2f
                        }
                    }
                } else null
                detectTapGestures(
                    onTap = { o -> tapAt(o.x, size.width) },
                    onDoubleTap = onDouble,
                )
            }
            // 缩放：两指缩放整层；没放大时单指全部放行，翻页器/列表照常滑
            .pointerInput(zoomable) {
                if (!zoomable) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var twoFinger = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        if (event.changes.size >= 2) twoFinger = true
                        if (twoFinger) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            zoomScale = (zoomScale * zoom).coerceIn(1f, 4f)
                            if (zoomScale <= 1.001f) {
                                zoomScale = 1f
                                zoomOffset = androidx.compose.ui.geometry.Offset.Zero
                            } else {
                                zoomOffset = clampPan(zoomOffset + pan, zoomScale, size)
                            }
                            event.changes.forEach { if (it.pressed) it.consume() }
                        } else if (zoomScale > 1f) {
                            // 放大后单指拖动 = 在页面里挪着看
                            val dragged = event.changes.firstOrNull { it.pressed }
                            if (dragged != null) {
                                zoomOffset = clampPan(
                                    zoomOffset + (dragged.position - dragged.previousPosition),
                                    zoomScale,
                                    size,
                                )
                                dragged.consume()
                            }
                        }
                    }
                }
            }
    ) {
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SlimLoadingIndicator(
                    message = chapter?.name.orEmpty().ifBlank { "正在加载画页…" },
                )
            }

            error.isNotBlank() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { attempt++ }) { Text("重试") }
                        if (activeComic.sourceId !in listOf("jm", "local")) {
                            Button(onClick = {
                                showSourceSwitcher = true
                                searchingAltSources = true
                                altSourceError = ""
                                altComics = emptyList()
                                scope.launch {
                                    val hits = withContext(Dispatchers.IO) {
                                        val otherIds = ComicRepo.sources.map { it.id }.filter { it != activeComic.sourceId }
                                        ComicRepo.searchAll(activeComic.name, otherIds)
                                    }
                                    val matched = hits.filter { it.ok }.flatMap { it.list }
                                        .filter {
                                            com.storm.shijuan.data.NovelAliasHelper.matchScore(
                                                it.name,
                                                it.author,
                                                activeComic.name,
                                            ) >= 1.5
                                        }
                                    altComics = matched
                                    if (matched.isEmpty()) {
                                        altSourceError = "其他漫画源暂未搜到「${activeComic.name}」"
                                    }
                                    searchingAltSources = false
                                }
                            }) { Text("切换其他漫画源") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { switchComicChapter(index + 1) }) { Text("下一话") }
                }
            }

            isCurlMode && images.isNotEmpty() -> {
                val curlBgColor = MaterialTheme.colorScheme.surface.toArgb()
                val curlTextColor = MaterialTheme.colorScheme.onSurface.toArgb()
                val comicCurlLoader = remember(ctx, activeComic.url, index) {
                    CurlBitmapLoader(ctx, scope, maxEntries = 14)
                }
                val hasNext = index < activeChapters.lastIndex
                val hasPrev = index > 0
                val switchPrev = rememberUpdatedState { switchComicChapter(index - 1, fallbackLastPage = true) }
                val switchNext = rememberUpdatedState { switchComicChapter(index + 1) }
                val toggleChrome = rememberUpdatedState { chrome = !chrome }
                val toggleZoom = rememberUpdatedState {
                    if (zoomable) {
                        if (zoomScale > 1f) {
                            zoomScale = 1f
                            zoomOffset = androidx.compose.ui.geometry.Offset.Zero
                        } else {
                            zoomScale = 2.2f
                        }
                    }
                }
                val initPage = remember(images, index, mode, einkMode) {
                    if (targetPage < 0) images.size - 1 else targetPage.coerceIn(0, (images.size - 1).coerceAtLeast(0))
                }
                key(activeComic.url, index, images) {
                    val curlView = remember(ctx) { BookCurlView(ctx) }
                    DisposableEffect(curlView) {
                        curlViewRef = curlView
                        onDispose {
                            if (curlViewRef === curlView) curlViewRef = null
                        }
                    }
                    val provideBitmap: (Int, Int, Int) -> android.graphics.Bitmap? = { pageIdx, w, h ->
                        val imgUrl = images.getOrNull(pageIdx)
                        if (imgUrl == null) {
                            val bmp = android.graphics.Bitmap.createBitmap(
                                w.coerceAtLeast(1),
                                h.coerceAtLeast(1),
                                android.graphics.Bitmap.Config.ARGB_8888,
                            )
                            val canvas = android.graphics.Canvas(bmp)
                            canvas.drawColor(curlBgColor)
                            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                color = curlTextColor
                                alpha = 150
                                textSize = (w * 0.042f).coerceIn(32f, 48f)
                                textAlign = android.graphics.Paint.Align.CENTER
                            }
                            canvas.drawText("下一话", w * 0.5f, h * 0.5f, p)
                            bmp
                        } else {
                            val onImgReady = {
                                curlView.invalidatePageCache()
                                curlView.invalidate()
                            }
                            // 预加载相邻页漫画图片，仿真翻书顺滑不卡顿
                            listOf(pageIdx + 1, pageIdx + 2, pageIdx - 1).forEach { adjIdx ->
                                images.getOrNull(adjIdx)?.let { adjUrl ->
                                    comicCurlLoader.request(adjUrl, w, h, activeHeaders, onImgReady)
                                }
                            }
                            renderImagePageToBitmap(
                                url = imgUrl,
                                headers = activeHeaders,
                                width = w,
                                height = h,
                                bgColorInt = curlBgColor,
                                textColorInt = curlTextColor,
                                paddingX = 0f,
                                paddingY = 0f,
                                cornerRadiusPx = 0f,
                                placeholderText = "第 ${pageIdx + 1} 页 加载中…",
                                failedText = "第 ${pageIdx + 1} 页 加载失败（点中间重试）",
                                imageLoader = comicCurlLoader,
                                onImageReady = onImgReady,
                            )
                        }
                    }
                    AndroidView(
                        factory = {
                            curlView.apply {
                                totalPages = images.size
                                hasNextChapterPlaceholder = hasNext
                                curlEnabled = (zoomScale <= 1.01f)
                                bgColorInt = curlBgColor
                                this.onPageSettled = { p -> curlPage = p.coerceIn(0, images.lastIndex) }
                                this.onNextChapterRequested = { switchNext.value.invoke() }
                                this.onPrevChapterRequested = if (hasPrev) ({ switchPrev.value.invoke() }) else null
                                this.onCenterTap = { toggleChrome.value.invoke() }
                                this.onDoubleTap = if (zoomable) ({ toggleZoom.value.invoke() }) else null
                                this.onMiddleTap = { pageIdx, normY ->
                                    val url = images.getOrNull(pageIdx)
                                    val vw = width.coerceAtLeast(1)
                                    val vh = height.coerceAtLeast(1)
                                    if (url != null && normY in 0.20f..0.80f && comicCurlLoader.isFailed(url, vw, vh)) {
                                        comicCurlLoader.retry(url, vw, vh, activeHeaders) {
                                            invalidatePageCache()
                                            invalidate()
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                                pageBitmapProvider = provideBitmap
                                jumpToPage(initPage)
                            }
                        },
                        update = { v ->
                            v.totalPages = images.size
                            v.hasNextChapterPlaceholder = hasNext
                            v.curlEnabled = (zoomScale <= 1.01f)
                            v.bgColorInt = curlBgColor
                            v.onPageSettled = { p -> curlPage = p.coerceIn(0, images.lastIndex) }
                            v.onNextChapterRequested = { switchNext.value.invoke() }
                            v.onPrevChapterRequested = if (hasPrev) ({ switchPrev.value.invoke() }) else null
                            v.onCenterTap = { toggleChrome.value.invoke() }
                            v.onDoubleTap = if (zoomable) ({ toggleZoom.value.invoke() }) else null
                            v.onMiddleTap = { pageIdx, normY ->
                                val url = images.getOrNull(pageIdx)
                                val vw = v.width.coerceAtLeast(1)
                                val vh = v.height.coerceAtLeast(1)
                                if (url != null && normY in 0.20f..0.80f && comicCurlLoader.isFailed(url, vw, vh)) {
                                    comicCurlLoader.retry(url, vw, vh, activeHeaders) {
                                        v.invalidatePageCache()
                                        v.invalidate()
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                            v.pageBitmapProvider = provideBitmap
                        },
                        modifier = Modifier.fillMaxSize().canvasZoom(zoomScale, zoomOffset),
                    )
                }
            }

            mode != "scroll" -> {
                // 左右/日漫/仿真翻页：一屏一页，划屏翻页。缩放作用在整页上（PDF 阅读器那种）
                val animMode = when (mode) {
                    "manga" -> PAGE_MODE_MANGA
                    "curl" -> PAGE_MODE_CURL
                    else -> PAGE_MODE_SLIDE
                }
                androidx.compose.foundation.pager.HorizontalPager(
                    state = pagerState,
                    reverseLayout = (mode == "manga"),
                    modifier = Modifier.fillMaxSize().canvasZoom(zoomScale, zoomOffset),
                    beyondViewportPageCount = 1,
                ) { page ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(
                                if (einkMode) Modifier
                                else Modifier.pageTurnEffect(
                                    pagerState = pagerState,
                                    page = page,
                                    pageMode = animMode,
                                    bgColor = Color.Black,
                                )
                            )
                    ) {
                        ComicPage(
                            src = images.getOrNull(page).orEmpty(),
                            headers = activeHeaders,
                        )
                    }
                }
            }

            else -> LazyColumn(
                state = listState,
                // 整列一起缩放、一起平移，页面之间不留缝，像看 PDF
                modifier = Modifier.fillMaxSize().canvasZoom(zoomScale, zoomOffset),
            ) {
                items(images.size) { i ->
                    ComicPage(
                        src = images[i],
                        headers = activeHeaders,
                        fillWidth = true,
                    )
                }
                items(1) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 96.dp)) {
                        TextButton(
                            onClick = { switchComicChapter(index + 1) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (index < activeChapters.size - 1) "下一话" else "已经是最后一话") }
                    }
                }
            }
        }

        // 沉浸式阅读底部常驻进度指示（页码与细进度条，无控制条时也一眼可知阅读进度；唤出控制条时隐藏，避免与底栏滑块叠影）
        if (!chrome && images.isNotEmpty() && !loading) {
            val curPage = currentComicPage()
            val progress = ((curPage + 1).toFloat() / images.size.toFloat()).coerceIn(0f, 1f)
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp)
                    .background(Color(0xB3000000), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "${(curPage + 1).coerceAtMost(images.size)} / ${images.size}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(2.dp))
                    AdaptiveLinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .width(68.dp)
                            .height(3.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.White.copy(alpha = 0.35f),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = chrome,
            enter = if (einkMode) androidx.compose.animation.EnterTransition.None else fadeIn(),
            exit = if (einkMode) androidx.compose.animation.ExitTransition.None else fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            activeComic.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            buildString {
                                append(chapter?.name.orEmpty())
                                append("  ")
                                append(index + 1)
                                append("/")
                                append(activeChapters.size)
                                if (fromCache) append(" 本地")
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chrome,
            enter = if (einkMode) androidx.compose.animation.EnterTransition.None else fadeIn(),
            exit = if (einkMode) androidx.compose.animation.ExitTransition.None else fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    // 页面进度条与页码指示
                    if (images.isNotEmpty()) {
                        val curPage = currentComicPage()
                        var sliderPos by remember(curPage) { mutableFloatStateOf(curPage.toFloat()) }
                        val displayPage = (sliderPos.roundToInt() + 1).coerceIn(1, images.size)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "$displayPage / ${images.size}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(64.dp),
                            )
                            AdaptiveSlider(
                                value = sliderPos,
                                onValueChange = { sliderPos = it },
                                vibrateOnSteps = true,
                                onValueChangeFinished = {
                                    val target = sliderPos.roundToInt().coerceIn(0, images.size - 1)
                                    targetPage = target
                                    scope.launch {
                                        when {
                                            isCurlMode -> {
                                                curlPage = target
                                                curlViewRef?.jumpToPage(target)
                                            }
                                            mode != "scroll" -> pagerState.scrollToPage(target)
                                            else -> listState.scrollToItem(target)
                                        }
                                    }
                                },
                                valueRange = 0f..(images.size - 1).coerceAtLeast(0).toFloat(),
                                steps = (images.size - 2).coerceAtLeast(0),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { switchComicChapter(index - 1) },
                            enabled = index > 0,
                            modifier = Modifier.weight(1f),
                        ) { Text("上一话") }
                        OutlinedButton(
                            onClick = { showSettings = true },
                            shape = RoundedCornerShape(10.dp),
                        ) { Text("设置", fontSize = 12.sp) }
                        Button(
                            onClick = { switchComicChapter(index + 1) },
                            enabled = index < activeChapters.size - 1,
                            modifier = Modifier.weight(1f),
                        ) { Text("下一话") }
                    }
                }
            }
        }
    }

    if (showSettings) {
        AdaptiveDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("阅读设置", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text("翻页方式", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    PageTurnModeGrid(
                        items = listOf(
                            "scroll" to "上下滚动",
                            "page" to "左右翻页",
                            "manga" to "日漫翻书",
                            "curl" to "仿真翻书",
                        ),
                        selectedItem = mode,
                        onSelect = { newMode ->
                            if (mode != newMode) {
                                val cur = currentComicPage()
                                if (images.isNotEmpty()) {
                                    targetPage = cur.coerceIn(0, images.size - 1)
                                }
                                mode = newMode
                                store.setComicMode(newMode)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("允许放大缩小", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "双指缩放，双击放大 / 复位",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AdaptiveSwitch(
                            checked = zoomable,
                            onCheckedChange = { zoomable = it; store.setComicZoom(it) },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettings = false }) { Text("完成") }
            },
        )
    }

    if (showSourceSwitcher) {
        AdaptiveDialog(
            onDismissRequest = { showSourceSwitcher = false },
            title = { Text("切换漫画源", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    if (searchingAltSources) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("正在搜索其他免费漫画源…", fontSize = 13.sp)
                        }
                    } else if (altSourceError.isNotBlank()) {
                        Text(altSourceError, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(altComics, key = { it.sourceId + "|" + it.url }) { cand ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        showSourceSwitcher = false
                                        loading = true
                                        error = ""
                                        val curChapterName = chapter?.name.orEmpty()
                                        val curIdx = index
                                        scope.launch {
                                            val newChs = withContext(Dispatchers.IO) {
                                                runCatching { ComicRepo.chapters(cand) }.getOrDefault(emptyList())
                                            }
                                            if (newChs.isEmpty()) {
                                                error = "目标源「${cand.sourceName}」目录加载失败"
                                                loading = false
                                            } else {
                                                val mappedIdx = com.storm.shijuan.data.NovelAliasHelper.matchChapterIndex(
                                                    curChapterName,
                                                    curIdx,
                                                    newChs.map { com.storm.shijuan.data.Chapter(it.name, it.url, it.index) },
                                                ).coerceIn(0, newChs.lastIndex)
                                                activeComic = cand
                                                activeChapters = newChs
                                                targetPage = 0
                                                index = mappedIdx
                                                attempt++
                                            }
                                        }
                                    },
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(cand.sourceName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                                        Text(
                                            listOfNotNull(cand.name, cand.latest.ifBlank { null }).joinToString("  "),
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSourceSwitcher = false }) { Text("关闭") }
            },
        )
    }
}

/** 一页漫画。缩放和翻页手势统一在阅读器外层处理，这里只管把图画好 */
@Composable
private fun ComicPage(
    src: String,
    headers: Map<String, String>,
    fillWidth: Boolean = false,
) {
    val ctx = LocalContext.current
    val einkMode = LocalEinkMode.current
    val grayscaleFilter = remember(einkMode) {
        if (einkMode) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }
    var retryKey by remember(src) { mutableIntStateOf(0) }
    key(src, retryKey) { SubcomposeAsyncImage(
        model = remember(ctx, src, headers, retryKey) {
            ComicImages.pageRequest(ctx, src, headers).apply {
                if (retryKey > 0) diskCachePolicy(coil.request.CachePolicy.WRITE_ONLY)
            }.build()
        },
        contentDescription = null,
        contentScale = if (fillWidth) ContentScale.FillWidth else ContentScale.Fit,
        colorFilter = grayscaleFilter,
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
        loading = {
            Box(
                modifier = if (fillWidth) Modifier.fillMaxWidth().height(260.dp) else Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(36.dp),
                    strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        },
        error = {
            Box(
                modifier = if (fillWidth) Modifier.fillMaxWidth().height(200.dp) else Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable { retryKey++ }.padding(12.dp),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "重试",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(32.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("加载失败，点击重试", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
    ) }
}

/** 整层缩放 + 平移，作用在翻页器 / 滚动列表上，跟 PDF 阅读器一样 */
private fun Modifier.canvasZoom(
    scale: Float,
    offset: androidx.compose.ui.geometry.Offset,
): Modifier = this.graphicsLayer {
    scaleX = scale
    scaleY = scale
    translationX = offset.x
    translationY = offset.y
}

/** 放大后拖动时别把图拖出屏幕外 */
private fun clampPan(
    o: androidx.compose.ui.geometry.Offset,
    scale: Float,
    size: androidx.compose.ui.unit.IntSize,
): androidx.compose.ui.geometry.Offset {
    val maxX = size.width * (scale - 1f) / 2f
    val maxY = size.height * (scale - 1f) / 2f
    return androidx.compose.ui.geometry.Offset(
        o.x.coerceIn(-maxX, maxX),
        o.y.coerceIn(-maxY, maxY),
    )
}
