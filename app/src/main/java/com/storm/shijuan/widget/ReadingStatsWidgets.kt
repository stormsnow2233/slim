package com.storm.shijuan.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import com.storm.shijuan.MainActivity
import com.storm.shijuan.R
import com.storm.shijuan.data.ReadingStatsStore

/**
 * 桌面小组件 1：拾卷 · 月度阅读卡（自适应 2×2 与 4×2）
 * - 4×2 宽版：左侧原生矢量排版统计数值 + 右侧高清打卡日历
 * - 2×2 紧凑版：纯原生矢量卡片（时长、字数、漫画页数、已读天数），无任何缩放模糊
 */
class ReadingCalendarWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateWidget(context, appWidgetManager, id)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        updateWidget(context, appWidgetManager, appWidgetId, newOptions)
    }

    companion object {
        internal fun updateWidget(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            options: Bundle? = null,
        ) {
            runCatching {
                val isDark = ReadingStatsWidgetUpdater.isNightMode(context)
                val allStats = ReadingStatsStore.loadAll(context)
                val summary = ReadingStatsStore.buildMonthSummary(allStats)
                val dur = ReadingStatsStore.formatDuration(summary.totalSeconds)
                val wordsText = ReadingStatsStore.formatCount(summary.totalNovelWords)
                val pagesText = ReadingStatsStore.formatCount(summary.totalComicPages)
                val metricsLine = "${wordsText}字 · ${pagesText}页"
                val clickIntent = ReadingStatsWidgetUpdater.openAppPendingIntent(context)

                val compactViews = RemoteViews(context.packageName, R.layout.widget_calendar_compact).apply {
                    setTextViewText(R.id.widget_month_short, "${summary.month}月")
                    setTextViewText(R.id.widget_duration_value, dur.value)
                    setTextViewText(R.id.widget_duration_unit, dur.unit)
                    setTextViewText(R.id.widget_metrics_line, metricsLine)
                    setTextViewText(R.id.widget_active_days, "已读 ${summary.activeDays.size}/${summary.daysInMonth} 天")
                    setOnClickPendingIntent(R.id.widget_root, clickIntent)
                }

                val calBitmap = ReadingStatsWidgetRenderer.renderCalendarGridOnly(
                    summary = summary,
                    isDark = isDark,
                    widthPx = 420,
                    heightPx = 340,
                )
                val wideViews = RemoteViews(context.packageName, R.layout.widget_calendar_wide).apply {
                    setTextViewText(R.id.widget_month_title, "${ReadingStatsStore.chineseMonthName(summary.month)}阅读统计")
                    setTextViewText(R.id.widget_duration_value, dur.value)
                    setTextViewText(R.id.widget_duration_unit, dur.unit)
                    setTextViewText(R.id.widget_metrics_line, metricsLine)
                    setTextViewText(R.id.widget_active_days, "本月已读 ${summary.activeDays.size}/${summary.daysInMonth} 天")
                    setImageViewBitmap(R.id.widget_calendar_grid, calBitmap)
                    setOnClickPendingIntent(R.id.widget_root, clickIntent)
                }

                val finalViews = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    RemoteViews(
                        mapOf(
                            SizeF(110f, 110f) to compactViews,
                            SizeF(230f, 110f) to wideViews,
                        ),
                    )
                } else {
                    val opts = options ?: manager.getAppWidgetOptions(appWidgetId)
                    val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
                    if (minW < 210) compactViews else wideViews
                }
                manager.updateAppWidget(appWidgetId, finalViews)
            }
        }
    }
}

/**
 * 桌面小组件 2：拾卷 · 阅读热力图（自适应 2×2 与 4×2）
 * - 4×2 宽版：顶部原生统计汇总 + 13×7 高清热力矩阵
 * - 2×2 紧凑版：顶部精简统计 + 7×7 大方格热力矩阵
 */
class ReadingHeatmapWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateWidget(context, appWidgetManager, id)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        updateWidget(context, appWidgetManager, appWidgetId, newOptions)
    }

    companion object {
        internal fun updateWidget(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            options: Bundle? = null,
        ) {
            runCatching {
                val isDark = ReadingStatsWidgetUpdater.isNightMode(context)
                val allStats = ReadingStatsStore.loadAll(context)
                val clickIntent = ReadingStatsWidgetUpdater.openAppPendingIntent(context)

                // 2×2 紧凑版：近 7 周（7×7 大格子）
                val summary7 = ReadingStatsStore.buildHeatmapSummary(allStats, weeks = 7)
                val stats7 = "${ReadingStatsStore.formatCompactDuration(summary7.totalSeconds)} · ${ReadingStatsStore.formatCount(summary7.totalNovelWords)}字 · ${ReadingStatsStore.formatCount(summary7.totalComicPages)}页"
                val streak7 = if (summary7.streakDays > 0) "连续 ${summary7.streakDays} 天" else "近 7 周"
                val bmp7 = ReadingStatsWidgetRenderer.renderHeatmapGridOnly(
                    summary = summary7,
                    isDark = isDark,
                    widthPx = 280,
                    heightPx = 200,
                )
                val compactViews = RemoteViews(context.packageName, R.layout.widget_heatmap_compact).apply {
                    setTextViewText(R.id.widget_heatmap_stats, stats7)
                    setTextViewText(R.id.widget_streak_pill, streak7)
                    setImageViewBitmap(R.id.widget_heatmap_grid, bmp7)
                    setOnClickPendingIntent(R.id.widget_root, clickIntent)
                }

                // 4×2 宽版：近 13 周（13×7 贡献图）
                val summary13 = ReadingStatsStore.buildHeatmapSummary(allStats, weeks = 13)
                val stats13 = "${ReadingStatsStore.formatCompactDuration(summary13.totalSeconds)} · ${ReadingStatsStore.formatCount(summary13.totalNovelWords)}字 · ${ReadingStatsStore.formatCount(summary13.totalComicPages)}页"
                val streak13 = if (summary13.streakDays > 0) "连续 ${summary13.streakDays} 天" else "近 13 周"
                val bmp13 = ReadingStatsWidgetRenderer.renderHeatmapGridOnly(
                    summary = summary13,
                    isDark = isDark,
                    widthPx = 480,
                    heightPx = 210,
                )
                val wideViews = RemoteViews(context.packageName, R.layout.widget_heatmap_wide).apply {
                    setTextViewText(R.id.widget_heatmap_stats, stats13)
                    setTextViewText(R.id.widget_streak_pill, streak13)
                    setImageViewBitmap(R.id.widget_heatmap_grid, bmp13)
                    setOnClickPendingIntent(R.id.widget_root, clickIntent)
                }

                val finalViews = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    RemoteViews(
                        mapOf(
                            SizeF(110f, 110f) to compactViews,
                            SizeF(230f, 110f) to wideViews,
                        ),
                    )
                } else {
                    val opts = options ?: manager.getAppWidgetOptions(appWidgetId)
                    val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
                    if (minW < 210) compactViews else wideViews
                }
                manager.updateAppWidget(appWidgetId, finalViews)
            }
        }
    }
}

object ReadingStatsWidgetUpdater {

    fun requestUpdate(context: Context) {
        runCatching {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)

            val calIds = manager.getAppWidgetIds(ComponentName(appCtx, ReadingCalendarWidgetProvider::class.java))
            for (id in calIds) {
                ReadingCalendarWidgetProvider.updateWidget(appCtx, manager, id)
            }

            val heatIds = manager.getAppWidgetIds(ComponentName(appCtx, ReadingHeatmapWidgetProvider::class.java))
            for (id in heatIds) {
                ReadingHeatmapWidgetProvider.updateWidget(appCtx, manager, id)
            }
        }
    }

    internal fun isNightMode(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    internal fun openAppPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
