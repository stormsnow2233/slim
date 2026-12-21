package com.storm.shijuan.data

import android.content.Context
import android.content.SharedPreferences
import com.storm.shijuan.widget.ReadingStatsWidgetUpdater
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/** 单日阅读统计数据（小说阅读 + 漫画阅读 + 听书）。 */
data class DailyReadingStat(
    val dateKey: String,
    val readingSeconds: Long = 0L,
    val novelWords: Long = 0L,
    val comicPages: Long = 0L,
) {
    val hasActivity: Boolean
        get() = readingSeconds >= 10L || novelWords > 0L || comicPages > 0L

    /** 综合活跃度评分（用于热力图 0..4 档着色）：约每 1 分钟 / 350 字 / 3 页计 1 分。 */
    fun activityScore(): Double =
        readingSeconds / 60.0 + novelWords / 350.0 + comicPages / 3.0
}

/** 月度汇总（供「月度阅读卡」小组件与统计视图使用）。 */
data class MonthReadingSummary(
    val year: Int,
    val month: Int, // 1..12
    val daysInMonth: Int,
    val firstDayOfWeek: Int, // 0 = Sunday .. 6 = Saturday
    val todayDayOfMonth: Int, // -1 if not current month
    val totalSeconds: Long,
    val totalNovelWords: Long,
    val totalComicPages: Long,
    val activeDays: Set<Int>,
)

/** 热力图单个格子。 */
data class HeatmapCell(
    val dateKey: String,
    val level: Int, // 0..4
    val readingSeconds: Long,
    val novelWords: Long,
    val comicPages: Long,
)

/** 近 N 周热力图汇总（供「阅读热力图」小组件使用）。 */
data class HeatmapSummary(
    val weeks: Int,
    val cells: List<HeatmapCell>, // 按周列优先或日期升序，长度 = weeks * 7，最后一天为本周六或今天对齐
    val totalSeconds: Long,
    val totalNovelWords: Long,
    val totalComicPages: Long,
    val activeDaysCount: Int,
    val streakDays: Int,
)

/** 格式化后的时长拆分（大数字 + 单位），方便小组件突出显示大号数值。 */
data class FormattedDuration(
    val value: String,
    val unit: String,
)

/**
 * 轻量本地阅读统计仓库：
 * - 按自然日（yyyy-MM-dd）记录阅读时长（秒）、小说阅读字数、漫画阅读页数
 * - 独立存放在 SharedPreferences("shijuan_reading_stats")，AppWidgetProvider 可直接零依赖读取
 * - 自动清理超过 366 天的旧记录，保持体积轻量
 */
object ReadingStatsStore {

    private const val PREF_NAME = "shijuan_reading_stats"
    private const val KEY_DAILY_JSON = "daily_stats_v1"
    private const val MAX_RETAIN_DAYS = 366
    private const val WIDGET_THROTTLE_MS = 30_000L

    private val lock = Any()
    @Volatile
    private var lastWidgetPushMs: Long = 0L

    /** 前台阅读器（小说/漫画）是否正在计时，供后台听书避免重复计时。 */
    val isReaderForeground = AtomicBoolean(false)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun todayKey(nowMs: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        return formatDateKey(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    }

    fun formatDateKey(year: Int, month: Int, day: Int): String =
        String.format(Locale.US, "%04d-%02d-%02d", year, month, day)

    fun loadAll(context: Context): Map<String, DailyReadingStat> = synchronized(lock) {
        parseJson(prefs(context).getString(KEY_DAILY_JSON, null))
    }

    fun recordReadingSeconds(
        context: Context,
        deltaSeconds: Long,
        forceWidgetRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (deltaSeconds <= 0L) return
        val clamped = deltaSeconds.coerceAtMost(3600L)
        mutateToday(context, nowMs, forceWidgetRefresh) { cur ->
            cur.copy(readingSeconds = cur.readingSeconds + clamped)
        }
    }

    fun recordNovelWords(
        context: Context,
        deltaWords: Long,
        forceWidgetRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (deltaWords <= 0L) return
        val clamped = deltaWords.coerceAtMost(200_000L)
        mutateToday(context, nowMs, forceWidgetRefresh) { cur ->
            cur.copy(novelWords = cur.novelWords + clamped)
        }
    }

    fun recordComicPages(
        context: Context,
        deltaPages: Long,
        forceWidgetRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (deltaPages <= 0L) return
        val clamped = deltaPages.coerceAtMost(500L)
        mutateToday(context, nowMs, forceWidgetRefresh) { cur ->
            cur.copy(comicPages = cur.comicPages + clamped)
        }
    }

    fun notifyWidgetsNow(context: Context) {
        lastWidgetPushMs = System.currentTimeMillis()
        ReadingStatsWidgetUpdater.requestUpdate(context.applicationContext)
    }

    private fun mutateToday(
        context: Context,
        nowMs: Long,
        forceWidgetRefresh: Boolean,
        transform: (DailyReadingStat) -> DailyReadingStat,
    ) {
        val appCtx = context.applicationContext
        val key = todayKey(nowMs)
        synchronized(lock) {
            val sp = prefs(appCtx)
            val map = parseJson(sp.getString(KEY_DAILY_JSON, null)).toMutableMap()
            val cur = map[key] ?: DailyReadingStat(key)
            map[key] = transform(cur)
            pruneOldEntries(map, nowMs)
            sp.edit().putString(KEY_DAILY_JSON, serializeJson(map)).apply()
        }
        val now = System.currentTimeMillis()
        if (forceWidgetRefresh || now - lastWidgetPushMs >= WIDGET_THROTTLE_MS) {
            lastWidgetPushMs = now
            ReadingStatsWidgetUpdater.requestUpdate(appCtx)
        }
    }

    private fun pruneOldEntries(map: MutableMap<String, DailyReadingStat>, nowMs: Long) {
        if (map.size <= MAX_RETAIN_DAYS) return
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, -MAX_RETAIN_DAYS)
        }
        val cutoff = formatDateKey(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
        val it = map.keys.iterator()
        while (it.hasNext()) {
            if (it.next() < cutoff) it.remove()
        }
    }

    internal fun parseJson(raw: String?): Map<String, DailyReadingStat> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, DailyReadingStat>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = obj.optJSONObject(k) ?: continue
                result[k] = DailyReadingStat(
                    dateKey = k,
                    readingSeconds = item.optLong("s", 0L).coerceAtLeast(0L),
                    novelWords = item.optLong("w", 0L).coerceAtLeast(0L),
                    comicPages = item.optLong("p", 0L).coerceAtLeast(0L),
                )
            }
            result
        }.getOrDefault(emptyMap())
    }

    internal fun serializeJson(map: Map<String, DailyReadingStat>): String {
        val root = JSONObject()
        for ((k, v) in map) {
            val item = JSONObject()
            if (v.readingSeconds > 0L) item.put("s", v.readingSeconds)
            if (v.novelWords > 0L) item.put("w", v.novelWords)
            if (v.comicPages > 0L) item.put("p", v.comicPages)
            if (item.length() > 0) root.put(k, item)
        }
        return root.toString()
    }

    /** 计算指定年月的月度阅读统计。 */
    fun buildMonthSummary(
        allStats: Map<String, DailyReadingStat>,
        nowMs: Long = System.currentTimeMillis(),
    ): MonthReadingSummary {
        val todayCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val year = todayCal.get(Calendar.YEAR)
        val month = todayCal.get(Calendar.MONTH) + 1
        val todayDay = todayCal.get(Calendar.DAY_OF_MONTH)

        val firstCal = Calendar.getInstance().apply {
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val daysInMonth = firstCal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val firstDayOfWeek = firstCal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY // 0..6

        var totalSeconds = 0L
        var totalWords = 0L
        var totalPages = 0L
        val activeDays = LinkedHashSet<Int>()

        for (day in 1..daysInMonth) {
            val key = formatDateKey(year, month, day)
            val stat = allStats[key] ?: continue
            totalSeconds += stat.readingSeconds
            totalWords += stat.novelWords
            totalPages += stat.comicPages
            if (stat.hasActivity) activeDays.add(day)
        }

        return MonthReadingSummary(
            year = year,
            month = month,
            daysInMonth = daysInMonth,
            firstDayOfWeek = firstDayOfWeek,
            todayDayOfMonth = todayDay,
            totalSeconds = totalSeconds,
            totalNovelWords = totalWords,
            totalComicPages = totalPages,
            activeDays = activeDays,
        )
    }

    /**
     * 生成近 [weeks] 周的热力图网格（共 weeks * 7 格），最后一列末尾对齐到今天所在的这一周周六，
     * 超出今天的未来格子 level = -1（不绘制/占位）。
     */
    fun buildHeatmapSummary(
        allStats: Map<String, DailyReadingStat>,
        weeks: Int = 13,
        nowMs: Long = System.currentTimeMillis(),
    ): HeatmapSummary {
        val todayCal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayKeyStr = formatDateKey(
            todayCal.get(Calendar.YEAR),
            todayCal.get(Calendar.MONTH) + 1,
            todayCal.get(Calendar.DAY_OF_MONTH),
        )
        val todayDow = todayCal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY // 0=Sun..6=Sat

        // 计算本周周六作为网格最后一个格子，往前推 weeks * 7 - 1 天即为第一列周日
        val endCal = (todayCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 6 - todayDow)
        }
        val startCal = (endCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -(weeks * 7 - 1))
        }

        val totalCells = weeks * 7
        val rawStats = ArrayList<Pair<String, DailyReadingStat?>>(totalCells)
        val scores = ArrayList<Double>()
        var totalSeconds = 0L
        var totalWords = 0L
        var totalPages = 0L
        var activeDaysCount = 0

        val cursor = startCal.clone() as Calendar
        for (i in 0 until totalCells) {
            val key = formatDateKey(
                cursor.get(Calendar.YEAR),
                cursor.get(Calendar.MONTH) + 1,
                cursor.get(Calendar.DAY_OF_MONTH),
            )
            if (key > todayKeyStr) {
                rawStats.add(key to null)
            } else {
                val stat = allStats[key] ?: DailyReadingStat(key)
                rawStats.add(key to stat)
                totalSeconds += stat.readingSeconds
                totalWords += stat.novelWords
                totalPages += stat.comicPages
                if (stat.hasActivity) {
                    activeDaysCount++
                    scores.add(stat.activityScore())
                }
            }
            cursor.add(Calendar.DAY_OF_YEAR, 1)
        }

        val maxScore = max(scores.maxOrNull() ?: 0.0, 60.0) // 至少 60 分（约 1 小时阅读）为满档，避免读 2 分钟就全亮深绿
        val cells = rawStats.map { (key, stat) ->
            if (stat == null) {
                HeatmapCell(dateKey = key, level = -1, readingSeconds = 0L, novelWords = 0L, comicPages = 0L)
            } else {
                val level = computeHeatmapLevel(stat, maxScore)
                HeatmapCell(
                    dateKey = key,
                    level = level,
                    readingSeconds = stat.readingSeconds,
                    novelWords = stat.novelWords,
                    comicPages = stat.comicPages,
                )
            }
        }

        val streak = computeStreakDays(allStats, todayCal)

        return HeatmapSummary(
            weeks = weeks,
            cells = cells,
            totalSeconds = totalSeconds,
            totalNovelWords = totalWords,
            totalComicPages = totalPages,
            activeDaysCount = activeDaysCount,
            streakDays = streak,
        )
    }

    internal fun computeHeatmapLevel(stat: DailyReadingStat, referenceMaxScore: Double): Int {
        if (!stat.hasActivity) return 0
        val ratio = (stat.activityScore() / referenceMaxScore.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        return when {
            ratio <= 0.18 -> 1
            ratio <= 0.45 -> 2
            ratio <= 0.75 -> 3
            else -> 4
        }
    }

    internal fun computeStreakDays(allStats: Map<String, DailyReadingStat>, todayCal: Calendar): Int {
        val cursor = todayCal.clone() as Calendar
        val todayKeyStr = formatDateKey(
            cursor.get(Calendar.YEAR),
            cursor.get(Calendar.MONTH) + 1,
            cursor.get(Calendar.DAY_OF_MONTH),
        )
        // 如果今天还没开始读，允许从昨天起算当前连续天数
        if (allStats[todayKeyStr]?.hasActivity != true) {
            cursor.add(Calendar.DAY_OF_YEAR, -1)
        }
        var streak = 0
        while (streak < MAX_RETAIN_DAYS) {
            val key = formatDateKey(
                cursor.get(Calendar.YEAR),
                cursor.get(Calendar.MONTH) + 1,
                cursor.get(Calendar.DAY_OF_MONTH),
            )
            if (allStats[key]?.hasActivity == true) {
                streak++
                cursor.add(Calendar.DAY_OF_YEAR, -1)
            } else {
                break
            }
        }
        return streak
    }

    /** 格式化时长：>= 60 分钟显示小时（如 16 小时 / 1.5 小时），否则显示分钟。 */
    fun formatDuration(seconds: Long): FormattedDuration {
        if (seconds < 60L) {
            return FormattedDuration(value = "0", unit = "分钟")
        }
        val minutes = seconds / 60L
        return if (minutes < 60L) {
            FormattedDuration(value = minutes.toString(), unit = "分钟")
        } else {
            val hours = seconds / 3600.0
            val rounded10 = (hours * 10.0).roundToInt()
            val text = if (rounded10 >= 100 || rounded10 % 10 == 0) {
                (rounded10 / 10).toString()
            } else {
                String.format(Locale.US, "%.1f", rounded10 / 10.0)
            }
            FormattedDuration(value = text, unit = "小时")
        }
    }

    /** 紧凑时长文本（用于热力图顶栏），如 "16.5h" / "42m" / "0m"。 */
    fun formatCompactDuration(seconds: Long): String {
        val d = formatDuration(seconds)
        return if (d.unit == "小时") "${d.value}h" else "${d.value}m"
    }

    /** 格式化字数 / 页数（如 12.8万 / 3420）。 */
    fun formatCount(count: Long): String = when {
        count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
        count >= 10_000L -> {
            val v = count / 10_000.0
            if (v >= 100.0) "${v.roundToInt()}万" else String.format(Locale.US, "%.1f万", v)
        }
        else -> count.toString()
    }

    /** 中文月份名称（一月..十二月）。 */
    fun chineseMonthName(month: Int): String = when (month) {
        1 -> "一月"
        2 -> "二月"
        3 -> "三月"
        4 -> "四月"
        5 -> "五月"
        6 -> "六月"
        7 -> "七月"
        8 -> "八月"
        9 -> "九月"
        10 -> "十月"
        11 -> "十一月"
        12 -> "十二月"
        else -> "${month}月"
    }

    /** 统计正文有效字数（排除空白字符）。 */
    fun countEffectiveChars(text: String): Int {
        var count = 0
        for (ch in text) {
            if (!ch.isWhitespace()) count++
        }
        return count
    }
}
