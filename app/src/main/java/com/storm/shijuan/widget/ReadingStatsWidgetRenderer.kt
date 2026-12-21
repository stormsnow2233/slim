package com.storm.shijuan.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.storm.shijuan.data.HeatmapSummary
import com.storm.shijuan.data.MonthReadingSummary
import com.storm.shijuan.data.ReadingStatsStore
import java.util.Locale
import kotlin.math.min

/**
 * 使用高 DPI Canvas 直接绘制桌面小组件卡片，确保日历圆点、热力图矩阵和排版在不同桌面网格下都清晰锐利，
 * 同时不引入额外重型依赖（零 APK 体积膨胀）。
 */
object ReadingStatsWidgetRenderer {

    private val WEEKDAYS = arrayOf("日", "一", "二", "三", "四", "五", "六")

    private fun resolveSafeSize(widthPx: Int, heightPx: Int): Pair<Int, Int> {
        var w = widthPx.coerceIn(420, 720)
        var h = heightPx.coerceIn(200, 340)
        val maxPixels = 195_000 // ~780 KB in ARGB_8888, safely below Android 1 MB Binder limit
        val cur = w.toLong() * h.toLong()
        if (cur > maxPixels) {
            val scale = kotlin.math.sqrt(maxPixels.toDouble() / cur.toDouble())
            w = (w * scale).toInt().coerceAtLeast(360)
            h = (h * scale).toInt().coerceAtLeast(180)
        }
        return w to h
    }

    fun renderMonthlyCard(
        context: Context,
        summary: MonthReadingSummary,
        widthPx: Int,
        heightPx: Int,
        isDark: Boolean,
    ): Bitmap {
        val (w, h) = resolveSafeSize(widthPx, heightPx)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 按基准高度 360px 缩放，确保不同分辨率与网格尺寸比例一致
        val s = min(w / 780f, h / 360f).coerceIn(0.65f, 2.2f)

        val bgColor = if (isDark) Color.parseColor("#14171F") else Color.parseColor("#FFFFFF")
        val borderColor = if (isDark) Color.parseColor("#262C3A") else Color.parseColor("#E9ECF2")
        val primaryText = if (isDark) Color.parseColor("#F3F5FA") else Color.parseColor("#181C24")
        val secondaryText = if (isDark) Color.parseColor("#9BA3B5") else Color.parseColor("#6B7280")
        val mutedText = if (isDark) Color.parseColor("#545C6E") else Color.parseColor("#B4BCC8")
        val accent = if (isDark) Color.parseColor("#6C8BFF") else Color.parseColor("#4F6EF7")
        val accentSoft = if (isDark) Color.parseColor("#243154") else Color.parseColor("#EEF2FF")
        val dividerColor = if (isDark) Color.parseColor("#222836") else Color.parseColor("#F1F3F8")

        val cardRect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val corner = 44f * s

        // 卡片底色
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(cardRect, corner, corner, bgPaint)

        // 极细边框
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderColor
            style = Paint.Style.STROKE
            strokeWidth = 2f * s
        }
        canvas.drawRoundRect(
            RectF(1f * s, 1f * s, w - 1f * s, h - 1f * s),
            corner,
            corner,
            borderPaint,
        )

        val padX = 34f * s
        val padY = 28f * s
        val splitX = w * 0.455f

        // ── 左侧：拾卷徽标 + 月度统计数值 ──
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentSoft }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 20f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val badgeLabel = "拾卷"
        val badgeTextW = badgeTextPaint.measureText(badgeLabel)
        val dotR = 5.5f * s
        val badgeH = 34f * s
        val badgeW = badgeTextW + dotR * 2f + 30f * s
        val badgeRect = RectF(padX, padY, padX + badgeW, padY + badgeH)
        canvas.drawRoundRect(badgeRect, badgeH / 2f, badgeH / 2f, pillPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        canvas.drawCircle(padX + 14f * s + dotR, badgeRect.centerY(), dotR, dotPaint)
        drawVerticallyCenteredText(canvas, badgeLabel, padX + 22f * s + dotR * 2f, badgeRect.centerY(), badgeTextPaint)

        // 月份标题
        val monthTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = 23f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val monthTitleY = badgeRect.bottom + 36f * s
        canvas.drawText("${ReadingStatsStore.chineseMonthName(summary.month)}阅读统计", padX, monthTitleY, monthTitlePaint)

        // 超大时长数值
        val dur = ReadingStatsStore.formatDuration(summary.totalSeconds)
        val bigNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 74f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 26f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bigBaselineY = monthTitleY + 78f * s
        canvas.drawText(dur.value, padX, bigBaselineY, bigNumPaint)
        val numW = bigNumPaint.measureText(dur.value)
        canvas.drawText(dur.unit, padX + numW + 8f * s, bigBaselineY - 4f * s, unitPaint)

        // 字数 · 漫画页数
        val metricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = 21f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val wordsText = ReadingStatsStore.formatCount(summary.totalNovelWords)
        val pagesText = ReadingStatsStore.formatCount(summary.totalComicPages)
        val metricLine = "${wordsText}字 · ${pagesText}页"
        val metricY = bigBaselineY + 38f * s
        canvas.drawText(metricLine, padX, metricY, metricPaint)

        // 底部打卡天数
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 21f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val footerY = (h - padY - 6f * s).coerceAtLeast(metricY + 30f * s)
        canvas.drawText("本月已读 ${summary.activeDays.size}/${summary.daysInMonth} 天", padX, footerY, footerPaint)

        // 轻分割线
        val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dividerColor
            strokeWidth = 1.6f * s
        }
        canvas.drawLine(splitX - 10f * s, padY + 8f * s, splitX - 10f * s, h - padY - 8f * s, divPaint)

        // ── 右侧：当月打卡日历 ──
        val calLeft = splitX + 10f * s
        val calRight = w - padX
        val calW = calRight - calLeft

        // 年/月标题
        val ymPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 22f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val ymBaseline = padY + 24f * s
        canvas.drawText(
            String.format(Locale.US, "%04d/%02d", summary.year, summary.month),
            calLeft + calW / 2f,
            ymBaseline,
            ymPaint,
        )

        // 星期表头
        val colW = calW / 7f
        val weekdayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = 18f * s
            textAlign = Paint.Align.CENTER
        }
        val weekdayY = ymBaseline + 32f * s
        for (c in 0 until 7) {
            canvas.drawText(WEEKDAYS[c], calLeft + colW * (c + 0.5f), weekdayY, weekdayPaint)
        }

        // 日期格子（最多 6 行）
        val totalSlots = summary.firstDayOfWeek + summary.daysInMonth
        val rows = ((totalSlots + 6) / 7).coerceAtLeast(5)
        val gridTop = weekdayY + 14f * s
        val gridBottom = h - padY + 2f * s
        val rowH = (gridBottom - gridTop) / rows
        val circleR = min(colW, rowH) * 0.39f

        val activeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            style = Paint.Style.FILL
        }
        val todayRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * s
        }
        val dayTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (circleR * 1.12f).coerceIn(14f * s, 21f * s)
            textAlign = Paint.Align.CENTER
        }

        for (day in 1..summary.daysInMonth) {
            val slot = summary.firstDayOfWeek + (day - 1)
            val row = slot / 7
            val col = slot % 7
            val cx = calLeft + colW * (col + 0.5f)
            val cy = gridTop + rowH * (row + 0.5f)

            val isToday = day == summary.todayDayOfMonth
            val isActive = day in summary.activeDays
            val isFuture = summary.todayDayOfMonth > 0 && day > summary.todayDayOfMonth
            val label = if (isToday) "今" else day.toString()

            when {
                isActive -> {
                    canvas.drawCircle(cx, cy, circleR, activeCirclePaint)
                    dayTextPaint.color = Color.WHITE
                    dayTextPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                isToday -> {
                    canvas.drawCircle(cx, cy, circleR - 1f * s, todayRingPaint)
                    dayTextPaint.color = accent
                    dayTextPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                isFuture -> {
                    dayTextPaint.color = mutedText
                    dayTextPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                }
                else -> {
                    dayTextPaint.color = secondaryText
                    dayTextPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                }
            }
            drawVerticallyCenteredText(canvas, label, cx, cy, dayTextPaint)
        }

        return bitmap
    }

    fun renderHeatmapCard(
        context: Context,
        summary: HeatmapSummary,
        widthPx: Int,
        heightPx: Int,
        isDark: Boolean,
    ): Bitmap {
        val (w, h) = resolveSafeSize(widthPx, heightPx)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val s = min(w / 780f, h / 360f).coerceIn(0.65f, 2.2f)

        val bgColor = if (isDark) Color.parseColor("#0D1117") else Color.parseColor("#FFFFFF")
        val borderColor = if (isDark) Color.parseColor("#21262D") else Color.parseColor("#E5E9F0")
        val primaryText = if (isDark) Color.parseColor("#E6EDF3") else Color.parseColor("#181C24")
        val secondaryText = if (isDark) Color.parseColor("#8B949E") else Color.parseColor("#6B7280")
        val accent = if (isDark) Color.parseColor("#39D353") else Color.parseColor("#22A04A")
        val pillBg = if (isDark) Color.parseColor("#16281E") else Color.parseColor("#EAF8EE")

        val levels = if (isDark) {
            intArrayOf(
                Color.parseColor("#1C2128"), // 0
                Color.parseColor("#0E4429"), // 1
                Color.parseColor("#006D32"), // 2
                Color.parseColor("#26A641"), // 3
                Color.parseColor("#39D353"), // 4
            )
        } else {
            intArrayOf(
                Color.parseColor("#EBEDF0"), // 0
                Color.parseColor("#9BE9A8"), // 1
                Color.parseColor("#40C463"), // 2
                Color.parseColor("#30A14E"), // 3
                Color.parseColor("#216E39"), // 4
            )
        }

        val corner = 44f * s
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), corner, corner, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderColor
            style = Paint.Style.STROKE
            strokeWidth = 2f * s
        }
        canvas.drawRoundRect(
            RectF(1f * s, 1f * s, w - 1f * s, h - 1f * s),
            corner,
            corner,
            borderPaint,
        )

        val padX = 32f * s
        val padTop = 24f * s
        val padBottom = 26f * s

        // ── 顶部汇总栏 ──
        val dotR = 6f * s
        val headerCy = padTop + 18f * s
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        canvas.drawCircle(padX + dotR, headerCy, dotR, dotPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 23f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val title = "拾卷"
        drawVerticallyCenteredText(canvas, title, padX + dotR * 2f + 10f * s, headerCy, titlePaint)
        val titleEnd = padX + dotR * 2f + 10f * s + titlePaint.measureText(title)

        val statsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = 20f * s
        }
        val durCompact = ReadingStatsStore.formatCompactDuration(summary.totalSeconds)
        val wordsCompact = ReadingStatsStore.formatCount(summary.totalNovelWords)
        val pagesCompact = ReadingStatsStore.formatCount(summary.totalComicPages)
        val statsLine = "$durCompact · ${wordsCompact}字 · ${pagesCompact}页"
        drawVerticallyCenteredText(canvas, statsLine, titleEnd + 16f * s, headerCy, statsPaint)

        // 右上角连续天数徽章
        val streakText = if (summary.streakDays > 0) "连续 ${summary.streakDays} 天" else "近 ${summary.weeks} 周"
        val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 19f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val streakW = streakPaint.measureText(streakText) + 26f * s
        val streakH = 34f * s
        val streakRect = RectF(w - padX - streakW, headerCy - streakH / 2f, w - padX, headerCy + streakH / 2f)
        val streakBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pillBg }
        canvas.drawRoundRect(streakRect, streakH / 2f, streakH / 2f, streakBgPaint)
        drawVerticallyCenteredText(canvas, streakText, streakRect.centerX(), streakRect.centerY(), streakPaint)

        // ── 主体：13 列 × 7 行 热力方块 ──
        val gridTop = headerCy + streakH / 2f + 16f * s
        val gridLeft = padX
        val gridW = w - padX * 2f
        val gridH = h - gridTop - padBottom

        val cols = summary.weeks
        val rows = 7
        val gap = 7f * s
        val cellSize = min(
            (gridW - gap * (cols - 1)) / cols,
            (gridH - gap * (rows - 1)) / rows,
        ).coerceAtLeast(8f)

        val actualGridW = cellSize * cols + gap * (cols - 1)
        val actualGridH = cellSize * rows + gap * (rows - 1)
        val startX = gridLeft + (gridW - actualGridW) / 2f
        val startY = gridTop + (gridH - actualGridH) / 2f
        val cellRadius = cellSize * 0.22f

        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val cellRect = RectF()

        for (i in summary.cells.indices) {
            val cell = summary.cells[i]
            val col = i / 7
            val row = i % 7
            if (col >= cols) break

            val left = startX + col * (cellSize + gap)
            val top = startY + row * (cellSize + gap)
            cellRect.set(left, top, left + cellSize, top + cellSize)

            if (cell.level < 0) {
                // 未来日期：极淡占位，保持矩形网格整齐美观
                cellPaint.color = levels[0]
                cellPaint.alpha = 90
            } else {
                cellPaint.color = levels[cell.level.coerceIn(0, 4)]
                cellPaint.alpha = 255
            }
            canvas.drawRoundRect(cellRect, cellRadius, cellRadius, cellPaint)
        }

        return bitmap
    }

    private fun drawVerticallyCenteredText(
        canvas: Canvas,
        text: String,
        x: Float,
        centerY: Float,
        paint: Paint,
    ) {
        val fm = paint.fontMetrics
        val baseline = centerY - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, baseline, paint)
    }
}
