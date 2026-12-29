package com.storm.shijuan.data.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.storm.shijuan.data.storage.ReadingStatsStore
import com.storm.shijuan.data.storage.Store
import java.util.Calendar
import java.util.TimeZone

/** 2026 年度阅读简报（供 2027 新年祝福弹窗与纪念贺卡展示）。 */
data class Summary2026(
    val booksCount: Int = 0,
    val totalMinutes: Int = 0,
) {
    val hasReadingData: Boolean
        get() = booksCount > 0 || totalMinutes > 0

    val totalHours: Double
        get() = totalMinutes / 60.0
}

/**
 * 2027 新年庆典核心规则：
 * - 2027-01-01 00:00:00 起触发一次性新年祝福弹窗
 * - 2027-01-01 ~ 2027-01-03 节日窗口内，启动页副标题与 SLIM酱 书架台词切换为新年限定祝福，1 月 4 日自动还原
 * - 2027-01-01 前安装或存在阅读/书架/统计记录的老用户，永久解锁「欢度 2027！」全局背景
 */
object NewYear2027Manager {

    private const val DATE_2026_START = "2026-01-01"
    private const val DATE_2027_START = "2027-01-01"

    /** 本地时区 2027-01-01 00:00:00.000 的时间戳。 */
    fun newYear2027StartMs(timeZone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, 2027)
            set(Calendar.MONTH, Calendar.JANUARY)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /** 本地时区 2027-01-04 00:00:00.000 的时间戳（1 月 1 日至 1 月 3 日三天节日窗口结束边界）。 */
    fun newYear2027HolidayEndMs(timeZone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, 2027)
            set(Calendar.MONTH, Calendar.JANUARY)
            set(Calendar.DAY_OF_MONTH, 4)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /** 本地时区 2026-01-01 00:00:00.000 的时间戳。 */
    fun year2026StartMs(timeZone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.JANUARY)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /** 纯函数：判断是否满足 2027 前老用户资格。 */
    fun isVeteranInstall(
        firstInstallTimeMs: Long,
        hasPre2027Activity: Boolean,
        cutoffMs: Long = newYear2027StartMs(),
    ): Boolean = (firstInstallTimeMs in 1L until cutoffMs) || hasPre2027Activity

    /** 纯函数：判断当前时刻是否应弹出一次性 2027 新年祝福弹窗。 */
    fun shouldShowGreeting(
        nowMs: Long,
        alreadyShown: Boolean,
        startMs: Long = newYear2027StartMs(),
    ): Boolean = !alreadyShown && nowMs >= startMs

    /** 纯函数：判断当前时刻是否处于 2027-01-01 ~ 2027-01-03 节日限定窗口内。 */
    fun isHolidayWindow(
        nowMs: Long = System.currentTimeMillis(),
        startMs: Long = newYear2027StartMs(),
        endMs: Long = newYear2027HolidayEndMs(),
    ): Boolean = nowMs in startMs until endMs

    /** 判断本机用户是否为 2027 前老用户（安装时间早于 2027-01-01，或存在 2027 前书架/阅读/统计记录）。 */
    fun isVeteranUser(
        context: Context,
        store: Store,
        cutoffMs: Long = newYear2027StartMs(),
    ): Boolean {
        val firstInstallMs = runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L)).firstInstallTime
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0).firstInstallTime
            }
        }.getOrDefault(0L)

        if (firstInstallMs in 1L until cutoffMs) return true

        val hasPre2027Activity = runCatching {
            val shelfPre = store.shelf().any {
                (it.addedAt in 1L until cutoffMs) || (it.lastReadAt in 1L until cutoffMs)
            }
            if (shelfPre) return@runCatching true

            val novelRecPre = store.records().any { it.lastReadAt in 1L until cutoffMs }
            if (novelRecPre) return@runCatching true

            val comicRecPre = store.comicRecords().any { it.lastReadAt in 1L until cutoffMs }
            if (comicRecPre) return@runCatching true

            val finishedPre = store.finishedBooks().any {
                (it.finishedAtMs in 1L until cutoffMs) ||
                    (it.finishedDate.isNotBlank() && it.finishedDate < DATE_2027_START)
            }
            if (finishedPre) return@runCatching true

            val statsPre = ReadingStatsStore.loadAll(context).any { (dateKey, stat) ->
                dateKey < DATE_2027_START && stat.hasActivity
            }
            statsPre
        }.getOrDefault(false)

        return isVeteranInstall(firstInstallMs, hasPre2027Activity, cutoffMs)
    }

    /** 判断是否应展示 2027 新年祝福弹窗。 */
    fun shouldShowGreetingDialog(
        store: Store,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = shouldShowGreeting(nowMs = nowMs, alreadyShown = store.newYear2027GreetingShown())

    /** 汇总 2026 全年阅读时长与阅读书目数。 */
    fun compute2026Summary(store: Store): Summary2026 =
        compute2026Summary(store.context, store)

    /** 汇总 2026 全年阅读时长与阅读书目数（显式传入 Context）。 */
    fun compute2026Summary(context: Context, store: Store): Summary2026 {
        val start2026 = year2026StartMs()
        val end2026 = newYear2027StartMs()

        val allStats = runCatching { ReadingStatsStore.loadAll(context) }.getOrDefault(emptyMap())
        var totalSeconds = 0L
        val bookKeys = LinkedHashSet<String>()

        for ((dateKey, stat) in allStats) {
            if (dateKey >= DATE_2026_START && dateKey < DATE_2027_START) {
                totalSeconds += stat.readingSeconds.coerceAtLeast(0L)
                for ((k, entry) in stat.books) {
                    val key = entry.id.trim().ifBlank { entry.title.trim().ifBlank { k } }
                    if (key.isNotBlank()) bookKeys.add(key)
                }
            }
        }

        runCatching {
            store.finishedBooks().forEach { rec ->
                val in2026ByDate = rec.finishedDate >= DATE_2026_START && rec.finishedDate < DATE_2027_START
                val in2026ByMs = rec.finishedAtMs in start2026 until end2026
                if (in2026ByDate || in2026ByMs) {
                    bookKeys.add(rec.url.trim().ifBlank { rec.name.trim() })
                }
            }
        }

        runCatching {
            store.shelf().forEach { item ->
                if ((item.addedAt in start2026 until end2026) || (item.lastReadAt in start2026 until end2026)) {
                    bookKeys.add(item.book.url.trim().ifBlank { item.book.name.trim() })
                }
            }
        }

        runCatching {
            store.records().forEach { rec ->
                if (rec.lastReadAt in start2026 until end2026) {
                    bookKeys.add(rec.book.url.trim().ifBlank { rec.book.name.trim() })
                }
            }
        }

        runCatching {
            store.comicRecords().forEach { rec ->
                if (rec.lastReadAt in start2026 until end2026) {
                    bookKeys.add(rec.comic.url.trim().ifBlank { rec.comic.name.trim() })
                }
            }
        }

        bookKeys.remove("")
        val minutes = when {
            totalSeconds <= 0L -> 0
            totalSeconds < 60L -> 1
            else -> (totalSeconds / 60L).toInt()
        }
        return Summary2026(
            booksCount = bookKeys.size,
            totalMinutes = minutes,
        )
    }
}
