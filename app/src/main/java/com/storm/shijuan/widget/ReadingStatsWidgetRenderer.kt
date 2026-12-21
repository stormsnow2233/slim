package com.storm.shijuan.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.storm.shijuan.data.HeatmapSummary
import com.storm.shijuan.data.MonthReadingSummary
import java.util.Locale
import kotlin.math.min

/**
 * 仅绘制桌面小组件中的纯图形区域（打卡日历网格 / 热力图矩阵），
 * 卡片背景、文字和数字全部由原生 RemoteViews 矢量与系统字体渲染，做到边缘贴合零模糊。
 */
object ReadingStatsWidgetRenderer {

    private val WEEKDAYS = arrayOf("日", "一", "二", "三", "四", "五", "六")

    /**
     * 绘制当月打卡日历网格（用于 4×2 月度阅读卡右侧，透明底，高 DPI 约 420×340 ≈ 570 KB）。
     */
    fun renderCalendarGridOnly(
        summary: MonthReadingSummary,
        isDark: Boolean,
        widthPx: Int = 420,
        heightPx: Int = 340,
    ): Bitmap {
        val w = widthPx.coerceIn(280, 440)
        val h = heightPx.coerceIn(220, 360)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val primaryText = if (isDark) Color.parseColor("#F3F5FA") else Color.parseColor("#181C24")
        val secondaryText = if (isDark) Color.parseColor("#9BA3B5") else Color.parseColor("#6B7280")
        val mutedText = if (isDark) Color.parseColor("#545C6E") else Color.parseColor("#B4BCC8")
        val accent = if (isDark) Color.parseColor("#7290FF") else Color.parseColor("#4F6EF7")

        val s = min(w / 420f, h / 340f)
        val padX = 4f * s

        // 顶部年/月
        val ymPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 24f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val ymY = 24f * s
        canvas.drawText(
            String.format(Locale.US, "%04d/%02d", summary.year, summary.month),
            w / 2f,
            ymY,
            ymPaint,
        )

        // 星期表头
        val calW = w - padX * 2f
        val colW = calW / 7f
        val weekdayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = 20f * s
            textAlign = Paint.Align.CENTER
        }
        val weekdayY = ymY + 34f * s
        for (c in 0 until 7) {
            canvas.drawText(WEEKDAYS[c], padX + colW * (c + 0.5f), weekdayY, weekdayPaint)
        }

        // 日期格子
        val totalSlots = summary.firstDayOfWeek + summary.daysInMonth
        val rows = ((totalSlots + 6) / 7).coerceAtLeast(5)
        val gridTop = weekdayY + 14f * s
        val gridH = (h - gridTop - 4f * s).coerceAtLeast(100f)
        val rowH = gridH / rows
        val circleR = min(colW, rowH) * 0.41f

        val activeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            style = Paint.Style.FILL
        }
        val todayRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            style = Paint.Style.STROKE
            strokeWidth = 2.6f * s
        }
        val dayTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (circleR * 1.12f).coerceIn(16f * s, 23f * s)
            textAlign = Paint.Align.CENTER
        }

        for (day in 1..summary.daysInMonth) {
            val slot = summary.firstDayOfWeek + (day - 1)
            val row = slot / 7
            val col = slot % 7
            val cx = padX + colW * (col + 0.5f)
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
                    canvas.drawCircle(cx, cy, circleR - 1.2f * s, todayRingPaint)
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

    /**
     * 绘制纯热力图矩阵（支持 4×2 的 13×7 和 2×2 的 7×7，透明底，铺满容器边缘）。
     */
    fun renderHeatmapGridOnly(
        summary: HeatmapSummary,
        isDark: Boolean,
        widthPx: Int,
        heightPx: Int,
    ): Bitmap {
        val w = widthPx.coerceIn(240, 560)
        val h = heightPx.coerceIn(160, 280)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val levels = if (isDark) {
            intArrayOf(
                Color.parseColor("#1C2128"),
                Color.parseColor("#0E4429"),
                Color.parseColor("#006D32"),
                Color.parseColor("#26A641"),
                Color.parseColor("#39D353"),
            )
        } else {
            intArrayOf(
                Color.parseColor("#EBEDF0"),
                Color.parseColor("#9BE9A8"),
                Color.parseColor("#40C463"),
                Color.parseColor("#30A14E"),
                Color.parseColor("#216E39"),
            )
        }

        val cols = summary.weeks.coerceAtLeast(1)
        val rows = 7
        val gap = min(w / (cols * 6.5f), h / (rows * 6.5f)).coerceIn(4f, 10f)
        val cellW = (w - gap * (cols - 1)) / cols
        val cellH = (h - gap * (rows - 1)) / rows
        val radius = min(cellW, cellH) * 0.24f

        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val rect = RectF()

        for (i in summary.cells.indices) {
            val cell = summary.cells[i]
            val col = i / 7
            val row = i % 7
            if (col >= cols) break

            val left = col * (cellW + gap)
            val top = row * (cellH + gap)
            rect.set(left, top, left + cellW, top + cellH)

            if (cell.level < 0) {
                cellPaint.color = levels[0]
                cellPaint.alpha = 95
            } else {
                cellPaint.color = levels[cell.level.coerceIn(0, 4)]
                cellPaint.alpha = 255
            }
            canvas.drawRoundRect(rect, radius, radius, cellPaint)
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
