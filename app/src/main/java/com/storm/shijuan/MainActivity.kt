package com.storm.shijuan

import android.os.Bundle
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.storm.shijuan.data.*
import com.storm.shijuan.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var appStore: Store? = null
    private var pendingDeepLink by mutableStateOf<ShijuanDeepLinkTarget?>(null)
    private var clipboardLinkPrompt by mutableStateOf<ShijuanDeepLinkTarget?>(null)
    private var lastHandledClipboardLink: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
        pendingDeepLink = parseIntentTarget(intent)
        val store = Store(this)
        appStore = store
        val launchCount = if (savedInstanceState == null) {
            store.incrementAndGetAppLaunchCount()
        } else {
            store.getAppLaunchCount()
        }
        val isEasterEggSplash = com.storm.shijuan.ui.SlimMascotTips.isEasterEggLaunch(launchCount)
        com.storm.shijuan.data.DevLog.init(this, store.isDevModeEnabled)
        setContent {
            val style = store.currentThemeStyle
            val mode = store.currentThemeMode
            val customSeedColor = store.customThemeSeedColor
            val dark = when (mode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            val isLiquidGlass = store.isLiquidGlassEnabled
            val isEinkMode = store.isEinkModeEnabled
            val isEinkDark = store.isEinkDarkBackground
            val isMascotEnabled = store.isMascotEnabled
            val globalFontId = store.globalFontId
            var showMascotSplash by remember {
                mutableStateOf(savedInstanceState == null && isMascotEnabled && !isEinkMode && pendingDeepLink == null)
            }
            ShijuanTheme(
                style = style,
                dark = dark,
                customSeedColor = customSeedColor,
                isLiquidGlass = isLiquidGlass,
                isEinkMode = isEinkMode,
                isEinkDark = isEinkDark,
                isMascotEnabled = isMascotEnabled,
                globalFontId = globalFontId,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    LiquidGlassAtmosphere(modifier = Modifier.fillMaxSize(), enabled = isLiquidGlass && !isEinkMode) {
                        ShijuanApp(
                            store = store,
                            pendingDeepLink = pendingDeepLink,
                            onDeepLinkConsumed = { pendingDeepLink = null },
                            clipboardLinkPrompt = clipboardLinkPrompt,
                            onDismissClipboardPrompt = { clipboardLinkPrompt = null },
                        )
                    }
                    SlimSplashOverlay(
                        visible = showMascotSplash,
                        onDismiss = { showMascotSplash = false },
                        easterEgg = isEasterEggSplash,
                        launchCount = launchCount,
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        appStore?.let { CloudSyncManager.autoSyncOnPause(this, it, forceAfterReader = false) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseIntentTarget(intent)?.let { target ->
            pendingDeepLink = target
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // Android 10+ 仅在窗口获得焦点后允许读取系统剪贴板
        window.decorView.postDelayed({
            checkClipboardForShijuanLink()
        }, 180L)
    }

    private fun parseIntentTarget(intent: android.content.Intent?): ShijuanDeepLinkTarget? {
        if (intent == null) return null
        return ShijuanDeepLink.parse(intent.dataString)
            ?: ShijuanDeepLink.extractFromText(intent.getStringExtra(android.content.Intent.EXTRA_TEXT))
    }

    private fun checkClipboardForShijuanLink() {
        runCatching {
            val cm = getSystemService(android.content.ClipboardManager::class.java) ?: return
            if (!cm.hasPrimaryClip()) return
            val clip = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
            val target = ShijuanDeepLink.extractFromText(text) ?: return
            val key = target.rawLink.trim()
            if (key.isEmpty() || key == lastHandledClipboardLink) return
            lastHandledClipboardLink = key
            clipboardLinkPrompt = target
        }
    }
}

/** 侧边栏导航：书架（综合默认首页） / 小说 / 漫画 */
enum class Section(val label: String, val desc: String, val icon: ImageVector) {
    Shelf("书架", "综合书架 本地导入 畅读", Icons.Rounded.CollectionsBookmark),
    Novel("小说", "多源搜索 极速聚合", Icons.Rounded.Book),
    Comic("漫画", "动漫屋 漫画人 极速聚合", Icons.Rounded.PhotoLibrary),
    JM("JM源", "JMcomic 禁漫 单源独享", Icons.Rounded.AutoAwesome),
}

sealed class Route {
    data object Main : Route()
    data object Search : Route()
    data class Sources(val fromSettings: Boolean = false) : Route()
    data object Settings : Route()
    data object Stats : Route()
    data object Theme : Route()
    data object About : Route()
    data object ExperimentalSettings : Route()
    data object LocalTtsModels : Route()
    data object CloudSync : Route()
    data class Cache(val fromSettings: Boolean = false) : Route()
    data class Network(val fromSettings: Boolean = true) : Route()
    /** 自定义书源编辑；id 为 null 表示新建 */
    data class CustomSourceEdit(val id: String? = null, val fromSettings: Boolean = false) : Route()
    data object Notes : Route()
    data class BookNotes(
        val bookUrl: String,
        val bookTitle: String = "",
        val bookAuthor: String = "",
        val sourceId: String = "",
        val bookCover: String = "",
        val fromDetail: Boolean = false,
        val detailBook: Book? = null,
        val detailFromSearch: Boolean = false,
    ) : Route()
    data class Detail(val book: Book, val fromSearch: Boolean = false) : Route()
    data class Reader(val book: Book, val chapters: List<Chapter>, val index: Int, val initialPage: Int = 0, val fromSearch: Boolean = false) : Route()
    data class ComicDetail(val comic: Comic, val fromCache: Boolean = false) : Route()
    data class ComicRead(
        val comic: Comic,
        val chapters: List<ComicChapter>,
        val index: Int,
        val initialPage: Int = 0,
        val fromCache: Boolean = false,
    ) : Route()
}

private fun routeDepth(r: Route): Int = when (r) {
    is Route.Main -> 0
    is Route.Search -> 1
    is Route.Settings -> 1
    is Route.Stats -> 1
    is Route.Notes -> 1
    is Route.BookNotes -> 2
    is Route.Theme -> 2
    is Route.About -> 2
    is Route.ExperimentalSettings -> 2
    is Route.LocalTtsModels -> 2
    is Route.CloudSync -> 2
    is Route.Detail -> 1
    is Route.ComicDetail -> if (r.fromCache) 3 else 1
    is Route.Cache -> if (r.fromSettings) 2 else 1
    is Route.Network -> if (r.fromSettings) 2 else 1
    is Route.Sources -> if (r.fromSettings) 2 else 1
    is Route.Reader -> 2
    is Route.ComicRead -> if (r.fromCache) 4 else 2
    is Route.CustomSourceEdit -> if (r.fromSettings) 3 else 2
}

@Composable
fun ShijuanApp(
    store: Store,
    pendingDeepLink: ShijuanDeepLinkTarget? = null,
    onDeepLinkConsumed: () -> Unit = {},
    clipboardLinkPrompt: ShijuanDeepLinkTarget? = null,
    onDismissClipboardPrompt: () -> Unit = {},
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
        ShelfUpdateManager.syncPeriodicSchedule(ctx, store.isShelfUpdateCheckEnabled())
        ShelfUpdateManager.autoCheckOnLaunch(ctx, store) { res ->
            if (res.newlyNotified.isNotEmpty()) {
                uiScope.launch { refreshShelf() }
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
    val drawerOpenProgress by animateFloatAsState(
        targetValue = if (drawerState.targetValue == DrawerValue.Open) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
        label = "drawerOpen",
    )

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
        Column(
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
                .then(
                    if (showOfflineBar) Modifier.consumeWindowInsets(WindowInsets.statusBars)
                    else Modifier
                )
        ) {
            if (showOfflineBar) {
                OfflineBar(onRetry = { Offline.refresh(ctx.applicationContext) })
            }

            Box(Modifier.weight(1f)) {
                val isLiquidGlass = LocalLiquidGlassEnabled.current
                val isEinkMode = LocalEinkMode.current
                val isMiuixStyle = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
                val isPrismStyle = LocalAppThemeStyle.current == AppThemeStyle.Prism
                val miuixEasing = remember { top.yukonga.miuix.kmp.anim.DecelerateEasing(1.5f) }
                AnimatedContent(
                    targetState = route,
                    modifier = Modifier.fillMaxSize().background(if (isLiquidGlass) Color.Transparent else MaterialTheme.colorScheme.background),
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
                        color = MaterialTheme.colorScheme.background,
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

/** 断网时的常驻提示条：说清楚现在是离线、能看到什么，并给一个手动重测 */
@Composable
private fun OfflineBar(onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "📴 离线模式，只显示本机已存内容",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(
                    "重新检测",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * 侧边栏：小说 / 漫画模式切换、缓存、设置。
 */
@Composable
private fun SectionDrawer(
    current: Section,
    showJm: Boolean = false,
    openProgress: Float = 1f,
    onPick: (Section) -> Unit,
    onOpenCache: () -> Unit = {},
    onOpenNotes: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val isEink = LocalEinkMode.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val sections = remember(showJm) {
        if (showJm) Section.entries else Section.entries.filter { it != Section.JM }
    }

    if (isMiuix || isEink) {
        ModalDrawerSheet(
            drawerShape = RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp),
            modifier = Modifier.width(312.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Spacer(Modifier.statusBarsPadding())
                    Spacer(Modifier.height(16.dp))
                    Column(Modifier.padding(start = 28.dp, end = 20.dp)) {
                        Text("拾卷", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text("看小说，也看漫画", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(20.dp))

                    sections.forEach { s ->
                        val on = s == current
                        val itemShape = RoundedCornerShape(16.dp)
                        val itemBg = when {
                            !on -> Color.Transparent
                            isMiuix -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                        }
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                                .fillMaxWidth()
                                .clip(itemShape)
                                .background(itemBg)
                                .clickable { onPick(s) }
                                .padding(horizontal = 16.dp, vertical = 22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = s.icon,
                                contentDescription = s.label,
                                tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(16.dp))
                            Text(
                                text = s.label,
                                fontSize = 20.sp,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (on && isMiuix) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "已选择",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onOpenCache() }
                            .padding(horizontal = 16.dp, vertical = 22.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.FolderOpen, "下载", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(16.dp))
                        Text("下载", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    }
                }

                HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onOpenNotes() }
                        .padding(horizontal = 16.dp, vertical = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.EditNote, "笔记", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text("笔记", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                }

                Row(
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onOpenStats() }
                        .padding(horizontal = 16.dp, vertical = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.BarChart, "统计", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text("统计", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                }

                Row(
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onOpenSettings() }
                        .padding(horizontal = 16.dp, vertical = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Settings, "设置", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text("设置", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.navigationBarsPadding())
                Spacer(Modifier.height(8.dp))
            }
        }
        return
    }

    // ── 仅 Prism 主题：FlClash 同款「伪液态玻璃」悬浮胶囊侧栏（像素级玻璃遮罩 + 柔和配色） ──
    val primary = MaterialTheme.colorScheme.primary
    val activeAccent = if (isDark) {
        androidx.compose.ui.graphics.lerp(primary, Color.White, 0.14f)
    } else {
        androidx.compose.ui.graphics.lerp(primary, Color.White, 0.24f)
    }
    val drawerBg = if (isDark) Color(0xFF111318) else MaterialTheme.colorScheme.surfaceContainerLow
    val glassContainerColor = if (isDark) Color(0xFF1D2028).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.92f)
    val glassBorderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
        } else {
            listOf(Color.White.copy(alpha = 0.96f), Color.Black.copy(alpha = 0.06f))
        },
    )
    val glassGlossBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.04f), Color.Transparent)
        } else {
            listOf(Color.White.copy(alpha = 0.40f), Color.Transparent)
        },
    )

    val outerShape = prismShape(28.dp)
    val pillShape = prismShape(22.dp)
    val itemHeight = 60.dp
    val density = LocalDensity.current
    val itemHeightPx = with(density) { itemHeight.toPx() }
    val selectedIndex = sections.indexOf(current).coerceAtLeast(0)
    val maxOffsetPx = (sections.lastIndex.coerceAtLeast(0) * itemHeightPx)
    var isDragging by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(selectedIndex * itemHeightPx) }
    var dragVelocityTarget by remember { mutableFloatStateOf(0f) }
    val pillOffsetPx by animateFloatAsState(
        targetValue = if (isDragging) dragOffsetPx else selectedIndex * itemHeightPx,
        animationSpec = if (isDragging) {
            spring(dampingRatio = 0.88f, stiffness = 1600f)
        } else {
            spring(dampingRatio = 0.72f, stiffness = 360f)
        },
        label = "drawerGlassPillY",
    )
    val dragProgress by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 380f),
        label = "drawerGlassDragProgress",
    )
    val velocityStretch by animateFloatAsState(
        targetValue = if (isDragging) dragVelocityTarget else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "drawerGlassStretch",
    )
    val haptic = LocalHapticFeedback.current
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnPick by rememberUpdatedState(onPick)

    val activeIndex = if (isDragging) {
        (dragOffsetPx / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
    } else {
        selectedIndex
    }
    var lastHapticIndex by remember { mutableIntStateOf(selectedIndex) }

    // 胶囊本体颜色保持静息与拖动一致（纯净中性磨砂灰，不使用 Android shadow 避免半透明内部透出灰块）
    val pillColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.065f)
    val pillFillBrush = Brush.verticalGradient(
        colors = listOf(pillColor, pillColor),
    )
    val pillBorderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(
                Color.White.copy(alpha = 0.08f + 0.16f * dragProgress),
                Color.White.copy(alpha = 0.02f + 0.06f * dragProgress),
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.35f + 0.50f * dragProgress),
                Color.Black.copy(alpha = 0.04f + 0.06f * dragProgress),
            )
        },
    )

    ModalDrawerSheet(
        drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
        drawerContainerColor = drawerBg,
        modifier = Modifier.width(312.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                // 顶部标题区（随侧栏打开柔和浮入）
                val p0 = openProgress.coerceIn(0f, 1f)
                val p1 = ((openProgress - 0.08f) / 0.92f).coerceIn(0f, 1f)
                val p2 = ((openProgress - 0.16f) / 0.84f).coerceIn(0f, 1f)
                Column(
                    Modifier
                        .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 18.dp)
                        .graphicsLayer {
                            alpha = 0.25f + 0.75f * p0
                            translationX = -14.dp.toPx() * (1f - p0)
                        },
                ) {
                    Text(
                        "拾卷",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "看小说，也看漫画",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 1. 伪液态玻璃悬浮主导航胶囊（支持点击与上下滑动切换）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = 0.20f + 0.80f * p1
                            translationX = -20.dp.toPx() * (1f - p1)
                            val s = 0.96f + 0.04f * p1
                            scaleX = s
                            scaleY = s
                        }
                        .shadow(
                            elevation = if (isDark) 16.dp else 12.dp,
                            shape = outerShape,
                            ambientColor = primary.copy(alpha = 0.14f),
                            spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.14f),
                        )
                        .clip(outerShape)
                        .background(glassContainerColor)
                        .background(glassGlossBrush)
                        .border(width = 1.dp, brush = glassBorderBrush, shape = outerShape)
                        .padding(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(sections.size, itemHeightPx) {
                                detectVerticalDragGestures(
                                    onDragStart = { offset ->
                                        isDragging = true
                                        dragVelocityTarget = 0f
                                        val cur = pillOffsetPx
                                        dragOffsetPx = cur
                                        lastHapticIndex = (cur / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                        if (offset.y < cur || offset.y > cur + itemHeightPx) {
                                            val jumped = (offset.y - itemHeightPx / 2f).coerceIn(0f, maxOffsetPx)
                                            dragOffsetPx = jumped
                                            val newIdx = (jumped / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                            if (newIdx != lastHapticIndex) {
                                                lastHapticIndex = newIdx
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        }
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        val next = (dragOffsetPx + dragAmount).coerceIn(0f, maxOffsetPx)
                                        dragOffsetPx = next
                                        dragVelocityTarget = (kotlin.math.abs(dragAmount) / 36f).coerceIn(0f, 1f)
                                        val newIdx = (next / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                        if (newIdx != lastHapticIndex) {
                                            lastHapticIndex = newIdx
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                    onDragEnd = {
                                        val target = (dragOffsetPx / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                        dragVelocityTarget = 0f
                                        isDragging = false
                                        if (target != currentSelectedIndex) {
                                            currentOnPick(sections[target])
                                        }
                                    },
                                    onDragCancel = {
                                        dragVelocityTarget = 0f
                                        isDragging = false
                                    },
                                )
                            },
                    ) {
                        // 上下滑动的 FlClash 伪液态玻璃滑块：像素级遮罩裁切（仅玻璃滑块覆盖到的文字/图标变主色）
                        val baseScale = 1f + 0.055f * dragProgress
                        val stretchY = baseScale + 0.045f * velocityStretch
                        val squeezeX = baseScale - 0.020f * velocityStretch
                        val pillRadiusPx = with(density) { 22.dp.toPx() }
                        val buildPillClipPath: (Float) -> Path = { totalWidth ->
                            val w = totalWidth * squeezeX
                            val h = itemHeightPx * stretchY
                            val cx = totalWidth / 2f
                            val cy = pillOffsetPx + itemHeightPx / 2f
                            Path().apply {
                                addRoundRect(
                                    RoundRect(
                                        left = cx - w / 2f,
                                        top = cy - h / 2f,
                                        right = cx + w / 2f,
                                        bottom = cy + h / 2f,
                                        cornerRadius = CornerRadius(pillRadiusPx, pillRadiusPx),
                                    ),
                                )
                            }
                        }

                        // 1) 底层：玻璃胶囊底板（去掉 Modifier.shadow，避免半透明胶囊内部透出灰色投影块）
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(0, pillOffsetPx.roundToInt()) }
                                .graphicsLayer {
                                    scaleX = squeezeX
                                    scaleY = stretchY
                                }
                                .fillMaxWidth()
                                .height(itemHeight)
                                .clip(pillShape)
                                .background(pillFillBrush)
                                .border(
                                    width = (0.8f + 0.4f * dragProgress).dp,
                                    brush = pillBorderBrush,
                                    shape = pillShape,
                                ),
                        )

                        // 2) 中层：未选中态图标与文字（用 ClipOp.Difference 镂空玻璃滑块区域，避免叠字重影）
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawWithContent {
                                    clipPath(buildPillClipPath(size.width), clipOp = ClipOp.Difference) {
                                        this@drawWithContent.drawContent()
                                    }
                                },
                        ) {
                            sections.forEach { s ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(itemHeight)
                                        .clip(pillShape)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) { onPick(s) }
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = s.icon,
                                        contentDescription = s.label,
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                        modifier = Modifier.size(23.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = s.label,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // 3) 顶层：选中主色图标与文字（用 ClipOp.Intersect 严格裁切在玻璃滑块内，实现“玻璃扫过逐像素变色”）
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawWithContent {
                                    clipPath(buildPillClipPath(size.width), clipOp = ClipOp.Intersect) {
                                        this@drawWithContent.drawContent()
                                    }
                                },
                        ) {
                            sections.forEach { s ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(itemHeight)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = s.icon,
                                        contentDescription = null,
                                        tint = activeAccent,
                                        modifier = Modifier.size(23.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = s.label,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = activeAccent,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // 2. 底部工具栏伪液态玻璃悬浮胶囊（下载 / 设置），固定在侧边栏最底部
            val pBottom = ((openProgress - 0.16f) / 0.84f).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = 0.20f + 0.80f * pBottom
                        translationX = -24.dp.toPx() * (1f - pBottom)
                        val s = 0.96f + 0.04f * pBottom
                        scaleX = s
                        scaleY = s
                    }
                    .shadow(
                        elevation = if (isDark) 14.dp else 10.dp,
                        shape = outerShape,
                        ambientColor = primary.copy(alpha = 0.10f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.40f else 0.12f),
                    )
                    .clip(outerShape)
                    .background(glassContainerColor)
                    .background(glassGlossBrush)
                    .border(width = 1.dp, brush = glassBorderBrush, shape = outerShape)
                    .padding(6.dp),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(pillShape)
                            .prismPressable(onClick = onOpenCache, pressScale = 0.965f)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = "下载",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = "下载",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(pillShape)
                            .prismPressable(onClick = onOpenNotes, pressScale = 0.965f)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.EditNote,
                            contentDescription = "笔记",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = "笔记",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(pillShape)
                            .prismPressable(onClick = onOpenStats, pressScale = 0.965f)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BarChart,
                            contentDescription = "统计",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = "统计",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(pillShape)
                            .prismPressable(onClick = onOpenSettings, pressScale = 0.965f)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "设置",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = "设置",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
