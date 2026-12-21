package com.storm.shijuan.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.widget.RemoteViews
import com.storm.shijuan.MainActivity
import com.storm.shijuan.R
import com.storm.shijuan.data.ReadingStatsStore
import kotlin.math.roundToInt

/**
 * 桌面小组件 1：拾卷 · 月度阅读卡（4×2）
 * 左侧展示当月阅读时长、小说字数、漫画页数、打卡天数；右侧展示当月打卡日历。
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
                val opts = options ?: manager.getAppWidgetOptions(appWidgetId)
                val (wPx, hPx) = ReadingStatsWidgetUpdater.resolveRenderPixels(context, opts)
                val isDark = ReadingStatsWidgetUpdater.isNightMode(context)
                val allStats = ReadingStatsStore.loadAll(context)
                val summary = ReadingStatsStore.buildMonthSummary(allStats)
                val bitmap = ReadingStatsWidgetRenderer.renderMonthlyCard(
                    context = context,
                    summary = summary,
                    widthPx = wPx,
                    heightPx = hPx,
                    isDark = isDark,
                )
                val views = RemoteViews(context.packageName, R.layout.widget_reading_stats).apply {
                    setImageViewBitmap(R.id.widget_card_image, bitmap)
                    setOnClickPendingIntent(R.id.widget_root, ReadingStatsWidgetUpdater.openAppPendingIntent(context))
                }
                manager.updateAppWidget(appWidgetId, views)
            }
        }
    }
}

/**
 * 桌面小组件 2：拾卷 · 阅读热力图（4×2）
 * 顶部汇总近 13 周时长、字数、漫画页数与连续打卡天数，主体为 13×7 阅读贡献热力图。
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
                val opts = options ?: manager.getAppWidgetOptions(appWidgetId)
                val (wPx, hPx) = ReadingStatsWidgetUpdater.resolveRenderPixels(context, opts)
                val isDark = ReadingStatsWidgetUpdater.isNightMode(context)
                val allStats = ReadingStatsStore.loadAll(context)
                val summary = ReadingStatsStore.buildHeatmapSummary(allStats, weeks = 13)
                val bitmap = ReadingStatsWidgetRenderer.renderHeatmapCard(
                    context = context,
                    summary = summary,
                    widthPx = wPx,
                    heightPx = hPx,
                    isDark = isDark,
                )
                val views = RemoteViews(context.packageName, R.layout.widget_reading_stats).apply {
                    setImageViewBitmap(R.id.widget_card_image, bitmap)
                    setOnClickPendingIntent(R.id.widget_root, ReadingStatsWidgetUpdater.openAppPendingIntent(context))
                }
                manager.updateAppWidget(appWidgetId, views)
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

    internal fun resolveRenderPixels(context: Context, options: Bundle?): Pair<Int, Int> {
        val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val dpW = if (minW > 0) minW else 320
        val dpH = if (minH > 0) minH else 150
        // 以 2x 渲染比例生成清晰位图，避免超过 RemoteViews Binder 限制
        val scale = context.resources.displayMetrics.density.coerceIn(1.5f, 2.2f)
        val wPx = (dpW * scale).roundToInt()
        val hPx = (dpH * scale).roundToInt()
        return wPx to hPx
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
