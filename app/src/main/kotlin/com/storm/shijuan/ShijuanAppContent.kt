package com.storm.shijuan

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.storm.shijuan.data.core.NewYear2027Manager
import com.storm.shijuan.data.core.ReleaseInfo
import com.storm.shijuan.data.core.ShijuanDeepLinkTarget
import com.storm.shijuan.data.core.UpdateManager
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.network.Offline
import com.storm.shijuan.data.source.comic.ComicDownloader
import com.storm.shijuan.data.source.novel.BookRepo
import com.storm.shijuan.data.source.novel.CustomSources
import com.storm.shijuan.data.source.novel.Sources
import com.storm.shijuan.data.storage.NovelDownloader
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.data.sync.CloudSyncManager
import com.storm.shijuan.ui.comic.*
import com.storm.shijuan.ui.components.LocalNewYear2027BgActive
import com.storm.shijuan.ui.components.NewYear2027GlobalBackground
import com.storm.shijuan.ui.components.NewYear2027GreetingDialog
import com.storm.shijuan.ui.components.saveNewYear2027Card
import com.storm.shijuan.ui.notes.BookNotesScreen
import com.storm.shijuan.ui.notes.NotesCenterScreen
import com.storm.shijuan.ui.reader.ReaderScreen
import com.storm.shijuan.ui.settings.*
import com.storm.shijuan.ui.shelf.*
import com.storm.shijuan.ui.sources.CustomSourceEditScreen
import com.storm.shijuan.ui.sources.SourcesScreen
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.PrismMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ShijuanApp(
    store: Store,
    pendingDeepLink: ShijuanDeepLinkTarget? = null,
    onDeepLinkConsumed: () -> Unit = {},
    clipboardLinkPrompt: ShijuanDeepLinkTarget? = null,
    onDismissClipboardPrompt: () -> Unit = {},
    splashVisible: Boolean = false,
) {
    val ctx = LocalContext.current
    remember { ComicDownloader.init(ctx.applicationContext, store); 0 }
    remember { NovelDownloader.init(ctx.applicationContext, store); 0 }
    remember { Offline.init(ctx.applicationContext) }
    // 自定义书源：启动时从本地读出来注册，跟内置源一起参与搜索
    remember { CustomSources.init(ctx.applicationContext, store); 0 }
    remember { BookRepo.init(store); 0 }
    // 恢复已持久化的各站点凭证（包含 Cloudflare 质询通过后的凭据）
    remember {
        val saved = store.allSavedCookies()
        for ((host, cookies) in saved) {
            Net.syncCookies(host, cookies)
        }
        0
    }
    val online by Offline.online.collectAsState()
    var route by remember { mutableStateOf<Route>(Route.Main) }
    val searchState = remember { SearchState() }
    val comicSearchState = remember { ComicSearchState() }
    val jmComicState = remember { JmComicState() }
    val shelf = remember(store.shelfTick) { store.shelf() }
    var enabled by remember { mutableStateOf(store.enabledSources()) }
    var isJmEnabled by remember { mutableStateOf(store.isJmEnabled()) }
    val records = remember(store.shelfTick) { store.records() }
    val comicShelf = remember(store.comicTick) { store.comicShelf() }
    val comicRecords = remember(store.comicTick) { store.comicRecords() }

    // 离线也保留全部书架与最近阅读条目（JM 漫画永不在书架显示）
    val shelfShown = remember(shelf) { shelf }
    val recordsShown = remember(records) { records }
    val comicShelfShown = remember(comicShelf) {
        comicShelf.filter { it.sourceId != "jm" }
    }
    val comicRecordsShown = remember(comicRecords) {
        comicRecords.filter { it.comic.sourceId != "jm" }
    }

    val refreshShelf = {
        store.notifyShelfChanged()
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val uiScope = rememberCoroutineScope()
    var section by remember { mutableStateOf(Section.Shelf) }

    LaunchedEffect(Unit) {
        CloudSyncManager.autoSyncOnLaunch(ctx, store) { summary ->
            uiScope.launch {
                refreshShelf()
                android.widget.Toast.makeText(ctx, "云同步：$summary", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(pendingDeepLink) {
        when (val target = pendingDeepLink) {
            is ShijuanDeepLinkTarget.OpenBook -> {
                route = Route.Detail(target.book, fromSearch = false)
                onDeepLinkConsumed()
            }
            is ShijuanDeepLinkTarget.OpenComic -> {
                route = Route.ComicDetail(target.comic, fromCache = false)
                onDeepLinkConsumed()
            }
            null -> Unit
        }
    }

    val alreadyOnClipboardTarget = when (val p = clipboardLinkPrompt) {
        is ShijuanDeepLinkTarget.OpenBook -> (route as? Route.Detail)?.book?.url == p.book.url
        is ShijuanDeepLinkTarget.OpenComic -> (route as? Route.ComicDetail)?.comic?.url == p.comic.url
        null -> true
    }
    if (clipboardLinkPrompt != null && !alreadyOnClipboardTarget) {
        val kindLabel = if (clipboardLinkPrompt.isComic) "漫画" else "小说"
        AlertDialog(
            onDismissRequest = onDismissClipboardPrompt,
            title = { Text("发现拾卷分享") },
            text = {
                Text("检测到剪贴板中的$kindLabel《${clipboardLinkPrompt.displayName}》，是否立即打开？")
            },
            confirmButton = {
                Button(
                    onClick = {
                        when (clipboardLinkPrompt) {
                            is ShijuanDeepLinkTarget.OpenBook ->
                                route = Route.Detail(clipboardLinkPrompt.book, fromSearch = false)
                            is ShijuanDeepLinkTarget.OpenComic ->
                                route = Route.ComicDetail(clipboardLinkPrompt.comic, fromCache = false)
                        }
                        onDismissClipboardPrompt()
                    },
                ) {
                    Text("立即打开")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissClipboardPrompt) {
                    Text("忽略")
                }
            },
        )
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshShelf()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = route !is Route.Main || section != Section.Shelf) {
        if (route !is Route.Main) {
            route = when (val r = route) {
                is Route.ComicRead -> Route.ComicDetail(r.comic, r.fromCache)
                is Route.Reader -> Route.Detail(r.book, r.fromSearch)
                is Route.Detail -> Route.Main
                is Route.ComicDetail -> if (r.fromCache) Route.Cache(fromSettings = true) else Route.Main
                is Route.CustomSourceEdit -> Route.Sources(fromSettings = r.fromSettings)
                is Route.Sources -> if (r.fromSettings) Route.Settings else Route.Main
                is Route.Network -> if (r.fromSettings) Route.Settings else Route.Main
                is Route.Cache -> if (r.fromSettings) Route.Settings else Route.Main
                is Route.About -> Route.Settings
                is Route.Theme -> Route.Settings
                is Route.ExperimentalSettings -> Route.Settings
                is Route.LocalTtsModels -> Route.Settings
                is Route.CloudSync -> Route.Settings
                is Route.Settings -> Route.Main
                is Route.Stats -> Route.Main
                is Route.Notes -> Route.Main
                is Route.BookNotes -> if (r.fromDetail && r.detailBook != null) {
                    Route.Detail(r.detailBook, fromSearch = r.detailFromSearch)
                } else {
                    Route.Notes
                }
                else -> Route.Main
            }
        } else if (section != Section.Shelf) {
            section = Section.Shelf
        }
    }
    var activeUpdateInfo by remember { mutableStateOf<ReleaseInfo?>(null) }
    val openDrawer = { uiScope.launch { drawerState.open() }; Unit }

    // 启动时还原持久化的各站 Cookie（如文库通过凭证、Cloudflare 验证通过凭据）
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val saved = store.allSavedCookies()
            saved.forEach { (host, cookies) ->
                Net.syncCookies(host, cookies)
            }
        }
    }

    // 启动自动检查更新：后台静默检测，有新版本且用户未选择“不再提示”时自动弹出
    LaunchedEffect(Unit) {
        if (store.autoCheckUpdate()) {
            kotlinx.coroutines.delay(1000)
            UpdateManager.checkUpdate().onSuccess { info ->
                if (info.hasUpdate && info.versionName != store.ignoredUpdateVersion()) {
                    activeUpdateInfo = info
                }
            }
        }
    }

    if (activeUpdateInfo != null) {
        UpdateDialog(
            info = activeUpdateInfo!!,
            onDismissRequest = { activeUpdateInfo = null },
            onIgnoreVersion = { ver ->
                store.setIgnoredUpdateVersion(ver)
                activeUpdateInfo = null
            }
        )
    }

    val isPrismTheme = LocalAppThemeStyle.current == AppThemeStyle.Prism
    val isEinkTop = LocalEinkMode.current
    val isReaderRoute = route is Route.Reader || route is Route.ComicRead
    val isVeteranUser = remember(ctx, store.shelfTick, store.comicTick, store.finishedTick) {
        NewYear2027Manager.isVeteranUser(ctx, store)
    }
    val nyBgEnabled = remember(store.newYearBgTick) { store.newYear2027BgEnabled() }
    val nyBgActive = nyBgEnabled && !isReaderRoute && !isEinkTop && isVeteranUser

    var showNewYear2027Dialog by remember { mutableStateOf(false) }
    LaunchedEffect(splashVisible) {
        if (!splashVisible && NewYear2027Manager.shouldShowGreetingDialog(store)) {
            showNewYear2027Dialog = true
        }
    }
    if (showNewYear2027Dialog) {
        val summary2026 = remember(ctx, store.shelfTick, store.comicTick, store.finishedTick) {
            NewYear2027Manager.compute2026Summary(ctx, store)
        }
        NewYear2027GreetingDialog(
            isVeteran = isVeteranUser,
            summary2026 = summary2026,
            onSaveCard = {
                uiScope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        saveNewYear2027Card(ctx, summary2026)
                    }
                    android.widget.Toast.makeText(
                        ctx,
                        if (saved) "已保存 2027 贺卡到相册" else "保存失败，请稍后重试",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            },
            onEnableBgAndDismiss = {
                store.setNewYear2027BgEnabled(true)
                store.markNewYear2027GreetingShown()
                showNewYear2027Dialog = false
            },
            onDismissOnly = {
                store.markNewYear2027GreetingShown()
                showNewYear2027Dialog = false
            },
        )
    }

    val drawerOpenProgress by animateFloatAsState(
        targetValue = if (drawerState.targetValue == DrawerValue.Open) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
        label = "drawerOpen",
    )

    CompositionLocalProvider(LocalNewYear2027BgActive provides nyBgActive) {
    ModalNavigationDrawer(
        drawerState = drawerState,
        // 主界面允许从屏幕左边缘轻划拉出侧边栏
        gesturesEnabled = route is Route.Main,
        drawerContent = {
            SectionDrawer(
                current = section,
                showJm = isJmEnabled,
                openProgress = drawerOpenProgress,
                onPick = { s ->
                    section = s
                    route = Route.Main
                    uiScope.launch { drawerState.close() }
                },
                onOpenCache = {
                    route = Route.Cache()
                    uiScope.launch { drawerState.close() }
                },
                onOpenNotes = {
                    route = Route.Notes
                    uiScope.launch { drawerState.close() }
                },
                onOpenStats = {
                    route = Route.Stats
                    uiScope.launch { drawerState.close() }
                },
                onOpenSettings = {
                    route = Route.Settings
                    uiScope.launch { drawerState.close() }
                },
            )
        },
    ) {
        val showOfflineBar = !online && route !is Route.Reader && route !is Route.ComicRead
        val drawerDepthActive = isPrismTheme && !isEinkTop && drawerOpenProgress > 0.001f
        val drawerCorner = (24f * drawerOpenProgress).dp
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (drawerDepthActive) {
                        Modifier
                            .graphicsLayer {
                                val p = drawerOpenProgress.coerceIn(0f, 1f)
                                val s = 1f - 0.035f * p
                                scaleX = s
                                scaleY = s
                                translationX = 14.dp.toPx() * p
                                shape = RoundedCornerShape(drawerCorner)
                                clip = true
                            }
                    } else Modifier
                )
        ) {
            if (nyBgActive) {
                NewYear2027GlobalBackground(modifier = Modifier.fillMaxSize())
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (showOfflineBar) Modifier.consumeWindowInsets(WindowInsets.statusBars)
                        else Modifier
                    )
            ) {
            if (showOfflineBar) {
                OfflineBar(onRetry = { Offline.refresh(ctx.applicationContext) })
            }

            Box(Modifier.weight(1f)) {
                val isEinkMode = LocalEinkMode.current
                val isMiuixStyle = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
                val isPrismStyle = LocalAppThemeStyle.current == AppThemeStyle.Prism
                val miuixEasing = remember { top.yukonga.miuix.kmp.anim.DecelerateEasing(1.5f) }
                AnimatedContent(
                    targetState = route,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (nyBgActive) Color.Transparent else MaterialTheme.colorScheme.background),
                    transitionSpec = {
                        if (isEinkMode) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else if (isPrismStyle) {
                            // FlClash / Material 3 风格 Shared-Axis + 景深视差缩放转场
                            val initialDepth = routeDepth(initialState)
                            val targetDepth = routeDepth(targetState)
                            val ease = PrismMotion.EmphasizedEasing
                            if (targetDepth > initialDepth) {
                                // Push 进入子页：新页从右侧轻推 + 淡入 + 轻放，旧页向后景深微缩退让
                                (slideInHorizontally(tween(260, easing = ease)) { it / 7 } +
                                    fadeIn(tween(210, easing = ease)) +
                                    scaleIn(tween(260, easing = ease), initialScale = 0.975f)) togetherWith
                                    (slideOutHorizontally(tween(240, easing = ease)) { -it / 16 } +
                                        scaleOut(tween(240, easing = ease), targetScale = 0.955f) +
                                        fadeOut(tween(170, easing = FastOutLinearInEasing)))
                            } else if (targetDepth < initialDepth) {
                                // Pop 返回上级：旧页轻推淡出微缩，底层页从景深恢复到 1.0
                                (slideInHorizontally(tween(250, easing = ease)) { -it / 16 } +
                                    scaleIn(tween(250, easing = ease), initialScale = 0.955f) +
                                    fadeIn(tween(200, easing = ease))) togetherWith
                                    (slideOutHorizontally(tween(220, easing = ease)) { it / 6 } +
                                        scaleOut(tween(200, easing = FastOutLinearInEasing), targetScale = 0.97f) +
                                        fadeOut(tween(150, easing = FastOutLinearInEasing)))
                            } else {
                                // 同级页面切换：FlClash FadeThrough 柔和缩放淡入淡出
                                (fadeIn(tween(220, delayMillis = 50, easing = ease)) +
                                    scaleIn(tween(240, delayMillis = 50, easing = ease), initialScale = 0.965f)) togetherWith
                                    (fadeOut(tween(100, easing = FastOutLinearInEasing)) +
                                        scaleOut(tween(100, easing = FastOutLinearInEasing), targetScale = 0.985f))
                            }
                        } else {
                            val initialDepth = routeDepth(initialState)
                            val targetDepth = routeDepth(targetState)
                            val dur = if (isMiuixStyle) 220 else 280
                            val ease = if (isMiuixStyle) miuixEasing else FastOutSlowInEasing
                            if (targetDepth > initialDepth) {
                                (slideInHorizontally(tween(dur, easing = ease)) { fullWidth -> fullWidth }) togetherWith
                                    (slideOutHorizontally(tween(dur, easing = ease)) { fullWidth -> -fullWidth / 4 } + fadeOut(tween(dur)))
                            } else if (targetDepth < initialDepth) {
                                (slideInHorizontally(tween(dur, easing = ease)) { fullWidth -> -fullWidth / 4 } + fadeIn(tween(dur))) togetherWith
                                    (slideOutHorizontally(tween(dur, easing = ease)) { fullWidth -> fullWidth })
                            } else {
                                (slideInHorizontally(tween(dur, easing = ease)) { fullWidth -> fullWidth / 4 } + fadeIn(tween(dur))) togetherWith
                                    (slideOutHorizontally(tween(dur, easing = ease)) { fullWidth -> -fullWidth / 4 } + fadeOut(tween(dur)))
                            }
                        }
                    },
                    label = "route",
                ) { r ->
                    androidx.compose.material3.Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = if (nyBgActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    ) {
                        when (r) {
                        is Route.Main -> AnimatedContent(
                            targetState = section,
                            transitionSpec = {
                                if (isEinkMode) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else if (isPrismStyle) {
                                    // FlClash 一级主栏招牌 FadeThrough：微缩淡出 + 轻浮淡入，通透不晕人
                                    val ease = PrismMotion.EmphasizedEasing
                                    (fadeIn(tween(220, delayMillis = 55, easing = ease)) +
                                        scaleIn(tween(240, delayMillis = 55, easing = ease), initialScale = 0.962f) +
                                        slideInVertically(tween(240, delayMillis = 55, easing = ease)) { it / 28 }) togetherWith
                                        (fadeOut(tween(105, easing = FastOutLinearInEasing)) +
                                            scaleOut(tween(105, easing = FastOutLinearInEasing), targetScale = 0.982f))
                                } else {
                                    val dur = if (isMiuixStyle) 210 else 260
                                    val ease = if (isMiuixStyle) miuixEasing else FastOutSlowInEasing
                                    if (targetState.ordinal > initialState.ordinal) {
                                        (slideInHorizontally(tween(dur, easing = ease)) { fullWidth -> fullWidth }) togetherWith
                                            (slideOutHorizontally(tween(dur, easing = ease)) { fullWidth -> -fullWidth / 3 } + fadeOut(tween(dur)))
                                    } else {
                                        (slideInHorizontally(tween(dur, easing = ease)) { fullWidth -> -fullWidth }) togetherWith
                                            (slideOutHorizontally(tween(dur, easing = ease)) { fullWidth -> fullWidth / 3 } + fadeOut(tween(dur)))
                                    }
                                }
                            },
                            label = "section",
                        ) { sec ->
                            when (sec) {
                                Section.Shelf -> ShelfScreen(
                                    store = store,
                                    shelf = shelfShown,
                                    records = recordsShown,
                                    comicShelf = comicShelfShown,
                                    comicRecords = comicRecordsShown,
                                    onOpenNovel = { item -> route = Route.Detail(item.book, fromSearch = false) },
                                    onRemoveNovel = { item ->
                                        store.removeFromShelf(item.book.url, item.book.sourceId)
                                        refreshShelf()
                                    },
                                    onOpenNovelRecord = { rec -> route = Route.Detail(rec.book, fromSearch = false) },
                                    onRemoveNovelRecord = { book ->
                                        store.removeRecord(book)
                                        refreshShelf()
                                    },
                                    onBrowseNovel = {
                                        section = Section.Novel
                                    },
                                    onOpenComic = { c -> route = Route.ComicDetail(c) },
                                    onRemoveComic = { c ->
                                        store.removeComicFromShelf(c)
                                        refreshShelf()
                                    },
                                    onOpenComicRecord = { rec -> route = Route.ComicDetail(rec.comic) },
                                    onBrowseComic = {
                                        section = Section.Comic
                                    },
                                    onOpenDrawer = openDrawer,
                                    offline = !online,
                                    onImportSuccess = { refreshShelf() },
                                )
                                Section.Novel -> SearchScreen(
                                    store = store,
                                    enabled = enabled,
                                    onOpenBook = { route = Route.Detail(it, fromSearch = true) },
                                    onOpenDrawer = openDrawer,
                                    onBack = null,
                                    searchState = searchState,
                                )
                                Section.Comic -> ComicScreen(
                                    store = store,
                                    onOpen = { route = Route.ComicDetail(it) },
                                    onOpenDrawer = openDrawer,
                                    offline = !online,
                                    onOpenCache = { route = Route.Cache() },
                                    state = comicSearchState,
                                )
                                Section.JM -> JmComicScreen(
                                    store = store,
                                    onOpen = { route = Route.ComicDetail(it) },
                                    onOpenDrawer = openDrawer,
                                    offline = !online,
                                    state = jmComicState,
                                )
                            }
                        }

                        is Route.Search -> SearchScreen(
                            store = store,
                            enabled = enabled,
                            onOpenBook = { route = Route.Detail(it, fromSearch = true) },
                            onOpenDrawer = openDrawer,
                            onBack = { route = Route.Main },
                            searchState = searchState,
                        )

                        is Route.Sources -> SourcesScreen(
                            store = store,
                            enabled = enabled,
                            onToggle = { id, on -> enabled = store.setSourceEnabled(id, on) },
                            onOpenDrawer = openDrawer,
                            onBack = { route = if (r.fromSettings) Route.Settings else Route.Main },
                            onAddSource = { route = Route.CustomSourceEdit(null, fromSettings = r.fromSettings) },
                            onEditSource = { src -> route = Route.CustomSourceEdit(src.id, fromSettings = r.fromSettings) },
                        )

                        is Route.Theme -> ThemeSettingsScreen(store = store, onBack = { route = Route.Settings })

                        is Route.About -> AboutScreen(
                            jmEnabled = isJmEnabled,
                            onJmEnabledChanged = { enabled ->
                                store.setJmEnabled(enabled)
                                isJmEnabled = enabled
                                if (!enabled && section == Section.JM) section = Section.Shelf
                            },
                            onBack = { route = Route.Settings },
                        )

                        is Route.ExperimentalSettings -> ExperimentalSettingsScreen(
                            store = store,
                            onBack = { route = Route.Settings },
                        )

                        is Route.LocalTtsModels -> LocalTtsModelsScreen(
                            store = store,
                            onBack = { route = Route.Settings },
                        )

                        is Route.CloudSync -> CloudSyncScreen(
                            store = store,
                            onBack = { route = Route.Settings },
                        )

                        is Route.Settings -> SettingsScreen(
                            store = store,
                            onBack = {
                                route = Route.Main
                            },
                            onOpenNetwork = { route = Route.Network(fromSettings = true) },
                            onOpenCache = { route = Route.Cache(fromSettings = true) },
                            onOpenSources = { route = Route.Sources(fromSettings = true) },
                            onOpenTheme = { route = Route.Theme },
                            onOpenAbout = { route = Route.About },
                            onOpenExperimentalSettings = { route = Route.ExperimentalSettings },
                            onOpenLocalTtsModels = { route = Route.LocalTtsModels },
                            onOpenCloudSync = { route = Route.CloudSync },
                            jmEnabled = isJmEnabled,
                            onJmEnabledChanged = { enabled ->
                                store.setJmEnabled(enabled)
                                isJmEnabled = enabled
                                if (!enabled && section == Section.JM) section = Section.Shelf
                            },
                            onShowUpdate = { activeUpdateInfo = it },
                        )

                        is Route.Stats -> StatsScreen(
                            store = store,
                            onBack = { route = Route.Main },
                            onOpenBook = { b -> route = Route.Detail(b, fromSearch = false) },
                            onOpenComic = { c -> route = Route.ComicDetail(c, fromCache = false) },
                        )

                        is Route.Notes -> NotesCenterScreen(
                            store = store,
                            onBack = { route = Route.Main },
                            onOpenBookNotes = { summary ->
                                route = Route.BookNotes(
                                    bookUrl = summary.bookUrl,
                                    bookTitle = summary.bookTitle,
                                    bookAuthor = summary.bookAuthor,
                                    sourceId = summary.sourceId,
                                    bookCover = summary.bookCover,
                                    fromDetail = false,
                                )
                            },
                            onJumpToReader = { bookUrl, chIdx, fallbackTitle, fallbackAuthor, fallbackSourceId, fallbackCover ->
                                val book = store.findBookByUrl(bookUrl) ?: Book(
                                    name = fallbackTitle.ifBlank { "未命名书籍" },
                                    author = fallbackAuthor,
                                    cover = fallbackCover,
                                    url = bookUrl,
                                    sourceId = fallbackSourceId,
                                )
                                val cachedToc = store.loadToc(book.url)
                                if (cachedToc.isNotEmpty()) {
                                    val safeIdx = chIdx.coerceIn(0, cachedToc.lastIndex)
                                    val page = store.loadBookPage(book.url, safeIdx)
                                    route = Route.Reader(book, cachedToc, safeIdx, page, fromSearch = false)
                                } else {
                                    route = Route.Detail(book, fromSearch = false)
                                }
                            },
                        )

                        is Route.BookNotes -> BookNotesScreen(
                            store = store,
                            bookUrl = r.bookUrl,
                            fallbackTitle = r.bookTitle,
                            fallbackAuthor = r.bookAuthor,
                            fallbackSourceId = r.sourceId,
                            fallbackCover = r.bookCover,
                            onBack = {
                                route = if (r.fromDetail && r.detailBook != null) {
                                    Route.Detail(r.detailBook, fromSearch = r.detailFromSearch)
                                } else {
                                    Route.Notes
                                }
                            },
                            onJumpToReader = { bookUrl, chIdx, fallbackTitle, fallbackAuthor, fallbackSourceId, fallbackCover ->
                                val book = r.detailBook?.takeIf { it.url == bookUrl }
                                    ?: store.findBookByUrl(bookUrl)
                                    ?: Book(
                                        name = fallbackTitle.ifBlank { "未命名书籍" },
                                        author = fallbackAuthor,
                                        cover = fallbackCover,
                                        url = bookUrl,
                                        sourceId = fallbackSourceId,
                                    )
                                val cachedToc = store.loadToc(book.url)
                                if (cachedToc.isNotEmpty()) {
                                    val safeIdx = chIdx.coerceIn(0, cachedToc.lastIndex)
                                    val page = store.loadBookPage(book.url, safeIdx)
                                    route = Route.Reader(book, cachedToc, safeIdx, page, fromSearch = r.detailFromSearch)
                                } else {
                                    route = Route.Detail(book, fromSearch = r.detailFromSearch)
                                }
                            },
                        )

                        is Route.Cache -> CacheScreen(
                            store = store,
                            onBack = { route = if (r.fromSettings) Route.Settings else Route.Main },
                            onOpenComic = { c -> route = Route.ComicDetail(c, fromCache = r.fromSettings) },
                            onOpenNovel = { b -> route = Route.Detail(b, fromSearch = false) },
                        )

                        is Route.Network -> NetworkScreen(
                            store = store,
                            onBack = { route = if (r.fromSettings) Route.Settings else Route.Main },
                        )

                        is Route.CustomSourceEdit -> CustomSourceEditScreen(
                            initial = r.id?.let { Sources.byId(it) },
                            onBack = { route = Route.Sources(fromSettings = r.fromSettings) },
                            onSaved = {
                                enabled = store.enabledSources()
                                route = Route.Sources(fromSettings = r.fromSettings)
                            },
                            onDeleted = {
                                enabled = store.enabledSources()
                                route = Route.Sources(fromSettings = r.fromSettings)
                            },
                        )

                        is Route.Detail -> DetailScreen(
                            book = r.book,
                            store = store,
                            onBack = { route = Route.Main },
                            onRead = { book, chapters, idx, initPage ->
                                route = Route.Reader(book, chapters, idx, initPage, fromSearch = r.fromSearch)
                            },
                            onShelfChanged = { refreshShelf() },
                            onOpenNotes = { book ->
                                route = Route.BookNotes(
                                    bookUrl = book.url,
                                    bookTitle = book.name,
                                    bookAuthor = book.author,
                                    sourceId = book.sourceId,
                                    bookCover = book.cover,
                                    fromDetail = true,
                                    detailBook = book,
                                    detailFromSearch = r.fromSearch,
                                )
                            },
                        )

                        is Route.Reader -> ReaderScreen(
                            book = r.book,
                            chapters = r.chapters,
                            startIndex = r.index,
                            initialPage = r.initialPage,
                            store = store,
                            onBack = { route = Route.Detail(r.book, fromSearch = r.fromSearch) },
                            onSwitchBook = { other ->
                                if (other.url.isNotBlank() && other.url != r.book.url && other.name == r.book.name) {
                                    store.notesStore.migrateBookUrl(r.book.url, other)
                                }
                                route = Route.Detail(other, fromSearch = r.fromSearch)
                            },
                            onProgress = { ci, cn, p, page, total ->
                                store.updateProgress(r.book, ci, cn, p, page, total)
                                refreshShelf()
                            },
                        )

                        is Route.ComicDetail -> ComicDetailScreen(
                            comic = r.comic,
                            store = store,
                            onBack = { route = if (r.fromCache) Route.Cache(fromSettings = true) else Route.Main },
                            onRead = { c, chs, idx, initPage -> route = Route.ComicRead(c, chs, idx, initPage, fromCache = r.fromCache) },
                            onShelfChanged = { refreshShelf() },
                            onSearchSimilar = { kw ->
                                comicSearchState.query = kw
                                comicSearchState.fromRank = false
                                comicSearchState.searchToken++
                                comicSearchState.tab = 0
                                section = Section.Comic
                                route = Route.Main
                            },
                        )

                        is Route.ComicRead -> ComicReaderScreen(
                            comic = r.comic,
                            chapters = r.chapters,
                            startIndex = r.index,
                            store = store,
                            onBack = { route = Route.ComicDetail(r.comic, fromCache = r.fromCache) },
                            initialPage = r.initialPage,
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

