package com.storm.shijuan.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.storm.shijuan.data.BookReadingEntry
import com.storm.shijuan.data.HeatmapSummary
import com.storm.shijuan.data.PeakReadingInsight
import com.storm.shijuan.data.PeriodReadingReport
import com.storm.shijuan.data.ReadingStatsStore
import com.storm.shijuan.data.StatsPeriodKind
import com.storm.shijuan.data.TrendBarItem
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

private enum class StatsTab(val label: String, val periodKind: StatsPeriodKind?) {
    Week("周报", StatsPeriodKind.Week),
    Month("月报", StatsPeriodKind.Month),
    Year("年报", StatsPeriodKind.Year),
    All("总览", StatsPeriodKind.All),
    Timeline("时间线", null),
}

/**
 * 应用内阅读统计中心：
 * - 支持周报 / 月报 / 年报 / 总览 / 读完时间线 5 项自由切换
 * - 展示阅读时长、小说字数、漫画页数、活跃天数、连续打卡、趣味换算
 * - 趋势柱状图（可点选查看明细）、近 13 周热力图、24 小时高峰时段与阅读画像、周期书单排行
 * - 读完时间线：按年月归档已读完小说/漫画，带香槟金边框封面、支持随时修改读完日期与点击直达
 * - 支持一键导出/分享当前周期的精装阅读报告长图
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    store: com.storm.shijuan.data.Store,
    onBack: () -> Unit,
    onOpenBook: (com.storm.shijuan.data.Book) -> Unit = {},
    onOpenComic: (com.storm.shijuan.data.Comic) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    var selectedTab by remember { mutableStateOf(StatsTab.Week) }
    val periodKind = selectedTab.periodKind ?: StatsPeriodKind.All
    var periodOffset by remember { mutableIntStateOf(0) }
    var selectedBarIndex by remember { mutableIntStateOf(-1) }
    var exporting by remember { mutableStateOf(false) }
    var editingFinishedRecord by remember { mutableStateOf<com.storm.shijuan.data.FinishedBookRecord?>(null) }

    val allStats = remember { ReadingStatsStore.loadAll(ctx) }
    val report = remember(allStats, periodKind, periodOffset) {
        ReadingStatsStore.buildPeriodReport(allStats, periodKind, periodOffset)
    }
    val heatmap = remember(allStats) {
        ReadingStatsStore.buildHeatmapSummary(allStats, weeks = 13)
    }
    val finishedBooks = remember(store.finishedTick) {
        store.finishedBooks()
    }

    LaunchedEffect(selectedTab, periodOffset) {
        selectedBarIndex = -1
    }

    editingFinishedRecord?.let { rec ->
        FinishedDateDialog(
            title = rec.name,
            initialDate = rec.finishedDate,
            alreadyFinished = true,
            onDismiss = { editingFinishedRecord = null },
            onConfirm = { pickedDate ->
                store.updateFinishedDate(rec.key, pickedDate)
                Toast.makeText(ctx, "已更新读完日期：$pickedDate", Toast.LENGTH_SHORT).show()
            },
            onUnmark = {
                store.unmarkFinishedByKey(rec.key)
                Toast.makeText(ctx, "已取消已读完标记", Toast.LENGTH_SHORT).show()
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (selectedTab == StatsTab.Timeline) "读完时间线" else "阅读统计",
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (selectedTab != StatsTab.Timeline) {
                        IconButton(
                            enabled = !exporting,
                            onClick = {
                                if (exporting) return@IconButton
                                exporting = true
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        saveReportPosterToGallery(ctx, report, isDark)
                                    }
                                    exporting = false
                                    Toast.makeText(
                                        ctx,
                                        if (ok) "已保存${report.kind.label}长图到相册" else "保存失败，请重试",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = "保存报告长图")
                        }
                        IconButton(
                            enabled = !exporting,
                            onClick = {
                                if (exporting) return@IconButton
                                exporting = true
                                scope.launch {
                                    val err = withContext(Dispatchers.IO) {
                                        shareReportPoster(ctx, report, isDark)
                                    }
                                    exporting = false
                                    if (err != null) {
                                        Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = "分享阅读报告")
                        }
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. 顶部切换条（周报 / 月报 / 年报 / 总览 / 时间线）
            item(key = "period_selector") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val items = remember { StatsTab.entries.map { it to it.label } }
                    if (isPrism) {
                        PrismLiquidSegmentedBar(
                            items = items,
                            selectedItem = selectedTab,
                            onSelect = {
                                if (it != selectedTab) {
                                    selectedTab = it
                                    periodOffset = 0
                                }
                            },
                            height = 40.dp,
                            fontSize = 11.5.sp,
                            useLiquidGlassPill = true,
                        )
                    } else {
                        MiuixSegmentedPicker(
                            items = items,
                            selectedItem = selectedTab,
                            onSelect = {
                                if (it != selectedTab) {
                                    selectedTab = it
                                    periodOffset = 0
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // 时间段翻页导航条
                    if (selectedTab != StatsTab.All && selectedTab != StatsTab.Timeline) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { periodOffset-- },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一周期")
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = report.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = report.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { if (report.canStepForward) periodOffset++ },
                                enabled = report.canStepForward,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Icons.Rounded.ChevronRight, contentDescription = "下一周期")
                            }
                        }
                    }
                }
            }

            if (selectedTab == StatsTab.Timeline) {
                item(key = "timeline_view") {
                    FinishedTimelineSection(
                        records = finishedBooks,
                        onOpen = { rec ->
                            if (rec.isComic) onOpenComic(rec.toComic()) else onOpenBook(rec.toBook())
                        },
                        onEditDate = { rec -> editingFinishedRecord = rec },
                    )
                }
            } else {
                // 2. 核心统计大卡片
                item(key = "hero_summary") {
                    AnimatedContent(
                        targetState = report,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "statsHero",
                    ) { r ->
                        StatsHeroCard(report = r, isDark = isDark)
                    }
                }

                // 3. 阅读趋势柱状图（可点击某天/某月查看明细）
                item(key = "trend_chart") {
                    StatsTrendCard(
                        report = report,
                        selectedIndex = selectedBarIndex,
                        onSelectBar = { idx ->
                            selectedBarIndex = if (selectedBarIndex == idx) -1 else idx
                        },
                    )
                }

                // 4. 24 小时阅读高峰期与画像
                item(key = "peak_hours") {
                    PeakHoursCard(
                        hourlySeconds = report.hourlySeconds,
                        insight = report.peakInsight,
                    )
                }

                // 5. 总览或月报下的近 13 周热力图
                if (periodKind == StatsPeriodKind.All || periodKind == StatsPeriodKind.Month) {
                    item(key = "heatmap_card") {
                        StatsHeatmapCard(heatmap = heatmap, isDark = isDark)
                    }
                }

                // 6. 本周期书单排行
                item(key = "top_books") {
                    TopBooksCard(
                        periodLabel = report.kind.label,
                        books = report.topBooks,
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun FinishedTimelineSection(
    records: List<com.storm.shijuan.data.FinishedBookRecord>,
    onOpen: (com.storm.shijuan.data.FinishedBookRecord) -> Unit,
    onEditDate: (com.storm.shijuan.data.FinishedBookRecord) -> Unit,
) {
    val goldAccent = Color(0xFFD49B35)
    val novelCount = remember(records) { records.count { !it.isComic } }
    val comicCount = remember(records) { records.count { it.isComic } }
    val grouped = remember(records) {
        records.groupBy { rec ->
            val parts = rec.finishedDate.split("-")
            if (parts.size >= 2) "${parts[0]}年${parts[1].toIntOrNull() ?: parts[1]}月" else "其他时间"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 顶部读完汇总卡
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = goldAccent.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(22.dp),
                ),
        ) {
            Row(
                modifier = Modifier.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "累计读完",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = "${records.size}",
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                            color = goldAccent,
                            lineHeight = 40.sp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "本作品",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 5.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "小说 $novelCount 本 · 漫画 $comicCount 本",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = goldAccent.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = "点日期可修改",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = goldAccent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }

        if (records.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "时间线还是空的",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "在任意小说或漫画详情页点击「标记已读完」，即可设定读完日期并点亮香槟金边框。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            grouped.forEach { (monthHeader, monthItems) ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(goldAccent),
                        )
                        Text(
                            text = monthHeader,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${monthItems.size} 本",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    monthItems.forEach { rec ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // 左侧时间线竖轨 + 节点
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(18.dp)
                                    .fillMaxHeight(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(2.dp)
                                        .height(14.dp)
                                        .background(goldAccent.copy(alpha = 0.30f)),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(goldAccent),
                                )
                                Box(
                                    modifier = Modifier
                                        .width(2.dp)
                                        .weight(1f)
                                        .background(goldAccent.copy(alpha = 0.30f)),
                                )
                            }

                            // 右侧读完作品卡片
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { onOpen(rec) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    BookCover(
                                        cover = rec.cover,
                                        name = rec.name,
                                        modifier = Modifier.size(width = 54.dp, height = 74.dp),
                                        corner = 8.dp,
                                        finished = true,
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = rec.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (rec.author.isNotBlank()) {
                                            Text(
                                                text = rec.author,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            ) {
                                                Text(
                                                    text = if (rec.isComic) "漫画" else "小说",
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = goldAccent.copy(alpha = 0.14f),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .clickable { onEditDate(rec) },
                                            ) {
                                                Text(
                                                    text = "${rec.finishedDate} ✎",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = goldAccent,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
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
    }
}

@Composable
private fun StatsHeroCard(report: PeriodReadingReport, isDark: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    val dur = ReadingStatsStore.formatDuration(report.totalSeconds)
    val cardBg = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cardBg,
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(22.dp),
            ),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${report.kind.label}总阅读时长",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = dur.value,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 44.sp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = dur.unit,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                }

                // 连续打卡徽章
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = primary.copy(alpha = 0.12f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocalFireDepartment,
                            contentDescription = null,
                            tint = primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (report.streakDays > 0) "连续 ${report.streakDays} 天" else "今日待开卷",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = primary,
                        )
                    }
                }
            }

            // 4 宫格精简核心指标
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatMiniTile(
                    label = "小说字数",
                    value = ReadingStatsStore.formatCount(report.totalNovelWords),
                    modifier = Modifier.weight(1f),
                )
                StatMiniTile(
                    label = "漫画页数",
                    value = "${ReadingStatsStore.formatCount(report.totalComicPages)}页",
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatMiniTile(
                    label = "阅读天数",
                    value = if (report.kind == StatsPeriodKind.All) {
                        "${report.activeDays}天"
                    } else {
                        "${report.activeDays}/${report.totalSpanDays}天"
                    },
                    modifier = Modifier.weight(1f),
                )
                StatMiniTile(
                    label = "日均阅读",
                    value = ReadingStatsStore.formatDetailedDuration(report.avgDailySeconds),
                    modifier = Modifier.weight(1f),
                )
            }

            // 趣味换算彩蛋
            val funLine = buildFunEquivalence(report.totalNovelWords, report.totalComicPages)
            if (funLine != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(primary.copy(alpha = 0.08f))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = funLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatMiniTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatsTrendCard(
    report: PeriodReadingReport,
    selectedIndex: Int,
    onSelectBar: (Int) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val mutedBar = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val bars = report.trendBars
    val maxSec = max(bars.maxOfOrNull { it.readingSeconds } ?: 0L, 60L)
    val picked = bars.getOrNull(selectedIndex)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "阅读趋势",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (picked != null) {
                        "${picked.fullLabel} · ${ReadingStatsStore.formatDetailedDuration(picked.readingSeconds)}"
                    } else {
                        "点击柱条查看明细"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (picked != null) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (picked != null) {
                Text(
                    text = "字数 ${ReadingStatsStore.formatCount(picked.novelWords)} · 漫画 ${ReadingStatsStore.formatCount(picked.comicPages)}页",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 柱状图画布
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(136.dp)
                    .pointerInput(bars.size) {
                        detectTapGestures { offset ->
                            if (bars.isEmpty() || size.width <= 0) return@detectTapGestures
                            val idx = ((offset.x / size.width) * bars.size).toInt().coerceIn(0, bars.lastIndex)
                            onSelectBar(idx)
                        }
                    },
            ) {
                if (bars.isEmpty()) return@Canvas
                val slotW = size.width / bars.size
                val barW = (slotW * if (bars.size > 15) 0.62f else 0.48f).coerceIn(4.dp.toPx(), 24.dp.toPx())
                val chartH = size.height - 6.dp.toPx()

                for (i in bars.indices) {
                    val item = bars[i]
                    val ratio = if (item.readingSeconds <= 0L) 0f else (item.readingSeconds.toFloat() / maxSec.toFloat()).coerceIn(0.06f, 1f)
                    val h = if (ratio <= 0f) 4.dp.toPx() else (chartH * ratio).coerceAtLeast(6.dp.toPx())
                    val left = slotW * i + (slotW - barW) / 2f
                    val top = chartH - h
                    val color = when {
                        i == selectedIndex -> primary
                        item.readingSeconds <= 0L -> mutedBar
                        item.isCurrent -> primary
                        else -> primary.copy(alpha = 0.58f)
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, top),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }

            // X 轴刻度标签
            Row(modifier = Modifier.fillMaxWidth()) {
                for (i in bars.indices) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bars[i].label.isNotEmpty()) {
                            Text(
                                text = bars[i].label,
                                fontSize = 10.sp,
                                color = if (bars[i].isCurrent || i == selectedIndex) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (bars[i].isCurrent || i == selectedIndex) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PeakHoursCard(
    hourlySeconds: LongArray,
    insight: PeakReadingInsight,
) {
    val primary = MaterialTheme.colorScheme.primary
    val mutedBar = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val maxHourSec = max(hourlySeconds.maxOrNull() ?: 0L, 60L)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "阅读高峰时段",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = primary.copy(alpha = 0.12f),
                ) {
                    Text(
                        text = insight.personaTitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (insight.peakHour >= 0) {
                        "最高峰：${insight.windowLabel}（累计 ${ReadingStatsStore.formatDetailedDuration(insight.peakSeconds)}）"
                    } else {
                        insight.windowLabel
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = insight.personaSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 24 小时分布柱状图
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp),
            ) {
                val slotW = size.width / 24f
                val barW = (slotW * 0.62f).coerceIn(3.dp.toPx(), 10.dp.toPx())
                val chartH = size.height - 4.dp.toPx()

                for (h in 0 until 24) {
                    val sec = hourlySeconds.getOrElse(h) { 0L }
                    val ratio = if (sec <= 0L) 0f else (sec.toFloat() / maxHourSec.toFloat()).coerceIn(0.08f, 1f)
                    val barH = if (ratio <= 0f) 3.dp.toPx() else (chartH * ratio).coerceAtLeast(5.dp.toPx())
                    val left = slotW * h + (slotW - barW) / 2f
                    val top = chartH - barH
                    val color = when {
                        sec <= 0L -> mutedBar
                        h == insight.peakHour -> primary
                        else -> primary.copy(alpha = 0.48f)
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, top),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                listOf("00:00", "06:00", "12:00", "18:00", "23:00").forEach { tick ->
                    Text(
                        text = tick,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsHeatmapCard(heatmap: HeatmapSummary, isDark: Boolean) {
    val levels = if (isDark) {
        listOf(
            Color(0xFF1C2128),
            Color(0xFF0E4429),
            Color(0xFF006D32),
            Color(0xFF26A641),
            Color(0xFF39D353),
        )
    } else {
        listOf(
            Color(0xFFEBEDF0),
            Color(0xFF9BE9A8),
            Color(0xFF40C463),
            Color(0xFF30A14E),
            Color(0xFF216E39),
        )
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "近 ${heatmap.weeks} 周阅读热力图",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "活跃 ${heatmap.activeDaysCount} 天",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(124.dp),
            ) {
                val cols = heatmap.weeks
                val rows = 7
                val gap = 4.dp.toPx()
                val cell = min(
                    (size.width - gap * (cols - 1)) / cols,
                    (size.height - gap * (rows - 1)) / rows,
                ).coerceAtLeast(4f)
                val totalW = cell * cols + gap * (cols - 1)
                val totalH = cell * rows + gap * (rows - 1)
                val sx = (size.width - totalW) / 2f
                val sy = (size.height - totalH) / 2f
                val radius = cell * 0.24f

                for (i in heatmap.cells.indices) {
                    val item = heatmap.cells[i]
                    val col = i / 7
                    val row = i % 7
                    if (col >= cols) break
                    val left = sx + col * (cell + gap)
                    val top = sy + row * (cell + gap)
                    val color = if (item.level < 0) {
                        levels[0].copy(alpha = 0.35f)
                    } else {
                        levels[item.level.coerceIn(0, 4)]
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, top),
                        size = Size(cell, cell),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBooksCard(
    periodLabel: String,
    books: List<BookReadingEntry>,
) {
    val primary = MaterialTheme.colorScheme.primary
    val maxWeight = max(
        books.maxOfOrNull { it.readingSeconds.coerceAtLeast(1L) } ?: 1L,
        1L,
    )

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${periodLabel}书单排行",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "共 ${books.size} 本",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (books.isEmpty()) {
                Text(
                    text = "这个时间段还没有阅读记录，去书架挑一本开读吧。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                books.forEachIndexed { idx, entry ->
                    val frac = (entry.readingSeconds.toFloat() / maxWeight.toFloat()).coerceIn(0.08f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (idx < 3) primary.copy(alpha = 0.14f)
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx < 3) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = if (entry.isComic) Icons.Rounded.PhotoLibrary else Icons.AutoMirrored.Rounded.MenuBook,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = ReadingStatsStore.formatDetailedDuration(entry.readingSeconds),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = primary,
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 34.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(frac)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(primary.copy(alpha = if (idx == 0) 0.95f else 0.65f)),
                                )
                            }
                            val subMetric = if (entry.isComic) {
                                "${ReadingStatsStore.formatCount(entry.comicPages)}页"
                            } else {
                                "${ReadingStatsStore.formatCount(entry.novelWords)}字"
                            }
                            Text(
                                text = subMetric,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (idx != books.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                        )
                    }
                }
            }
        }
    }
}

private fun buildFunEquivalence(words: Long, comicPages: Long): String? {
    val parts = ArrayList<String>(2)
    if (words >= 800L) {
        val booksEq = words / 300_000.0
        parts += if (booksEq >= 0.1) {
            String.format(Locale.US, "约等于 %.1f 本《三体》", booksEq)
        } else {
            val essays = max(1, (words / 800L).toInt())
            "约等于 $essays 篇标准作文"
        }
    }
    if (comicPages >= 20L) {
        val vols = comicPages / 180.0
        parts += if (vols >= 0.2) {
            String.format(Locale.US, "%.1f 卷漫画单行本", vols)
        } else {
            "翻过 $comicPages 页精彩分镜"
        }
    }
    return if (parts.isEmpty()) null else "趣味换算：${parts.joinToString(" · ")}"
}

/** 渲染 1080px 宽的精装阅读周报/月报/年报长图（用于保存到相册或分享）。 */
private fun renderReportPosterBitmap(report: PeriodReadingReport, isDark: Boolean): Bitmap {
    val w = 1080
    val topBooks = report.topBooks.take(5)
    val h = 1280 + topBooks.size * 84
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)

    val bgColor = if (isDark) AndroidColor.parseColor("#11141C") else AndroidColor.parseColor("#F5F7FB")
    val cardColor = if (isDark) AndroidColor.parseColor("#1B202C") else AndroidColor.parseColor("#FFFFFF")
    val primaryText = if (isDark) AndroidColor.parseColor("#F3F6FC") else AndroidColor.parseColor("#181C24")
    val secondaryText = if (isDark) AndroidColor.parseColor("#9AA3B5") else AndroidColor.parseColor("#6B7280")
    val accent = if (isDark) AndroidColor.parseColor("#6C8BFF") else AndroidColor.parseColor("#4F6EF7")
    val accentSoft = if (isDark) AndroidColor.parseColor("#243154") else AndroidColor.parseColor("#EEF2FF")

    canvas.drawColor(bgColor)

    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardColor }
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryText
        textSize = 52f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = secondaryText
        textSize = 30f
    }
    val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        textSize = 28f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    // 顶部品牌 + 标题
    val pad = 56f
    canvas.drawText("拾卷 · ${report.subtitle}", pad, 108f, accentPaint)
    canvas.drawText(report.title, pad, 178f, titlePaint)

    // 核心统计大卡
    val heroTop = 224f
    val heroBottom = 560f
    canvas.drawRoundRect(RectF(pad, heroTop, w - pad, heroBottom), 36f, 36f, cardPaint)

    val dur = ReadingStatsStore.formatDuration(report.totalSeconds)
    val bigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryText
        textSize = 112f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = secondaryText
        textSize = 38f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    canvas.drawText("累计阅读时长", pad + 44f, heroTop + 68f, subPaint)
    canvas.drawText(dur.value, pad + 44f, heroTop + 188f, bigPaint)
    canvas.drawText(dur.unit, pad + 56f + bigPaint.measureText(dur.value), heroTop + 182f, unitPaint)

    val metricValPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryText
        textSize = 36f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val colW = (w - pad * 2f - 88f) / 3f
    val mY = heroTop + 264f
    val cols = listOf(
        "小说字数" to ReadingStatsStore.formatCount(report.totalNovelWords),
        "漫画页数" to "${ReadingStatsStore.formatCount(report.totalComicPages)}页",
        "活跃天数" to "${report.activeDays}天",
    )
    cols.forEachIndexed { i, (k, v) ->
        val x = pad + 44f + colW * i
        canvas.drawText(k, x, mY, subPaint)
        canvas.drawText(v, x, mY + 46f, metricValPaint)
    }

    // 24 小时高峰期卡片
    val peakTop = heroBottom + 36f
    val peakBottom = peakTop + 340f
    canvas.drawRoundRect(RectF(pad, peakTop, w - pad, peakBottom), 36f, 36f, cardPaint)

    val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryText
        textSize = 36f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    canvas.drawText("阅读高峰期 · ${report.peakInsight.personaTitle}", pad + 44f, peakTop + 66f, sectionPaint)
    canvas.drawText(
        if (report.peakInsight.peakHour >= 0) "${report.peakInsight.windowLabel}  ${report.peakInsight.personaSubtitle}" else report.peakInsight.personaSubtitle,
        pad + 44f,
        peakTop + 114f,
        subPaint,
    )

    val maxH = max(report.hourlySeconds.maxOrNull() ?: 0L, 60L)
    val chartLeft = pad + 44f
    val chartW = w - pad * 2f - 88f
    val chartBottom = peakBottom - 44f
    val chartMaxH = 140f
    val slotW = chartW / 24f
    val barW = slotW * 0.56f
    val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    for (hr in 0 until 24) {
        val sec = report.hourlySeconds.getOrElse(hr) { 0L }
        val r = if (sec <= 0L) 0f else (sec.toFloat() / maxH.toFloat()).coerceIn(0.08f, 1f)
        val bh = if (r <= 0f) 8f else max(12f, chartMaxH * r)
        barPaint.color = when {
            sec <= 0L -> accentSoft
            hr == report.peakInsight.peakHour -> accent
            else -> AndroidColor.argb(140, AndroidColor.red(accent), AndroidColor.green(accent), AndroidColor.blue(accent))
        }
        val bx = chartLeft + slotW * hr + (slotW - barW) / 2f
        canvas.drawRoundRect(RectF(bx, chartBottom - bh, bx + barW, chartBottom), barW / 2f, barW / 2f, barPaint)
    }

    // 书单排行卡片
    val listTop = peakBottom + 36f
    val listBottom = h - 110f
    canvas.drawRoundRect(RectF(pad, listTop, w - pad, listBottom), 36f, 36f, cardPaint)
    canvas.drawText("${report.kind.label}书单排行", pad + 44f, listTop + 66f, sectionPaint)

    if (topBooks.isEmpty()) {
        canvas.drawText("本周期暂无阅读书目记录", pad + 44f, listTop + 136f, subPaint)
    } else {
        var rowY = listTop + 136f
        topBooks.forEachIndexed { idx, book ->
            val tag = if (book.isComic) "[漫画]" else "[小说]"
            val line = "${idx + 1}. $tag ${book.title.take(16)}"
            canvas.drawText(line, pad + 44f, rowY, metricValPaint)
            val rightText = ReadingStatsStore.formatDetailedDuration(book.readingSeconds)
            val rw = accentPaint.measureText(rightText)
            canvas.drawText(rightText, w - pad - 44f - rw, rowY, accentPaint)
            rowY += 80f
        }
    }

    // 底部水印
    val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = secondaryText
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("由 拾卷 · Shijuan 本地统计生成", w / 2f, h - 46f, footerPaint)

    return bitmap
}

private fun saveReportPosterToGallery(context: Context, report: PeriodReadingReport, isDark: Boolean): Boolean =
    runCatching {
        val bmp = renderReportPosterBitmap(report, isDark)
        val fileName = "Shijuan_Report_${System.currentTimeMillis()}.png"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Shijuan")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        resolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 96, out)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        true
    }.getOrDefault(false)

private fun shareReportPoster(context: Context, report: PeriodReadingReport, isDark: Boolean): String? =
    runCatching {
        val bmp = renderReportPosterBitmap(report, isDark)
        val dir = File(context.cacheDir, "share_reports").apply { mkdirs() }
        val file = File(dir, "shijuan_report_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 96, out) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享拾卷${report.kind.label}").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        null
    }.getOrElse { "分享失败：${it.message}" }
