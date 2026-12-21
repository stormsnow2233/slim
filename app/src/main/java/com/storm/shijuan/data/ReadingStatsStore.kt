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

/** 单日内单本书/漫画的阅读记录。 */
data class BookReadingEntry(
    val id: String,
    val title: String,
    val isComic: Boolean = false,
    val readingSeconds: Long = 0L,
    val novelWords: Long = 0L,
    val comicPages: Long = 0L,
)

/** 单日阅读统计数据（小说阅读 + 漫画阅读 + 听书 + 24 小时时段 + 书目明细）。 */
data class DailyReadingStat(
    val dateKey: String,
    val readingSeconds: Long = 0L,
    val novelWords: Long = 0L,
    val comicPages: Long = 0L,
    val hourlySeconds: Map<Int, Long> = emptyMap(), // key: 0..23
    val books: Map<String, BookReadingEntry> = emptyMap(),
) {
    val hasActivity: Boolean
        get() = readingSeconds >= 10L || novelWords > 0L || comicPages > 0L

    /** 综合活跃度评分（用于热力图 0..4 档着色）：约每 1 分钟 / 350 字 / 3 页计 1 分。 */
    fun activityScore(): Double =
        readingSeconds / 60.0 + novelWords / 350.0 + comicPages / 3.0
}

/** 统计报告周期类型。 */
enum class StatsPeriodKind(val label: String) {
    Week("周报"),
    Month("月报"),
    Year("年报"),
    All("总览"),
}

/** 趋势柱状图单根柱子的数据。 */
data class TrendBarItem(
    val label: String,
    val fullLabel: String,
    val readingSeconds: Long,
    val novelWords: Long,
    val comicPages: Long,
    val isCurrent: Boolean = false,
)

/** 阅读时段高峰画像。 */
data class PeakReadingInsight(
    val peakHour: Int, // 0..23, or -1 if no hourly data
    val windowLabel: String, // e.g. "22:00 - 24:00"
    val personaTitle: String, // e.g. "深夜书虫"
    val personaSubtitle: String,
    val peakSeconds: Long,
)

/** 任意时间段（周报/月报/年报/总览）的完整聚合报告。 */
data class PeriodReadingReport(
    val kind: StatsPeriodKind,
    val title: String, // e.g. "2026年12月" / "12月15日 - 12月21日" / "2026年" / "全部记录"
    val subtitle: String,
    val totalSeconds: Long,
    val totalNovelWords: Long,
    val totalComicPages: Long,
    val activeDays: Int,
    val totalSpanDays: Int,
    val streakDays: Int,
    val avgDailySeconds: Long,
    val trendBars: List<TrendBarItem>,
    val hourlySeconds: LongArray, // length 24
    val peakInsight: PeakReadingInsight,
    val topBooks: List<BookReadingEntry>,
    val canStepForward: Boolean,
)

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
    val level: Int, // 0..4, -1 for future placeholder
    val readingSeconds: Long,
    val novelWords: Long,
    val comicPages: Long,
)

/** 近 N 周热力图汇总（供「阅读热力图」小组件使用）。 */
data class HeatmapSummary(
    val weeks: Int,
    val cells: List<HeatmapCell>,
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
 * - 按自然日（yyyy-MM-dd）记录阅读时长（秒）、小说字数、漫画页数、24 小时时段分布、书目明细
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
        bookId: String = "",
        bookTitle: String = "",
        isComic: Boolean = false,
        forceWidgetRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (deltaSeconds <= 0L) return
        val clamped = deltaSeconds.coerceAtMost(3600L)
        val hour = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
        mutateToday(context, nowMs, forceWidgetRefresh) { cur ->
            val nextHourly = cur.hourlySeconds.toMutableMap()
            nextHourly[hour] = (nextHourly[hour] ?: 0L) + clamped

            val nextBooks = updateBookMap(
                books = cur.books,
                bookId = bookId,
                bookTitle = bookTitle,
                isComic = isComic,
                addSeconds = clamped,
            )
            cur.copy(
                readingSeconds = cur.readingSeconds + clamped,
                hourlySeconds = nextHourly,
                books = nextBooks,
            )
        }
    }

    fun recordNovelWords(
        context: Context,
        deltaWords: Long,
        bookId: String = "",
        bookTitle: String = "",
        forceWidgetRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (deltaWords <= 0L) return
        val clamped = deltaWords.coerceAtMost(200_000L)
        mutateToday(context, nowMs, forceWidgetRefresh) { cur ->
            val nextBooks = updateBookMap(
                books = cur.books,
                bookId = bookId,
                bookTitle = bookTitle,
                isComic = false,
                addWords = clamped,
            )
            cur.copy(
                novelWords = cur.novelWords + clamped,
                books = nextBooks,
            )
        }
    }

    fun recordComicPages(
        context: Context,
        deltaPages: Long,
        bookId: String = "",
        bookTitle: String = "",
        forceWidgetRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (deltaPages <= 0L) return
        val clamped = deltaPages.coerceAtMost(500L)
        mutateToday(context, nowMs, forceWidgetRefresh) { cur ->
            val nextBooks = updateBookMap(
                books = cur.books,
                bookId = bookId,
                bookTitle = bookTitle,
                isComic = true,
                addPages = clamped,
            )
            cur.copy(
                comicPages = cur.comicPages + clamped,
                books = nextBooks,
            )
        }
    }

    private fun updateBookMap(
        books: Map<String, BookReadingEntry>,
        bookId: String,
        bookTitle: String,
        isComic: Boolean,
        addSeconds: Long = 0L,
        addWords: Long = 0L,
        addPages: Long = 0L,
    ): Map<String, BookReadingEntry> {
        val cleanTitle = bookTitle.trim()
        val key = bookId.trim().ifBlank { cleanTitle }
        if (key.isBlank() || cleanTitle.isBlank()) return books
        val map = books.toMutableMap()
        val prev = map[key]
        map[key] = BookReadingEntry(
            id = key,
            title = cleanTitle.take(40),
            isComic = prev?.isComic ?: isComic,
            readingSeconds = (prev?.readingSeconds ?: 0L) + addSeconds,
            novelWords = (prev?.novelWords ?: 0L) + addWords,
            comicPages = (prev?.comicPages ?: 0L) + addPages,
        )
        return map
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
                val hourly = LinkedHashMap<Int, Long>()
                val hObj = item.optJSONObject("h")
                if (hObj != null) {
                    val hKeys = hObj.keys()
                    while (hKeys.hasNext()) {
                        val hk = hKeys.next()
                        val hInt = hk.toIntOrNull() ?: continue
                        val sec = hObj.optLong(hk, 0L).coerceAtLeast(0L)
                        if (hInt in 0..23 && sec > 0L) hourly[hInt] = sec
                    }
                }
                val books = LinkedHashMap<String, BookReadingEntry>()
                val bObj = item.optJSONObject("b")
                if (bObj != null) {
                    val bKeys = bObj.keys()
                    while (bKeys.hasNext()) {
                        val bk = bKeys.next()
                        val bo = bObj.optJSONObject(bk) ?: continue
                        val title = bo.optString("t").trim()
                        if (title.isBlank()) continue
                        books[bk] = BookReadingEntry(
                            id = bk,
                            title = title,
                            isComic = bo.optBoolean("c", false),
                            readingSeconds = bo.optLong("s", 0L).coerceAtLeast(0L),
                            novelWords = bo.optLong("w", 0L).coerceAtLeast(0L),
                            comicPages = bo.optLong("p", 0L).coerceAtLeast(0L),
                        )
                    }
                }
                result[k] = DailyReadingStat(
                    dateKey = k,
                    readingSeconds = item.optLong("s", 0L).coerceAtLeast(0L),
                    novelWords = item.optLong("w", 0L).coerceAtLeast(0L),
                    comicPages = item.optLong("p", 0L).coerceAtLeast(0L),
                    hourlySeconds = hourly,
                    books = books,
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
            if (v.hourlySeconds.isNotEmpty()) {
                val hObj = JSONObject()
                for ((hr, sec) in v.hourlySeconds) {
                    if (hr in 0..23 && sec > 0L) hObj.put(hr.toString(), sec)
                }
                if (hObj.length() > 0) item.put("h", hObj)
            }
            if (v.books.isNotEmpty()) {
                val bObj = JSONObject()
                for ((bk, entry) in v.books) {
                    val bo = JSONObject()
                    bo.put("t", entry.title)
                    if (entry.isComic) bo.put("c", true)
                    if (entry.readingSeconds > 0L) bo.put("s", entry.readingSeconds)
                    if (entry.novelWords > 0L) bo.put("w", entry.novelWords)
                    if (entry.comicPages > 0L) bo.put("p", entry.comicPages)
                    bObj.put(bk, bo)
                }
                if (bObj.length() > 0) item.put("b", bObj)
            }
            if (item.length() > 0) root.put(k, item)
        }
        return root.toString()
    }

    /**
     * 构建用户自选周期（周报 / 月报 / 年报 / 总览）的详细阅读报告。
     * [offset] = 0 表示当前周期，-1 表示上一周/上一月/上一年，依此类推。
     */
    fun buildPeriodReport(
        allStats: Map<String, DailyReadingStat>,
        kind: StatsPeriodKind,
        offset: Int = 0,
        nowMs: Long = System.currentTimeMillis(),
    ): PeriodReadingReport {
        val safeOffset = offset.coerceAtMost(0)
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
        val streak = computeStreakDays(allStats, todayCal)

        val periodDays = ArrayList<DailyReadingStat>()
        val trendBars = ArrayList<TrendBarItem>()
        val title: String
        val subtitle: String
        val totalSpanDays: Int

        when (kind) {
            StatsPeriodKind.Week -> {
                // 以周一为一周起始
                val startCal = (todayCal.clone() as Calendar).apply {
                    val dow = get(Calendar.DAY_OF_WEEK)
                    val daysFromMonday = if (dow == Calendar.SUNDAY) 6 else dow - Calendar.MONDAY
                    add(Calendar.DAY_OF_YEAR, -daysFromMonday + safeOffset * 7)
                }
                val endCal = (startCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 6) }
                title = String.format(
                    Locale.US,
                    "%d月%d日 - %d月%d日",
                    startCal.get(Calendar.MONTH) + 1,
                    startCal.get(Calendar.DAY_OF_MONTH),
                    endCal.get(Calendar.MONTH) + 1,
                    endCal.get(Calendar.DAY_OF_MONTH),
                )
                subtitle = if (safeOffset == 0) "本周阅读周报" else "${startCal.get(Calendar.YEAR)}年阅读周报"
                totalSpanDays = 7
                val weekLabels = arrayOf("一", "二", "三", "四", "五", "六", "日")
                val cursor = startCal.clone() as Calendar
                for (i in 0 until 7) {
                    val key = formatDateKey(
                        cursor.get(Calendar.YEAR),
                        cursor.get(Calendar.MONTH) + 1,
                        cursor.get(Calendar.DAY_OF_MONTH),
                    )
                    val stat = allStats[key] ?: DailyReadingStat(key)
                    periodDays.add(stat)
                    trendBars.add(
                        TrendBarItem(
                            label = weekLabels[i],
                            fullLabel = "${cursor.get(Calendar.MONTH) + 1}月${cursor.get(Calendar.DAY_OF_MONTH)}日 周${weekLabels[i]}",
                            readingSeconds = stat.readingSeconds,
                            novelWords = stat.novelWords,
                            comicPages = stat.comicPages,
                            isCurrent = key == todayKeyStr,
                        ),
                    )
                    cursor.add(Calendar.DAY_OF_YEAR, 1)
                }
            }

            StatsPeriodKind.Month -> {
                val targetCal = (todayCal.clone() as Calendar).apply {
                    set(Calendar.DAY_OF_MONTH, 1)
                    add(Calendar.MONTH, safeOffset)
                }
                val y = targetCal.get(Calendar.YEAR)
                val m = targetCal.get(Calendar.MONTH) + 1
                val daysInMonth = targetCal.getActualMaximum(Calendar.DAY_OF_MONTH)
                title = "${y}年${m}月"
                subtitle = if (safeOffset == 0) "本月阅读月报" else "${chineseMonthName(m)}阅读月报"
                totalSpanDays = daysInMonth
                for (d in 1..daysInMonth) {
                    val key = formatDateKey(y, m, d)
                    val stat = allStats[key] ?: DailyReadingStat(key)
                    periodDays.add(stat)
                    trendBars.add(
                        TrendBarItem(
                            label = if (d == 1 || d % 5 == 0 || d == daysInMonth) d.toString() else "",
                            fullLabel = "${m}月${d}日",
                            readingSeconds = stat.readingSeconds,
                            novelWords = stat.novelWords,
                            comicPages = stat.comicPages,
                            isCurrent = key == todayKeyStr,
                        ),
                    )
                }
            }

            StatsPeriodKind.Year -> {
                val targetYear = todayCal.get(Calendar.YEAR) + safeOffset
                title = "${targetYear}年"
                subtitle = if (safeOffset == 0) "年度阅读报告" else "${targetYear}年度阅读报告"
                val curYear = todayCal.get(Calendar.YEAR)
                val curMonth = todayCal.get(Calendar.MONTH) + 1
                totalSpanDays = if (targetYear % 4 == 0 && (targetYear % 100 != 0 || targetYear % 400 == 0)) 366 else 365
                for (m in 1..12) {
                    val mCal = Calendar.getInstance().apply {
                        clear()
                        set(Calendar.YEAR, targetYear)
                        set(Calendar.MONTH, m - 1)
                        set(Calendar.DAY_OF_MONTH, 1)
                    }
                    val dim = mCal.getActualMaximum(Calendar.DAY_OF_MONTH)
                    var mSec = 0L
                    var mWords = 0L
                    var mPages = 0L
                    for (d in 1..dim) {
                        val key = formatDateKey(targetYear, m, d)
                        val stat = allStats[key] ?: continue
                        periodDays.add(stat)
                        mSec += stat.readingSeconds
                        mWords += stat.novelWords
                        mPages += stat.comicPages
                    }
                    trendBars.add(
                        TrendBarItem(
                            label = "${m}月",
                            fullLabel = "${targetYear}年${m}月",
                            readingSeconds = mSec,
                            novelWords = mWords,
                            comicPages = mPages,
                            isCurrent = targetYear == curYear && m == curMonth,
                        ),
                    )
                }
            }

            StatsPeriodKind.All -> {
                title = "累计阅读总览"
                subtitle = "全部历史阅读档案"
                val sortedKeys = allStats.keys.sorted()
                for (k in sortedKeys) {
                    allStats[k]?.let { periodDays.add(it) }
                }
                totalSpanDays = max(periodDays.size, 1)
                // 最近 6 个月月度柱状图
                for (mOff in -5..0) {
                    val mCal = (todayCal.clone() as Calendar).apply {
                        set(Calendar.DAY_OF_MONTH, 1)
                        add(Calendar.MONTH, mOff)
                    }
                    val y = mCal.get(Calendar.YEAR)
                    val m = mCal.get(Calendar.MONTH) + 1
                    val dim = mCal.getActualMaximum(Calendar.DAY_OF_MONTH)
                    var mSec = 0L
                    var mWords = 0L
                    var mPages = 0L
                    for (d in 1..dim) {
                        val stat = allStats[formatDateKey(y, m, d)] ?: continue
                        mSec += stat.readingSeconds
                        mWords += stat.novelWords
                        mPages += stat.comicPages
                    }
                    trendBars.add(
                        TrendBarItem(
                            label = "${m}月",
                            fullLabel = "${y}年${m}月",
                            readingSeconds = mSec,
                            novelWords = mWords,
                            comicPages = mPages,
                            isCurrent = mOff == 0,
                        ),
                    )
                }
            }
        }

        var totalSeconds = 0L
        var totalWords = 0L
        var totalPages = 0L
        var activeDays = 0
        val hourly = LongArray(24)
        val mergedBooks = LinkedHashMap<String, BookReadingEntry>()

        for (day in periodDays) {
            totalSeconds += day.readingSeconds
            totalWords += day.novelWords
            totalPages += day.comicPages
            if (day.hasActivity) activeDays++
            for ((hr, sec) in day.hourlySeconds) {
                if (hr in 0..23) hourly[hr] += sec
            }
            for ((bk, entry) in day.books) {
                val prev = mergedBooks[bk]
                mergedBooks[bk] = if (prev == null) {
                    entry
                } else {
                    prev.copy(
                        title = entry.title.ifBlank { prev.title },
                        readingSeconds = prev.readingSeconds + entry.readingSeconds,
                        novelWords = prev.novelWords + entry.novelWords,
                        comicPages = prev.comicPages + entry.comicPages,
                    )
                }
            }
        }

        val topBooks = mergedBooks.values
            .sortedWith(
                compareByDescending<BookReadingEntry> { it.readingSeconds }
                    .thenByDescending { it.novelWords + it.comicPages * 200L },
            )
            .take(12)

        val avgDailySeconds = if (activeDays > 0) totalSeconds / activeDays else 0L
        val peakInsight = buildPeakInsight(hourly)

        return PeriodReadingReport(
            kind = kind,
            title = title,
            subtitle = subtitle,
            totalSeconds = totalSeconds,
            totalNovelWords = totalWords,
            totalComicPages = totalPages,
            activeDays = activeDays,
            totalSpanDays = totalSpanDays,
            streakDays = streak,
            avgDailySeconds = avgDailySeconds,
            trendBars = trendBars,
            hourlySeconds = hourly,
            peakInsight = peakInsight,
            topBooks = topBooks,
            canStepForward = kind != StatsPeriodKind.All && safeOffset < 0,
        )
    }

    internal fun buildPeakInsight(hourly: LongArray): PeakReadingInsight {
        var bestHour = -1
        var bestSec = 0L
        for (h in 0 until 24) {
            if (hourly[h] > bestSec) {
                bestSec = hourly[h]
                bestHour = h
            }
        }
        if (bestHour < 0 || bestSec <= 0L) {
            return PeakReadingInsight(
                peakHour = -1,
                windowLabel = "暂无时段记录",
                personaTitle = "静待开卷",
                personaSubtitle = "多读几章小说或漫画，就能绘出你的专属高峰时段",
                peakSeconds = 0L,
            )
        }
        val endHour = (bestHour + 1) % 24
        val windowLabel = String.format(Locale.US, "%02d:00 - %02d:00", bestHour, endHour)
        val (title, desc) = when (bestHour) {
            in 0..4 -> "深夜巡航者" to "万物沉睡时，文字和画面最能陪你入戏"
            in 5..7 -> "晨光早读派" to "趁清晨思绪最清澈，先翻开今日第一卷"
            in 8..11 -> "上午专注派" to "上午精力充沛，是你最稳健的阅读黄金期"
            in 12..14 -> "午间漫游者" to "午休片刻钻进故事里，是最解压的充电方式"
            in 15..17 -> "午后沉浸派" to "斜阳正好，最适合慢悠悠啃完几章长篇"
            in 18..20 -> "晚风归卷派" to "结束一天忙碌后，用阅读给情绪慢慢降温"
            else -> "夜读守护者" to "临睡前的一段好故事，是你每天的固定仪式感"
        }
        return PeakReadingInsight(
            peakHour = bestHour,
            windowLabel = windowLabel,
            personaTitle = title,
            personaSubtitle = desc,
            peakSeconds = bestSec,
        )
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

        val maxScore = max(scores.maxOrNull() ?: 0.0, 60.0)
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

    /** 完整友好时长文本，如 "2小时15分" / "42分钟" / "不到1分钟"。 */
    fun formatDetailedDuration(seconds: Long): String {
        if (seconds <= 0L) return "0分钟"
        if (seconds < 60L) return "${seconds}秒"
        val hours = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        return when {
            hours > 0L && mins > 0L -> "${hours}小时${mins}分"
            hours > 0L -> "${hours}小时"
            else -> "${mins}分钟"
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
