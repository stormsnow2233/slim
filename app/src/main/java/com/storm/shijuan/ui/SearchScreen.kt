package com.storm.shijuan.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 聚合后的书：同一本书可能有多个源都有 */
data class MergedBook(
    val name: String,
    val authors: Set<String>,
    val sources: List<Book>,
    val groupKey: String = name,
) {
    val primary: Book
        get() {
            val bestCover = sources.firstOrNull { it.cover.isNotBlank() }?.cover ?: sources.first().cover
            val bestAuthor = authors.firstOrNull { it.isNotBlank() && it != "佚名" }
                ?: sources.map { it.author }.firstOrNull { it.isNotBlank() && it != "佚名" }
                ?: sources.first().author
            val bestIntro = sources.maxByOrNull { it.intro.length }?.intro ?: sources.first().intro
            val best = sources.firstOrNull { it.cover.isNotBlank() } ?: sources.first()
            return best.copy(
                author = bestAuthor,
                cover = bestCover,
                intro = bestIntro,
                altSources = sources,
            )
        }
}

/** 搜索界面状态持久容器：页面离开/跳转详情返回时保留关键词与结果 */
class SearchState {
    var keyword by mutableStateOf("")
    var results by mutableStateOf<Map<String, SourceResult>>(emptyMap())
    var running by mutableStateOf(false)
    var searched by mutableStateOf("")
    var showStates by mutableStateOf(false)
    var filterSource by mutableStateOf<String?>(null)
    var searchSeq by mutableIntStateOf(0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    store: Store,
    enabled: Set<String>,
    onOpenBook: (Book) -> Unit,
    onOpenDrawer: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    searchState: SearchState = remember { SearchState() },
) {
    var keyword by searchState::keyword
    var results by searchState::results
    var running by searchState::running
    var searched by searchState::searched
    var history by remember { mutableStateOf(store.history()) }
    // 每次进入页面抽取一批；普通重组不会打乱用户正在点击的推荐。
    val recommendations = remember { popularNovelPool.shuffled().take(15) }
    var showStates by searchState::showStates
    var filterSource by searchState::filterSource
    var searchSeq by searchState::searchSeq
    var searchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var retryingSources by remember { mutableStateOf<Set<String>>(emptySet()) }
    var verifyTarget by remember { mutableStateOf<Source?>(null) }

    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val isEink = LocalEinkMode.current
    val focus = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose {
            // 页面离开时若有进行中的搜索，同步取消底层网络并重置 running，防止详情页返回后永久转圈
            if (searchState.running) {
                BookRepo.cancelSearch("search_${searchState.searchSeq}")
                searchState.running = false
            }
            searchJob?.cancel()
            searchJob = null
        }
    }

    val activeSources = remember(enabled, Sources.customVersion) { Sources.all.filter { it.id in enabled } }
    val sourceOrderMap = remember(Sources.customVersion) {
        Sources.all.mapIndexed { idx, s -> s.id to idx }.toMap()
    }

    fun stopSearch() {
        val prevSeq = searchSeq
        BookRepo.cancelSearch("search_$prevSeq")
        searchJob?.cancel()
        searchJob = null
        searchSeq++
        running = false
    }

    fun doSearch(k: String) {
        val key = k.trim()
        if (key.isEmpty()) return
        focus.clearFocus()
        keyword = key
        searched = key
        store.pushHistory(key)
        history = store.history()
        results = emptyMap()
        filterSource = null
        showStates = false
        retryingSources = emptySet()
        running = true
        val prevSeq = searchSeq
        BookRepo.cancelSearch("search_$prevSeq")
        searchJob?.cancel()
        val currentSeq = ++searchSeq
        val searchTag = "search_$currentSeq"
        searchJob = scope.launch {
            val accLock = Any()
            val acc = HashMap<String, SourceResult>()
            var dirty = false
            var firstHitEmitted = false

            fun publishSnapshot() {
                val snap = synchronized(accLock) {
                    if (!dirty) null else {
                        dirty = false
                        acc.toMap()
                    }
                } ?: return
                if (searchSeq == currentSeq) {
                    results = snap
                }
            }

            // 80ms 合并刷帧：防止多源并发回调乱序覆盖与列表高频重排抖动；首批出书立即上屏
            val flusher = launch(Dispatchers.Main) {
                while (isActive) {
                    delay(80L)
                    publishSnapshot()
                }
            }

            try {
                withContext(Dispatchers.IO) {
                    BookRepo.searchAll(activeSources, key, tag = searchTag) { r ->
                        if (searchSeq == currentSeq) {
                            var triggerImmediate = false
                            synchronized(accLock) {
                                acc[r.sourceId] = r
                                dirty = true
                                if (!firstHitEmitted && r.ok && r.books.isNotEmpty()) {
                                    firstHitEmitted = true
                                    triggerImmediate = true
                                }
                            }
                            if (triggerImmediate) {
                                scope.launch(Dispatchers.Main) { publishSnapshot() }
                            }
                        }
                    }
                }
            } finally {
                flusher.cancel()
                withContext(Dispatchers.Main) {
                    val finalSnap = synchronized(accLock) {
                        dirty = false
                        acc.toMap()
                    }
                    if (searchSeq == currentSeq) {
                        results = finalSnap
                        running = false
                    }
                }
            }
        }
    }

    /** 单个源单独重搜：自动清除该源旧缓存，不影响整页已搜出的结果 */
    fun retrySource(src: Source) {
        if (searched.isBlank() || src.id in retryingSources) return
        val currentSeq = searchSeq
        val key = searched
        retryingSources = retryingSources + src.id
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                SearchCache.invalidate(src.id, key)
                runCatching { BookRepo.searchSource(src, key) }
                    .getOrElse { SourceResult(src.id, src.name, false, error = Net.friendlyError(it)) }
            }
            if (searchSeq == currentSeq) {
                results = results + (src.id to r)
                retryingSources = retryingSources - src.id
            }
        }
    }

    // 聚合与预打分排序（全量 + 过滤视图分离，筛选芯片统计更准确）
    val mergedAll = remember(results, searched, sourceOrderMap) {
        aggregateAndRankSearchResults(results, filterSource = null, searched = searched, sourceOrderMap = sourceOrderMap)
    }
    val merged = remember(results, filterSource, searched, sourceOrderMap, mergedAll) {
        if (filterSource == null) mergedAll
        else aggregateAndRankSearchResults(results, filterSource = filterSource, searched = searched, sourceOrderMap = sourceOrderMap)
    }

    val hitSources = remember(results, sourceOrderMap) {
        results.values
            .filter { it.ok && it.books.isNotEmpty() }
            .sortedBy { sourceOrderMap[it.sourceId] ?: 99 }
    }
    val failedResults = remember(results, sourceOrderMap) {
        results.values
            .filter { !it.ok && !isNoHit(it.error) }
            .sortedBy { sourceOrderMap[it.sourceId] ?: 99 }
    }
    val failCount = results.values.count { !it.ok }
    val errCount = failedResults.size

    // 当选中的过滤源被清空时自动回到「全部」
    LaunchedEffect(filterSource, results) {
        if (filterSource != null && results[filterSource]?.books.isNullOrEmpty()) {
            filterSource = null
        }
    }

    if (verifyTarget != null) {
        CloudflareVerifyDialog(
            url = verifyTarget!!.base,
            sourceName = verifyTarget!!.name,
            store = store,
            onDismiss = { verifyTarget = null },
            onVerified = {
                val s = verifyTarget ?: return@CloudflareVerifyDialog
                verifyTarget = null
                retrySource(s)
            }
        )
    }

    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {

        val clearSearch = {
            stopSearch()
            keyword = ""
            searched = ""
            results = emptyMap()
            filterSource = null
            showStates = false
            retryingSources = emptySet()
        }

        // ── 搜索框 ──
        val isStopMode = running && keyword.trim() == searched && searched.isNotBlank()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
            } else {
                DrawerButton(onClick = onOpenDrawer)
            }
            Spacer(Modifier.width(8.dp))
            if (isMiuix) {
                top.yukonga.miuix.kmp.basic.TextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    modifier = Modifier.weight(1f).height(52.dp).focusRequester(focusRequester),
                    insideMargin = androidx.compose.ui.unit.DpSize(12.dp, 8.dp),
                    label = "书名或作者",
                    useLabelAsPlaceholder = true,
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 14.dp, end = 8.dp).size(20.dp),
                        )
                    },
                    trailingIcon = {
                        if (keyword.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = clearSearch,
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { doSearch(keyword) }),
                )
            } else TextField(
                value = keyword,
                onValueChange = { keyword = it },
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .focusRequester(focusRequester),
                placeholder = { Text("书名或作者", style = MaterialTheme.typography.bodyLarge) },
                singleLine = true,
                shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = if (isPrism) prismCardColor() else MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = if (isPrism) prismCardColor() else MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                leadingIcon = {
                    Icon(Icons.Rounded.Search, null, Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                trailingIcon = {
                    if (keyword.isNotEmpty()) {
                        IconButton(onClick = clearSearch) {
                            Icon(Icons.Rounded.Close, "清空", Modifier.size(18.dp))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { doSearch(keyword) }),
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = { if (isStopMode) stopSearch() else doSearch(keyword) },
                enabled = isStopMode || keyword.isNotBlank(),
                modifier = Modifier.size(52.dp),
                shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp),
                colors = if (isStopMode) {
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    IconButtonDefaults.filledIconButtonColors()
                },
            ) {
                if (isStopMode) {
                    Icon(Icons.Rounded.Stop, contentDescription = "停止搜索", modifier = Modifier.size(22.dp))
                } else {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "搜索")
                }
            }
        }

        // 真实完成度进度条（已返回源 / 已启用源）
        if (running) {
            val rawProgress = if (activeSources.isEmpty()) 0f
            else (results.size.toFloat() / activeSources.size.toFloat()).coerceIn(0.08f, 1f)
            val smoothProgress by animateFloatAsState(
                targetValue = rawProgress,
                animationSpec = tween(220),
                label = "search-real-progress",
            )
            AdaptiveLinearProgressIndicator(
                progress = { if (isEink) rawProgress else smoothProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .height(3.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }

        // ── 轻巧书源筛选条 & 异常源一键重试/验证入口 ──
        if (searched.isNotBlank() && (hitSources.isNotEmpty() || errCount > 0)) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (hitSources.isNotEmpty()) {
                    item(key = "__all__") {
                        SearchFilterChip(
                            label = "全部 ${mergedAll.size}",
                            selected = filterSource == null,
                            isPrism = isPrism,
                            onClick = { filterSource = null },
                        )
                    }
                    items(hitSources, key = { it.sourceId }) { sr ->
                        val active = filterSource == sr.sourceId
                        SearchFilterChip(
                            label = "${sr.sourceName} ${sr.books.size}",
                            selected = active,
                            isPrism = isPrism,
                            onClick = { filterSource = if (active) null else sr.sourceId },
                        )
                    }
                }
                if (errCount > 0) {
                    item(key = "__err__") {
                        SearchFilterChip(
                            label = "异常源 $errCount",
                            selected = showStates,
                            isPrism = isPrism,
                            isWarning = true,
                            onClick = { showStates = !showStates },
                        )
                    }
                }
            }

            AnimatedVisibility(visible = showStates && failedResults.isNotEmpty()) {
                Surface(
                    shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                    color = if (isPrism) prismCardColor() else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        failedResults.forEach { sr ->
                            val srcObj = Sources.byId(sr.sourceId)
                            val needsCf = sr.status == SourceStatus.ACCESS_RESTRICTED &&
                                (sr.error.contains("Cloudflare", true) || sr.error.contains("验证") || sr.httpCode == 403)
                            val isRetrying = sr.sourceId in retryingSources
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        sr.sourceName,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        sr.error.ifBlank { sr.status.label },
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (srcObj != null) {
                                    if (needsCf) {
                                        TextButton(
                                            onClick = { verifyTarget = srcObj },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Text("验证", fontSize = 12.sp)
                                        }
                                    }
                                    TextButton(
                                        onClick = { retrySource(srcObj) },
                                        enabled = !isRetrying,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(if (isRetrying) "重试中…" else "重试", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── 开发者模式：搜索框下方展示所有源的详细诊断 + 完整日志入口 ──
        if (store.isDevModeEnabled) {
            var showDevLogDialog by remember { mutableStateOf(false) }
            val devLogCtx = androidx.compose.ui.platform.LocalContext.current
            Surface(
                shape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp),
                color = if (isPrism) prismCardColor() else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "全源详情 (${results.size}/${activeSources.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { showDevLogDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("完整日志", fontSize = 12.sp)
                        }
                    }
                    if (searched.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            activeSources.forEach { src ->
                                val h = results[src.id]
                                val statusText = when {
                                    h == null -> if (running) "请求中…" else "未触发"
                                    h.ok -> "成功 ${h.books.size}本 (${h.ms}ms)"
                                    else -> "失败(${h.status.label}) ${h.ms}ms：${h.error}"
                                }
                                val color = when {
                                    h == null -> MaterialTheme.colorScheme.onSurfaceVariant
                                    h.ok -> Color_OK
                                    else -> MaterialTheme.colorScheme.error
                                }
                                Text(
                                    "${src.name}: $statusText",
                                    fontSize = 11.sp,
                                    color = color,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        Text(
                            "已启用 ${activeSources.size} 个书源，输入关键词后在此显示各源耗时、结果数与报错详情",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (showDevLogDialog) {
                val rev = DevLog.revision
                val logLines = remember(rev) { DevLog.entries() }
                AdaptiveDialog(
                    onDismissRequest = { showDevLogDialog = false },
                    title = { Text("完整运行日志 (${logLines.size} 条)", fontSize = 16.sp) },
                    text = {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 380.dp)
                                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                        ) {
                            Text(
                                if (logLines.isEmpty()) "暂无日志，请先执行搜索或打开书籍目录"
                                else logLines.joinToString("\n"),
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showDevLogDialog = false }) { Text("关闭") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { DevLog.clear() }) { Text("清空") }
                            TextButton(onClick = {
                                copyTextToClipboard(devLogCtx, DevLog.dumpText(), "拾卷日志")
                            }) { Text("复制") }
                        }
                    },
                )
            }
        }

        // ── 内容区 ──
        if (searched.isBlank()) {
            // 初始状态：历史 + 推荐词
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                if (history.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isMiuix) {
                            top.yukonga.miuix.kmp.basic.SmallTitle(
                                text = "最近搜索",
                                modifier = Modifier.weight(1f),
                                insideMargin = PaddingValues(0.dp),
                            )
                        } else {
                            Text("最近搜索", style = MaterialTheme.typography.titleMedium)
                        }
                        if (!isMiuix) Spacer(Modifier.weight(1f))
                        var showClearHistoryConfirm by remember { mutableStateOf(false) }
                        TextButton(onClick = { showClearHistoryConfirm = true }) { Text("清空", fontSize = 12.sp) }
                        if (showClearHistoryConfirm) {
                            AdaptiveDialog(
                                onDismissRequest = { showClearHistoryConfirm = false },
                                title = { Text("清空搜索历史") },
                                text = { Text("确定要清空全部最近搜索记录吗？") },
                                confirmButton = {
                                    TextButton(onClick = {
                                        showClearHistoryConfirm = false
                                        store.clearHistory()
                                        history = mutableListOf()
                                    }) {
                                        Text("清空", color = MaterialTheme.colorScheme.error)
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showClearHistoryConfirm = false }) {
                                        Text("取消")
                                    }
                                },
                            )
                        }
                    }
                    FlowRowChips(history, maxLines = 3) { doSearch(it) }
                    Spacer(Modifier.height(18.dp))
                }
                if (isMiuix) {
                    top.yukonga.miuix.kmp.basic.SmallTitle(
                        text = "小说推荐",
                        insideMargin = PaddingValues(0.dp),
                    )
                } else {
                    Text("小说推荐", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                FlowRowChips(recommendations) { doSearch(it) }
            }
        } else if (merged.isEmpty() && running) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                SlimLoadingIndicator(message = "正在全网搜书 (${results.size}/${activeSources.size})…")
            }
        } else if (merged.isEmpty() && !running) {
            EmptyState(
                title = "没找到「$searched」",
                subtitle = if (failCount == activeSources.size && activeSources.isNotEmpty())
                    "所有源都没响应，检查下网络，或点击上方「异常源」单独重试"
                else "换个书名或作者试试，也可以到书源页多开几个源",
            )
        } else {
            val resultListState = rememberPersistedLazyListState("search_results")
            var userScrolled by remember(searched, filterSource) { mutableStateOf(false) }
            LaunchedEffect(resultListState.isScrollInProgress) {
                if (resultListState.isScrollInProgress) {
                    userScrolled = true
                }
            }
            LaunchedEffect(searched, filterSource) {
                userScrolled = false
                resultListState.scrollToItem(0)
            }
            val topKey = merged.firstOrNull()?.groupKey
            LaunchedEffect(topKey, merged.size) {
                if (!userScrolled && merged.isNotEmpty()) {
                    resultListState.scrollToItem(0)
                }
            }
            LazyColumn(
                state = resultListState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .adaptiveOverScroll()
                    .navigationBarsPadding(),
            ) {
                itemsIndexed(merged, key = { _, m -> m.groupKey }) { idx, m ->
                    Box(Modifier.animateItem().prismStaggeredEnter(index = idx, maxAnimatedIndex = 8)) {
                        if (isMiuix) {
                            top.yukonga.miuix.kmp.basic.Card(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                cornerRadius = 16.dp,
                            ) {
                                BookRow(m, onOpenBook, modifier = Modifier.padding(horizontal = 12.dp))
                            }
                        } else {
                            BookRow(m, onOpenBook)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchFilterChip(
    label: String,
    selected: Boolean,
    isPrism: Boolean,
    isWarning: Boolean = false,
    onClick: () -> Unit,
) {
    val container = when {
        selected && isWarning -> MaterialTheme.colorScheme.errorContainer
        selected -> MaterialTheme.colorScheme.primaryContainer
        isPrism -> prismCardColor()
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val content = when {
        selected && isWarning -> MaterialTheme.colorScheme.onErrorContainer
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        isWarning -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val border = when {
        selected -> BorderStroke(1.dp, content.copy(alpha = 0.35f))
        isWarning -> BorderStroke(0.8.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
        else -> null
    }
    Surface(
        shape = if (isPrism) prismShape(10.dp) else RoundedCornerShape(999.dp),
        color = container,
        border = border,
        onClick = onClick,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = content,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookRow(m: MergedBook, onOpen: (Book) -> Unit, modifier: Modifier = Modifier) {
    val b = m.primary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .prismPressable(onClick = { onOpen(b) }, pressScale = 0.975f)
            .padding(vertical = 10.dp, horizontal = 4.dp),
    ) {
        BookCover(
            cover = b.cover,
            name = b.name,
            modifier = Modifier.size(width = 68.dp, height = 96.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                b.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    if (m.authors.isNotEmpty()) append(m.authors.joinToString(" / "))
                    if (b.kind.isNotBlank()) { if (isNotEmpty()) append(" / "); append(b.kind) }
                    if (b.latest.isNotBlank()) { if (isNotEmpty()) append(" / "); append(b.latest) }
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (b.intro.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    b.intro,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
            Spacer(Modifier.height(6.dp))
            // 混合显示所有书源，支持单独点击切换
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                m.sources.forEach { s ->
                    val isVerified = Sources.byId(s.sourceId)?.status == "verified"
                    val tagColor = if (isVerified) Color_OK else MaterialTheme.colorScheme.primary
                    Text(
                        s.sourceName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = tagColor,
                        modifier = Modifier
                            .clickable {
                                val target = s.copy(
                                    cover = s.cover.ifBlank { b.cover },
                                    author = s.author.ifBlank { b.author },
                                    intro = s.intro.ifBlank { b.intro },
                                    altSources = listOf(s) + m.sources.filter { it.sourceId != s.sourceId },
                                )
                                onOpen(target)
                            }
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowChips(items: List<String>, maxLines: Int = Int.MAX_VALUE, onClick: (String) -> Unit) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    FlowRow(
        maxLines = maxLines,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { t ->
            Surface(
                shape = if (isPrism) prismShape(10.dp) else RoundedCornerShape(8.dp),
                color = if (isPrism) prismCardColor() else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                onClick = { onClick(t) },
            ) {
                Text(
                    t,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

// 本地热门作品池（非实时排名），涵盖常见榜单作品与经典作品。
private val popularNovelPool = listOf(
    "诡秘之主", "宿命之环", "道诡异仙", "十日终焉", "我不是戏神",
    "深海余烬", "灵境行者", "大奉打更人", "夜的命名术", "第一序列",
    "全球高武", "万族之劫", "星门", "从红月开始", "黎明之剑",
    "异常生物见闻录", "放开那个女巫", "亏成首富从游戏开始", "轮回乐园", "惊悚乐园",
    "剑来", "雪中悍刀行", "凡人修仙传", "仙逆", "求魔",
    "一念永恒", "我欲封天", "光阴之外", "牧神记", "择日飞升",
    "赤心巡天", "玄鉴仙族", "谁让他修仙的！", "烂柯棋缘", "大道争锋",
    "斗破苍穹", "遮天", "完美世界", "圣墟", "一世之尊",
    "盘龙", "吞噬星空", "莽荒纪", "庆余年", "赘婿",
    "将夜", "间客", "全职高手", "修真聊天群", "诡秘地海",
    "三体", "球状闪电", "流浪地球", "长安十二时辰", "长安的荔枝",
    "盗墓笔记", "鬼吹灯", "开端", "坏小孩", "长夜难明",
    "败犬女主角太多了", "欢迎来到实力至上主义的教室", "无职转生", "义妹生活",
    "关于我转生变成史莱姆这档事", "狼与香辛料", "Re：从零开始的异世界生活",
    "青春猪头少年不会梦到兔女郎学姐", "龙族", "全职法师",
).distinct()

private val Color_OK = Color(0xFF4C7A54)
private val NORM_SPACE_REGEX = Regex("[\\s　]+")
private val NORM_PUNCT_REGEX = Regex("[《》\"'·]")
private val AUTHOR_PREFIX_REGEX = Regex("^(作者[:：\\s]*|著[:：\\s]*)")

internal fun normSearchBookName(s: String): String =
    ChineseConverter.toSimplified(s)
        .replace(NORM_SPACE_REGEX, "")
        .replace("（", "(").replace("）", ")")
        .replace(NORM_PUNCT_REGEX, "")
        .lowercase()

internal fun normSearchAuthor(s: String): String {
    val cleaned = ChineseConverter.toSimplified(s)
        .trim()
        .replace(AUTHOR_PREFIX_REGEX, "")
        .replace(NORM_SPACE_REGEX, "")
        .lowercase()
    return if (cleaned in setOf("", "佚名", "未知", "unknown", "无")) "" else cleaned
}

internal fun areSearchAuthorsCompatible(a: String, b: String): Boolean {
    if (a.isEmpty() || b.isEmpty()) return true
    if (a == b) return true
    val minLen = minOf(a.length, b.length)
    return minLen >= 2 && (a.contains(b) || b.contains(a))
}

/**
 * 搜索结果聚合与相关度排序（纯函数，便于单测验证）：
 *  1. 繁简归一书名聚合；
 *  2. 同名但明确不同作者的书自动拆分为独立条目，避免换源跳错书；
 *  3. 使用预编译 [NovelAliasHelper.PreparedQuery] 一次预打分并覆盖全部合并作者，避免比较器内重复算分。
 */
internal fun aggregateAndRankSearchResults(
    results: Map<String, SourceResult>,
    filterSource: String?,
    searched: String,
    sourceOrderMap: Map<String, Int>,
): List<MergedBook> {
    val pool = results.values
        .filter { it.ok }
        .filter { filterSource == null || it.sourceId == filterSource }
        .flatMap { it.books }
    if (pool.isEmpty()) return emptyList()

    data class Bucket(
        val normName: String,
        val normAuthors: MutableList<String>,
        val books: MutableList<Book>,
    )

    val byName = LinkedHashMap<String, MutableList<Bucket>>()
    for (book in pool) {
        val nn = normSearchBookName(book.name)
        if (nn.isEmpty()) continue
        val na = normSearchAuthor(book.author)
        val buckets = byName.getOrPut(nn) { ArrayList(2) }
        val target = buckets.firstOrNull { b ->
            b.normAuthors.isEmpty() || na.isEmpty() || b.normAuthors.any { areSearchAuthorsCompatible(it, na) }
        }
        if (target != null) {
            target.books.add(book)
            if (na.isNotEmpty() && na !in target.normAuthors) target.normAuthors.add(na)
        } else {
            val initAuthors = if (na.isNotEmpty()) mutableListOf(na) else mutableListOf()
            buckets.add(Bucket(nn, initAuthors, mutableListOf(book)))
        }
    }

    val prepared = if (searched.isNotBlank()) NovelAliasHelper.prepareQuery(searched) else null
    val scored = ArrayList<Pair<MergedBook, Double>>(byName.size)
    for ((nn, buckets) in byName) {
        buckets.forEachIndexed { bucketIdx, bucket ->
            val sortedSources = bucket.books
                .distinctBy { "${it.sourceId}|${it.url}" }
                .sortedBy { sourceOrderMap[it.sourceId] ?: 99 }
            val authors = sortedSources.map { it.author.trim() }.filter { it.isNotBlank() }.toSet()
            // 优先展示简体书名（短书名可能仅含 1~2 个繁体字，直接比对繁转简结果最准确）
            val displayName = sortedSources.firstOrNull { ChineseConverter.toSimplified(it.name) == it.name }?.name
                ?: sortedSources.first().name
            val mb = MergedBook(
                name = displayName,
                authors = authors,
                sources = sortedSources,
                groupKey = "$nn#$bucketIdx",
            )
            val score = if (prepared != null && !prepared.isEmpty) {
                NovelAliasHelper.matchScore(mb.name, mb.authors, prepared)
            } else {
                0.0
            }
            scored.add(mb to score)
        }
    }

    scored.sortWith(
        compareByDescending<Pair<MergedBook, Double>> { it.second }
            .thenByDescending { it.first.sources.size }
            .thenBy { sourceOrderMap[it.first.sources.first().sourceId] ?: 99 }
            .thenBy { it.first.name }
    )
    return scored.map { it.first }
}

/** 「这个站没这本书」不算故障，别跟连不上混成一个红叉 */
private fun isNoHit(err: String): Boolean =
    err.contains("没搜到") || err.contains("没有这本书")
