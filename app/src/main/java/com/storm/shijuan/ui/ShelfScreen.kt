package com.storm.shijuan.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.Book
import com.storm.shijuan.data.BookImportManager
import com.storm.shijuan.data.ImportTask
import com.storm.shijuan.data.Comic
import com.storm.shijuan.data.ComicDownloader
import com.storm.shijuan.data.ComicRecord
import com.storm.shijuan.data.DetectionResult
import com.storm.shijuan.data.ImportType
import com.storm.shijuan.data.LocalImporter
import com.storm.shijuan.data.ReadingRecord
import com.storm.shijuan.data.ShelfItem
import com.storm.shijuan.data.ShelfUpdateManager
import com.storm.shijuan.data.ShelfUpdateRecord
import com.storm.shijuan.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 综合书架（默认首页）：
 *  - 顶部小说书架
 *  - 底部漫画书架
 *  - 右下角浮动导入按钮（支持 EPUB、TXT、PDF）
 *  - 智能类型识别与选择弹窗
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ShelfScreen(
    store: Store,
    shelf: List<ShelfItem>,
    records: List<ReadingRecord>,
    comicShelf: List<Comic>,
    comicRecords: List<ComicRecord>,
    onOpenNovel: (ShelfItem) -> Unit,
    onRemoveNovel: (ShelfItem) -> Unit,
    onOpenNovelRecord: (ReadingRecord) -> Unit,
    onRemoveNovelRecord: (Book) -> Unit,
    onBrowseNovel: () -> Unit,
    onOpenComic: (Comic) -> Unit,
    onRemoveComic: (Comic) -> Unit,
    onOpenComicRecord: (ComicRecord) -> Unit,
    onBrowseComic: () -> Unit,
    onOpenDrawer: () -> Unit = {},
    offline: Boolean = false,
    onImportSuccess: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isLiquidGlass = LocalLiquidGlassEnabled.current
    val finishedKeys = remember(store.finishedTick) { store.finishedKeys() }
    val updateRecords = remember(store.shelfUpdateTick) { store.shelfUpdateRecords() }
    val checkingUpdates = ShelfUpdateManager.isChecking
    val isDarkShelfBg = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val updateGreenText = if (LocalEinkMode.current) {
        MaterialTheme.colorScheme.onBackground
    } else if (isDarkShelfBg) {
        Color(0xFF4ADE80)
    } else {
        Color(0xFF15803D)
    }

    fun triggerUpdateCheck() {
        if (checkingUpdates) return
        if (offline) {
            Toast.makeText(context, "当前处于离线模式，联网后可检查更新", Toast.LENGTH_SHORT).show()
            return
        }
        val appCtx = context.applicationContext
        ShelfUpdateManager.launchManualCheck(appCtx, store) { res ->
            val errCount = res.failedCount + res.timedOutCount
            val msg = when {
                res.newlyNotified.isNotEmpty() -> "发现 ${res.newlyNotified.size} 本作品更新了新章节"
                res.totalUnreadBooks > 0 -> "当前有 ${res.totalUnreadBooks} 本作品有未看更新"
                res.checkedCount == 0 && errCount > 0 -> "检查失败（$errCount 本书源异常或超时），已保留原更新状态"
                res.checkedCount == 0 -> "书架暂无可检查更新的在线作品"
                errCount > 0 -> "已检查 ${res.checkedCount} 本，另有 $errCount 本书源异常或超时"
                else -> "书架作品均为最新"
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var pendingDetection by remember { mutableStateOf<DetectionResult?>(null) }
    val importTask = BookImportManager.currentTask

    fun startImport(uri: Uri, fileName: String, type: ImportType) {
        BookImportManager.startImport(context, uri, fileName, type, store) {
            onImportSuccess()
        }
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = LocalImporter.getFileName(context, uri)
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext == "json") {
                scope.launch {
                    val (count, msg) = withContext(Dispatchers.IO) {
                        com.storm.shijuan.data.CustomSources.importJsonUri(context, uri)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
                return@rememberLauncherForActivityResult
            }
            scope.launch(Dispatchers.IO) {
                val det = LocalImporter.detectType(context, uri)
                withContext(Dispatchers.Main) {
                    if (det.type == ImportType.UNSURE) {
                        pendingUri = uri
                        pendingDetection = det
                    } else {
                        startImport(uri, det.fileName, det.type)
                    }
                }
            }
        }
    }

    // 小说：不在书架上的记忆
    val offShelfNovels = remember(shelf, records) {
        val keys = shelf.map { it.book.url + it.book.sourceId }.toSet()
        records.filter { (it.book.url + it.book.sourceId) !in keys }
    }

    val cleanComicShelf = remember(comicShelf) { comicShelf.filter { it.sourceId != "jm" } }
    val cleanComicRecords = remember(comicRecords) { comicRecords.filter { it.comic.sourceId != "jm" } }

    // 漫画：不在书架上的记忆（JM 源漫画永不显示在综合书架）
    val offShelfComics = remember(cleanComicShelf, cleanComicRecords) {
        val keys = cleanComicShelf.map { it.url + it.sourceId }.toSet()
        cleanComicRecords.filter { (it.comic.url + it.comic.sourceId) !in keys }
    }

    var menuForNovel by remember { mutableStateOf<ShelfItem?>(null) }
    var menuForComic by remember { mutableStateOf<Comic?>(null) }
    var confirmRemoveNovel by remember { mutableStateOf<ShelfItem?>(null) }
    var confirmRemoveComic by remember { mutableStateOf<Comic?>(null) }

    data class NoticeItem(val id: String, val content: String, val createdAt: Long)
    var notices by remember { mutableStateOf<List<NoticeItem>>(emptyList()) }
    var showNoticeDialog by remember { mutableStateOf(false) }
    var readNoticeId by remember { mutableStateOf(store.readNoticeId()) }

    LaunchedEffect(store.isNoticeEnabled, offline) {
        if (!store.isNoticeEnabled || offline) return@LaunchedEffect
        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                val r = com.storm.shijuan.data.Net.get(store.noticeUrl(), useCache = false, fast = true, timeoutMs = 5000L)
                if (!r.ok) return@runCatching emptyList<NoticeItem>()
                val obj = org.json.JSONObject(r.body)
                val arr = obj.optJSONArray("notices") ?: return@runCatching emptyList<NoticeItem>()
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id")
                        val content = o.optString("content").trim()
                        val createdAt = o.optLong("createdAt", 0L)
                        if (id.isNotBlank() && content.isNotBlank()) add(NoticeItem(id, content, createdAt))
                    }
                }
            }.getOrDefault(emptyList())
        }
        if (fetched.isNotEmpty()) notices = fetched
    }

    if (showNoticeDialog) {
        val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA) }
        AdaptiveDialog(
            onDismissRequest = { showNoticeDialog = false },
            title = { Text("公告", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (notices.isEmpty()) {
                        Text(
                            "暂无公告",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        notices.forEachIndexed { idx, item ->
                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (item.createdAt > 0L) {
                                    Text(
                                        fmt.format(java.util.Date(item.createdAt)),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    item.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    lineHeight = 20.sp,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showNoticeDialog = false }) {
                    Text("关闭")
                }
            },
        )
    }

    val shelfListState = rememberPersistedLazyListState("shelf_main")
    val isScrolledUnder by remember {
        derivedStateOf {
            shelfListState.firstVisibleItemIndex > 0 || shelfListState.firstVisibleItemScrollOffset > 14
        }
    }
    var fabExpanded by remember { mutableStateOf(true) }
    LaunchedEffect(shelfListState, isPrism) {
        if (!isPrism) {
            fabExpanded = true
            return@LaunchedEffect
        }
        var prevIdx = shelfListState.firstVisibleItemIndex
        var prevOff = shelfListState.firstVisibleItemScrollOffset
        snapshotFlow { shelfListState.firstVisibleItemIndex to shelfListState.firstVisibleItemScrollOffset }
            .collect { (idx, off) ->
                if (idx == 0 && off < 24) {
                    fabExpanded = true
                } else if (idx > prevIdx || (idx == prevIdx && off > prevOff + 16)) {
                    fabExpanded = false
                } else if (idx < prevIdx || (idx == prevIdx && off < prevOff - 16)) {
                    fabExpanded = true
                }
                prevIdx = idx
                prevOff = off
            }
    }

    val topBarBg by animateColorAsState(
        targetValue = if (isPrism && isScrolledUnder) {
            MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(220, easing = PrismMotion.EmphasizedEasing),
        label = "shelf-topbar-bg",
    )
    val topBarDividerAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isPrism && isScrolledUnder) 0.45f else 0f,
        animationSpec = tween(220),
        label = "shelf-topbar-div",
    )

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // 顶部总标题与抽屉按钮（Prism 滚动时平滑浮现表面底色与微细分隔线）
            Surface(
                color = topBarBg,
                contentColor = MaterialTheme.colorScheme.onBackground,
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DrawerButton(onClick = onOpenDrawer)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "书架",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            if (offline) {
                                Text(
                                    "离线模式（本地书架）",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = { triggerUpdateCheck() },
                            enabled = !checkingUpdates,
                        ) {
                            if (checkingUpdates) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = "检查书架更新",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (store.isNoticeEnabled) {
                            val hasUnread = notices.firstOrNull()?.let { it.id != readNoticeId } == true
                            val pulseScale = if (isPrism && hasUnread) {
                                val inf = rememberInfiniteTransition(label = "notice-pulse")
                                inf.animateFloat(
                                    initialValue = 0.88f,
                                    targetValue = 1.24f,
                                    animationSpec = infiniteRepeatable(
                                        animation = tween(900),
                                        repeatMode = RepeatMode.Reverse,
                                    ),
                                    label = "notice-dot",
                                ).value
                            } else 1f
                            IconButton(onClick = {
                                notices.firstOrNull()?.let {
                                    readNoticeId = it.id
                                    store.setReadNoticeId(it.id)
                                }
                                showNoticeDialog = true
                            }) {
                                Box {
                                    Icon(
                                        if (hasUnread) Icons.Rounded.Notifications else Icons.Rounded.NotificationsNone,
                                        contentDescription = "公告",
                                        tint = if (hasUnread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (hasUnread) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .align(Alignment.TopEnd)
                                                .graphicsLayer {
                                                    scaleX = pulseScale
                                                    scaleY = pulseScale
                                                }
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.error)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (topBarDividerAlpha > 0.01f) {
                        HorizontalDivider(
                            thickness = 0.6.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = topBarDividerAlpha),
                        )
                    }
                }
            }

            PullToRefreshBox(
                isRefreshing = checkingUpdates,
                onRefresh = { triggerUpdateCheck() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
            LazyColumn(
                state = shelfListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            ) {
                /* ════════════════ 看板娘随机表情互动区 ════════════════ */
                item(key = "slim_shelf_companion") {
                    SlimShelfCompanionCard(
                        totalBookCount = shelf.size + cleanComicShelf.size,
                    )
                }

                /* ════════════════ 上半部：小说书架 ════════════════ */
                item(key = "novel_header") {
                    val novelUpdatedCount = remember(shelf, updateRecords) {
                        shelf.count {
                            val r = updateRecords[ShelfUpdateRecord.keyOf(it.book.url, it.book.sourceId, isComic = false)]
                            r != null && r.unreadCount > 0
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 8.dp)
                            .then(
                                if (isLiquidGlass) Modifier.liquidGlass(enabled = true, shape = RoundedCornerShape(16.dp), elevation = 6.dp).padding(horizontal = 14.dp, vertical = 10.dp)
                                else if (isMiuix) Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 10.dp)
                                else Modifier
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "小说书架",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "(${shelf.size})",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (novelUpdatedCount > 0) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(updateGreenText.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    "$novelUpdatedCount 本更新",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = updateGreenText,
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = onBrowseNovel,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("找小说", fontSize = 12.sp)
                            Spacer(Modifier.width(2.dp))
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp))
                        }
                    }
                }

                // 小说最近在读
                if (offShelfNovels.isNotEmpty()) {
                    item(key = "novel_recent") {
                        Column(Modifier.padding(bottom = 10.dp)) {
                            Text(
                                "最近在读",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(offShelfNovels, key = { it.book.url + it.book.sourceId }) { rec ->
                                    Column(
                                        modifier = Modifier
                                            .width(88.dp)
                                            .animateItem()
                                            .clip(RoundedCornerShape(10.dp))
                                            .prismCombinedPressable(
                                                onClick = { onOpenNovelRecord(rec) },
                                                onLongClick = { onRemoveNovelRecord(rec.book) },
                                            )
                                    ) {
                                        Box {
                                            BookCover(
                                                cover = rec.book.cover,
                                                name = rec.book.name,
                                                modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
                                                corner = 8.dp,
                                                finished = com.storm.shijuan.data.FinishedBookRecord.keyOf(rec.book.url, false) in finishedKeys,
                                            )
                                            if (rec.progress > 0f) {
                                                val pct = (rec.progress * 100).toInt().coerceIn(1, 100)
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(4.dp)
                                                        .background(
                                                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                                            RoundedCornerShape(4.dp),
                                                        )
                                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                                ) {
                                                    Text(
                                                        "$pct%",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            rec.book.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            rec.chapterName.ifBlank { "第 ${rec.chapterIndex + 1} 章" },
                                            fontSize = 10.sp,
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

                // 小说书架书籍
                if (shelf.isEmpty()) {
                    item(key = "novel_empty") {
                        LiquidGlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            shape = RoundedCornerShape(14.dp),
                            enabled = isLiquidGlass,
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (LocalMascotEnabled.current) {
                                    SlimEmptyCompanion(size = 88.dp)
                                    Spacer(Modifier.height(6.dp))
                                }
                                Text(
                                    "小说书架暂无藏书",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "点右上角「找小说」在线搜索，或从右下角「导入」本地 TXT/EPUB/PDF",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                )
                            }
                        }
                    }
                } else {
                    // 分行展示小说卡片（每行 3 本）
                    val novelChunks = shelf.chunked(3)
                    items(novelChunks.size, key = { "novel_row_$it" }) { rowIdx ->
                        val chunk = novelChunks[rowIdx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .padding(vertical = 6.dp)
                                .then(
                                    if (isLiquidGlass) Modifier.liquidGlass(enabled = true, shape = RoundedCornerShape(16.dp), elevation = 6.dp).padding(10.dp)
                                    else if (isMiuix) Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)).padding(10.dp)
                                    else Modifier
                                ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for ((colIdx, item) in chunk.withIndex()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .prismStaggeredEnter(index = rowIdx * 3 + colIdx, maxAnimatedIndex = 8),
                                ) {
                                    val novelUpdateRec = updateRecords[
                                        ShelfUpdateRecord.keyOf(item.book.url, item.book.sourceId, isComic = false)
                                    ]
                                    val novelUpdateBadge = novelUpdateRec?.badgeText().orEmpty()
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .prismCombinedPressable(
                                                onClick = { onOpenNovel(item) },
                                                onLongClick = { menuForNovel = item },
                                            )
                                    ) {
                                        Box {
                                            BookCover(
                                                cover = item.book.cover,
                                                name = item.book.name,
                                                modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
                                                corner = 9.dp,
                                                finished = com.storm.shijuan.data.FinishedBookRecord.keyOf(item.book.url, false) in finishedKeys,
                                                updatedBadgeText = novelUpdateBadge,
                                            )
                                            if (item.totalChapters > 0) {
                                                val pct = ((item.chapterIndex + 1).toFloat() / item.totalChapters * 100)
                                                    .toInt().coerceIn(0, 100)
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(4.dp)
                                                        .background(
                                                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                                            RoundedCornerShape(4.dp),
                                                        )
                                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                                ) {
                                                    Text(
                                                        "$pct%",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            item.book.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (novelUpdateBadge.isNotBlank()) {
                                                novelUpdateRec?.latestChapterName?.takeIf { it.isNotBlank() }?.let { "最新：$it" }
                                                    ?: novelUpdateBadge
                                            } else {
                                                item.chapterName.ifBlank { item.book.author.ifBlank { "未开始" } }
                                            },
                                            fontSize = 10.sp,
                                            fontWeight = if (novelUpdateBadge.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                                            color = if (novelUpdateBadge.isNotBlank()) updateGreenText else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    PrismDropdownMenu(
                                        expanded = menuForNovel == item,
                                        onDismissRequest = { menuForNovel = null },
                                        width = 160.dp,
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("查看详情") },
                                            onClick = {
                                                menuForNovel = null
                                                onOpenNovel(item)
                                            },
                                        )
                                        if (novelUpdateBadge.isNotBlank()) {
                                            DropdownMenuItem(
                                                text = { Text("标为已看更新") },
                                                onClick = {
                                                    menuForNovel = null
                                                    store.markShelfUpdateSeen(item.book.url, item.book.sourceId, isComic = false)
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("从书架移除", color = MaterialTheme.colorScheme.error) },
                                            onClick = {
                                                menuForNovel = null
                                                confirmRemoveNovel = item
                                            },
                                        )
                                    }
                                }
                            }
                            // 补齐空白卡位
                            repeat(3 - chunk.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }

                /* ════════════════ 中间分割线 ════════════════ */
                item(key = "divider") {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }

                /* ════════════════ 下半部：漫画书架 ════════════════ */
                item(key = "comic_header") {
                    val comicUpdatedCount = remember(cleanComicShelf, updateRecords) {
                        cleanComicShelf.count {
                            val r = updateRecords[ShelfUpdateRecord.keyOf(it.url, it.sourceId, isComic = true)]
                            r != null && r.unreadCount > 0
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .then(
                                if (isLiquidGlass) Modifier.liquidGlass(enabled = true, shape = RoundedCornerShape(16.dp), elevation = 6.dp).padding(horizontal = 14.dp, vertical = 10.dp)
                                else if (isMiuix) Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 10.dp)
                                else Modifier
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "漫画书架",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "(${cleanComicShelf.size})",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (comicUpdatedCount > 0) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(updateGreenText.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    "$comicUpdatedCount 部更新",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = updateGreenText,
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = onBrowseComic,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("看漫画", fontSize = 12.sp)
                            Spacer(Modifier.width(2.dp))
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp))
                        }
                    }
                }

                // 漫画最近在看
                if (offShelfComics.isNotEmpty()) {
                    item(key = "comic_recent") {
                        Column(Modifier.padding(bottom = 10.dp)) {
                            Text(
                                "最近在看",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(offShelfComics, key = { it.comic.url + it.comic.sourceId }) { rec ->
                                    Column(
                                        modifier = Modifier
                                            .width(88.dp)
                                            .animateItem()
                                            .clip(RoundedCornerShape(10.dp))
                                            .prismPressable(onClick = { onOpenComicRecord(rec) }, pressScale = 0.956f)
                                    ) {
                                        BookCover(
                                            cover = rec.comic.cover,
                                            name = rec.comic.name,
                                            modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
                                            corner = 8.dp,
                                            finished = com.storm.shijuan.data.FinishedBookRecord.keyOf(rec.comic.url, true) in finishedKeys,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            rec.comic.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            rec.chapterName.ifBlank { "第 ${rec.chapterIndex + 1} 话" },
                                            fontSize = 10.sp,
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

                // 漫画书架书籍
                if (cleanComicShelf.isEmpty()) {
                    item(key = "comic_empty") {
                        LiquidGlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            shape = RoundedCornerShape(14.dp),
                            enabled = isLiquidGlass,
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (LocalMascotEnabled.current && shelf.isNotEmpty()) {
                                    SlimEmptyCompanion(size = 88.dp)
                                    Spacer(Modifier.height(6.dp))
                                }
                                Text(
                                    "漫画书架暂无藏书",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "点右上角「看漫画」在线浏览，或从右下角「导入」本地漫画 (EPUB/PDF)",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                )
                            }
                        }
                    }
                } else {
                    // 分行展示漫画卡片（每行 3 部）
                    val comicChunks = cleanComicShelf.chunked(3)
                    items(comicChunks.size, key = { "comic_row_$it" }) { rowIdx ->
                        val chunk = comicChunks[rowIdx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .padding(vertical = 6.dp)
                                .then(
                                    if (isLiquidGlass) Modifier.liquidGlass(enabled = true, shape = RoundedCornerShape(16.dp), elevation = 6.dp).padding(10.dp)
                                    else if (isMiuix) Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)).padding(10.dp)
                                    else Modifier
                                ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for ((colIdx, c) in chunk.withIndex()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .prismStaggeredEnter(index = rowIdx * 3 + colIdx, maxAnimatedIndex = 8),
                                ) {
                                    val comicUpdateRec = updateRecords[
                                        ShelfUpdateRecord.keyOf(c.url, c.sourceId, isComic = true)
                                    ]
                                    val comicUpdateBadge = comicUpdateRec?.badgeText().orEmpty()
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .prismCombinedPressable(
                                                onClick = { onOpenComic(c) },
                                                onLongClick = { menuForComic = c },
                                            )
                                    ) {
                                        Box {
                                            BookCover(
                                                cover = c.cover,
                                                name = c.name,
                                                modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
                                                corner = 9.dp,
                                                finished = com.storm.shijuan.data.FinishedBookRecord.keyOf(c.url, true) in finishedKeys,
                                                updatedBadgeText = comicUpdateBadge,
                                            )
                                            val comicRec = comicRecords.firstOrNull { it.comic.url == c.url }
                                            val totalCh = maxOf(
                                                ComicDownloader.localChapters(c).size,
                                                comicUpdateRec?.latestCount ?: 0,
                                            )
                                            if (comicRec != null && totalCh > 0) {
                                                val pct = ((comicRec.chapterIndex + 1).toFloat() / totalCh * 100)
                                                    .toInt().coerceIn(0, 100)
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(4.dp)
                                                        .background(
                                                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                                            RoundedCornerShape(4.dp),
                                                        )
                                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                                ) {
                                                    Text(
                                                        "$pct%",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            c.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (comicUpdateBadge.isNotBlank()) {
                                                comicUpdateRec?.latestChapterName?.takeIf { it.isNotBlank() }?.let { "最新：$it" }
                                                    ?: comicUpdateBadge
                                            } else {
                                                c.sourceName
                                            },
                                            fontSize = 10.sp,
                                            fontWeight = if (comicUpdateBadge.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                                            color = if (comicUpdateBadge.isNotBlank()) updateGreenText else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    PrismDropdownMenu(
                                        expanded = menuForComic == c,
                                        onDismissRequest = { menuForComic = null },
                                        width = 160.dp,
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("查看详情") },
                                            onClick = {
                                                menuForComic = null
                                                onOpenComic(c)
                                            },
                                        )
                                        if (comicUpdateBadge.isNotBlank()) {
                                            DropdownMenuItem(
                                                text = { Text("标为已看更新") },
                                                onClick = {
                                                    menuForComic = null
                                                    store.markShelfUpdateSeen(c.url, c.sourceId, isComic = true)
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("从书架移除", color = MaterialTheme.colorScheme.error) },
                                            onClick = {
                                                menuForComic = null
                                                confirmRemoveComic = c
                                            },
                                        )
                                    }
                                }
                            }
                            repeat(3 - chunk.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }

                // 底部留白，避免右下角悬浮导入按钮遮挡内容
                item(key = "bottom_space") {
                    Spacer(Modifier.height(84.dp))
                }
            }
            }
        }

        /* ════════════════ 右下角：导入悬浮按钮 ════════════════ */
        val openPicker = {
            pickerLauncher.launch(
                arrayOf(
                    "application/epub+zip",
                    "text/plain",
                    "application/pdf",
                    "application/json",
                    "application/octet-stream",
                    "*/*",
                )
            )
        }
        ExtendedFloatingActionButton(
            onClick = openPicker,
            expanded = fabExpanded,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = 24.dp)
                .navigationBarsPadding(),
            containerColor = if (isMiuix) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (isMiuix) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer,
            icon = { Icon(Icons.Rounded.Add, contentDescription = "导入") },
            text = { Text("导入书籍", fontWeight = FontWeight.SemiBold) },
        )

        /* ════════════════ 类型未确认提示弹窗 ════════════════ */
        if (pendingDetection != null && pendingUri != null) {
            val det = pendingDetection!!
            val uri = pendingUri!!
            AdaptiveDialog(
                onDismissRequest = {
                    pendingDetection = null
                    pendingUri = null
                },
                title = { Text("选择书籍类型", fontWeight = FontWeight.Bold) },
                text = {
                    Column {
                        Text(
                            "检测到本地文件：",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(det.fileName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(det.reason, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(14.dp))
                        Text("请选择将其加入哪个书架：", style = MaterialTheme.typography.bodyMedium)
                    }
                },
                confirmButton = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                val u = uri
                                val fn = det.fileName
                                pendingDetection = null
                                pendingUri = null
                                startImport(u, fn, ImportType.NOVEL)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.MenuBook, contentDescription = null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("导入为小说")
                        }
                        FilledTonalButton(
                            onClick = {
                                val u = uri
                                val fn = det.fileName
                                pendingDetection = null
                                pendingUri = null
                                startImport(u, fn, ImportType.COMIC)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("导入为漫画")
                        }
                        TextButton(
                            onClick = {
                                pendingDetection = null
                                pendingUri = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("取消")
                        }
                    }
                },
                dismissButton = {},
            )
        }

        /* ════════════════ 导入中进度弹窗 ════════════════ */
        if (importTask != null && !importTask.isBackground) {
            AdaptiveDialog(
                onDismissRequest = {},
                title = { Text("正在导入书籍", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "《${importTask.fileName}》",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "${(importTask.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        AdaptiveLinearProgressIndicator(
                            progress = { importTask.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = importTask.stage,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                },
                confirmButton = {
                    FilledTonalButton(
                        onClick = {
                            BookImportManager.moveToBackground(context)
                            Toast.makeText(context, "已转入后台导入，可在通知栏查看进度", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("后台导入", style = MaterialTheme.typography.labelLarge)
                    }
                },
                dismissButton = {},
            )
        }

        /* ════════════════ 移除确认对话框 ════════════════ */
        confirmRemoveNovel?.let { item ->
            AdaptiveDialog(
                onDismissRequest = { confirmRemoveNovel = null },
                title = { Text("从书架移除《${item.book.name}》？") },
                text = { Text("从书架移除后，本地文件与阅读记录仍然保留。") },
                confirmButton = {
                    TextButton(onClick = {
                        onRemoveNovel(item)
                        confirmRemoveNovel = null
                    }) { Text("移除") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRemoveNovel = null }) { Text("取消") }
                },
            )
        }

        confirmRemoveComic?.let { comic ->
            AdaptiveDialog(
                onDismissRequest = { confirmRemoveComic = null },
                title = { Text("从书架移除《${comic.name}》？") },
                text = { Text("从书架移除后，本地下载与阅读记录仍然保留。") },
                confirmButton = {
                    TextButton(onClick = {
                        onRemoveComic(comic)
                        confirmRemoveComic = null
                    }) { Text("移除") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRemoveComic = null }) { Text("取消") }
                },
            )
        }
    }
}
