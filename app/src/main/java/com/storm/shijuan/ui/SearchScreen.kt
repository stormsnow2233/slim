package com.storm.shijuan.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 聚合后的书：同一本书可能有多个源都有 */
data class MergedBook(
    val name: String,
    val authors: Set<String>,
    val sources: List<Book>,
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
    var verifyTarget by remember { mutableStateOf<Source?>(null) }

    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val focus = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose {
            searchJob?.cancel()
        }
    }

    val activeSources = remember(enabled, Sources.customVersion) { Sources.all.filter { it.id in enabled } }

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
        running = true
        val prevSeq = searchSeq
        BookRepo.cancelSearch("search_$prevSeq")
        searchJob?.cancel()
        val currentSeq = ++searchSeq
        val searchTag = "search_$currentSeq"
        searchJob = scope.launch {
            val acc = HashMap<String, SourceResult>()
            withContext(Dispatchers.IO) {
                BookRepo.searchAll(activeSources, key, tag = searchTag) { r ->
                    if (searchSeq == currentSeq) {
                        val snapshot = synchronized(acc) {
                            acc[r.sourceId] = r
                            acc.toMap()
                        }
                        scope.launch(Dispatchers.Main) {
                            if (searchSeq == currentSeq) {
                                results = snapshot
                            }
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) {
                if (searchSeq == currentSeq) {
                    running = false
                }
            }
        }
    }

    /** 单个源单独重搜：哪个不通点哪个，不用整轮重来 */
    fun retrySource(src: Source) {
        if (searched.isBlank()) return
        running = true
        val currentSeq = searchSeq
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { BookRepo.searchSource(src, searched) }
                    .getOrElse { SourceResult(src.id, src.name, false, error = Net.friendlyError(it)) }
            }
            if (searchSeq == currentSeq) {
                results = results + (src.id to r)
                running = false
            }
        }
    }

    // 聚合
    val merged = remember(results, filterSource, searched) {
        val pool = results.values
            .filter { it.ok }
            .filter { filterSource == null || it.sourceId == filterSource }
            .flatMap { it.books }
        pool.groupBy { normName(it.name) }
            .map { (_, list) ->
                MergedBook(
                    name = list.first().name,
                    authors = list.map { it.author }.filter { it.isNotBlank() }.toSet(),
                    sources = list.sortedBy { srcOrder(it.sourceId) },
                )
            }
            .sortedWith(
                compareByDescending<MergedBook> { mb ->
                    if (searched.isNotBlank()) {
                        NovelAliasHelper.matchScore(mb.name, mb.authors.firstOrNull().orEmpty(), searched)
                    } else 0.0
                }.thenByDescending { it.sources.size }
                .thenBy { it.name }
            )
    }

    val okCount = results.values.count { it.ok }
    val failCount = results.values.count { !it.ok }
    val noHitCount = results.values.count { !it.ok && isNoHit(it.error) }
    val errCount = failCount - noHitCount
    val totalBooks = results.values.filter { it.ok }.sumOf { it.books.size }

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

    val isMd2 = LocalMd2Mode.current
    Column(
        Modifier
            .fillMaxSize()
            .then(if (isMd2) Modifier else Modifier.statusBarsPadding())
    ) {

        val clearSearch = {
            val prevSeq = searchSeq
            BookRepo.cancelSearch("search_$prevSeq")
            searchJob?.cancel()
            searchSeq++
            keyword = ""
            searched = ""
            results = emptyMap()
            filterSource = null
            running = false
        }

        // ── 搜索框 ──
        if (isMd2) {
            Md2TopAppBar(
                navigationIcon = {
                    if (onBack != null) Md2BackIconButton(onBack)
                    else DrawerButton(onClick = onOpenDrawer)
                },
                titleContent = {
                    Md2ToolbarSearchField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        placeholder = "书名或作者",
                        onSearch = { doSearch(keyword) },
                        onClear = clearSearch,
                        modifier = Modifier.weight(1f),
                        inputModifier = Modifier.focusRequester(focusRequester),
                    )
                },
                actions = {
                    val fg = md2BarContentColor()
                    IconButton(
                        onClick = { doSearch(keyword) },
                        enabled = !running && keyword.isNotBlank(),
                    ) {
                        if (running) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = fg,
                            )
                        } else {
                            Icon(Icons.Rounded.Search, "搜索", tint = fg)
                        }
                    }
                },
            )
            if (running) {
                AdaptiveLinearProgressIndicator(
                    progress = { 0.75f },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = MaterialTheme.colorScheme.secondary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        } else {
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
                    shape = adaptiveShape(14.dp, 4.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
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
                    onClick = { doSearch(keyword) },
                    enabled = !running && keyword.isNotBlank(),
                    modifier = Modifier.size(52.dp),
                    shape = adaptiveShape(14.dp, 4.dp),
                ) {
                    if (running) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(Icons.Rounded.ArrowForward, "搜索")
                    }
                }
            }

            // 搜索进度轻量指示（纯净无多余面板）
            if (running) {
                AdaptiveLinearProgressIndicator(
                    progress = { 0.75f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }

        if (isMd2) Spacer(Modifier.height(6.dp))

        // ── 开发者模式：搜索框下方展示所有源的详细诊断 + 完整日志入口 ──
        if (store.isDevModeEnabled) {
            var showDevLogDialog by remember { mutableStateOf(false) }
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            Surface(
                shape = if (isMd2) Md2CardShape else RoundedCornerShape(14.dp),
                color = if (isMd2) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shadowElevation = if (isMd2) 2.dp else 0.dp,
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
                                    h.ok -> androidx.compose.ui.graphics.Color(0xFF4C7A54)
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
                val rev = com.storm.shijuan.data.DevLog.revision
                val logLines = remember(rev) { com.storm.shijuan.data.DevLog.entries() }
                AlertDialog(
                    onDismissRequest = { showDevLogDialog = false },
                    shape = adaptiveDialogShape(),
                    containerColor = adaptiveDialogColor(),
                    tonalElevation = adaptiveDialogTonalElevation(),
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
                            TextButton(onClick = { com.storm.shijuan.data.DevLog.clear() }) { Text("清空") }
                            TextButton(onClick = {
                                clipboard.setText(androidx.compose.ui.text.AnnotatedString(com.storm.shijuan.data.DevLog.dumpText()))
                            }) { Text("复制") }
                        }
                    },
                )
            }
        }

        // ── 内容区 ──
        if (searched.isBlank()) {
            // 初始状态：历史 + 推荐词
            Column(Modifier.padding(horizontal = 18.dp)) {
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
                            AlertDialog(
                                onDismissRequest = { showClearHistoryConfirm = false },
                                shape = adaptiveDialogShape(),
                                containerColor = adaptiveDialogColor(),
                                tonalElevation = adaptiveDialogTonalElevation(),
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
                CircularProgressIndicator(
                    modifier = Modifier.size(36.dp),
                    strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else if (merged.isEmpty() && !running) {
            EmptyState(
                title = "没找到「$searched」",
                subtitle = if (failCount == activeSources.size)
                    "所有源都没响应，检查下网络，或者到「书源」页做一次体检"
                else "换个书名或作者试试，也可以到书源页多开几个源",
            )
        } else {
            val resultListState = rememberPersistedLazyListState("search_results")
            var userScrolled by remember(searched) { mutableStateOf(false) }
            LaunchedEffect(resultListState.isScrollInProgress) {
                if (resultListState.isScrollInProgress) {
                    userScrolled = true
                }
            }
            LaunchedEffect(searched) {
                userScrolled = false
                resultListState.scrollToItem(0)
            }
            val topKey = merged.firstOrNull()?.let { it.name + it.primary.sourceId }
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
                items(merged, key = { it.name + it.primary.sourceId }) { m ->
                    Box(Modifier.animateItem()) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookRow(m: MergedBook, onOpen: (Book) -> Unit, modifier: Modifier = Modifier) {
    val b = m.primary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(adaptiveShape(12.dp, 2.dp))
            .clickable { onOpen(b) }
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
    val isMd2 = LocalMd2Mode.current
    FlowRow(
        maxLines = maxLines,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { t ->
            Surface(
                shape = if (isMd2) Md2ChipShape else RoundedCornerShape(8.dp),
                color = if (isMd2) MaterialTheme.colorScheme.surface
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                shadowElevation = if (isMd2) 1.dp else 0.dp,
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

private val Color_OK = androidx.compose.ui.graphics.Color(0xFF4C7A54)

private fun normName(s: String): String =
    s.replace(Regex("[\\s　]+"), "")
        .replace("（", "(").replace("）", ")")
        .replace(Regex("[《》\"'·]"), "")
        .lowercase()

private fun srcOrder(id: String): Int = Sources.all.indexOfFirst { it.id == id }.let { if (it < 0) 99 else it }

/** 「这个站没这本书」不算故障，别跟连不上混成一个红叉 */
private fun isNoHit(err: String): Boolean =
    err.contains("没搜到") || err.contains("没有这本书")
