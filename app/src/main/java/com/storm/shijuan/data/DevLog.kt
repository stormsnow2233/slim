package com.storm.shijuan.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * 开发者模式完整日志记录器：
 * - 内存环形缓存最近 400 条详细日志（供 App 内实时查看与一键复制）
 * - 同时写入应用私有目录 files/logs/shijuan_dev.log（超过 512KB 自动轮转）与 Logcat
 */
object DevLog {
    private const val MAX_ENTRIES = 400
    private const val MAX_FILE_BYTES = 512 * 1024L

    @Volatile var enabled: Boolean = false
    var revision by mutableIntStateOf(0)
        private set

    private val buffer = ConcurrentLinkedDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    @Volatile private var logFile: File? = null
    private val fileLock = Any()

    fun init(context: Context, isEnabled: Boolean) {
        enabled = isEnabled
        runCatching {
            val dir = File(context.applicationContext.filesDir, "logs").apply { mkdirs() }
            logFile = File(dir, "shijuan_dev.log")
        }
    }

    fun d(tag: String, msg: String) {
        if (!enabled) return
        append("D", tag, msg)
    }

    fun e(tag: String, msg: String, err: Throwable? = null) {
        if (!enabled) return
        val full = if (err != null) "$msg | ${err.javaClass.simpleName}: ${err.message}" else msg
        append("E", tag, full)
    }

    private fun append(level: String, tag: String, msg: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val line = "$ts [$level/$tag] $msg"
        runCatching {
            if (level == "E") Log.e("ShijuanDev", line) else Log.d("ShijuanDev", line)
        }
        buffer.addLast(line)
        while (buffer.size > MAX_ENTRIES) {
            buffer.pollFirst()
        }
        revision++
        val f = logFile ?: return
        synchronized(fileLock) {
            runCatching {
                if (f.exists() && f.length() > MAX_FILE_BYTES) {
                    val old = File(f.parentFile, "shijuan_dev.prev.log")
                    if (old.exists()) old.delete()
                    f.renameTo(old)
                }
                f.appendText(line + "\n")
            }
        }
    }

    fun entries(): List<String> = buffer.toList()

    fun dumpText(): String = buffer.joinToString("\n")

    fun logFilePath(): String = logFile?.absolutePath ?: ""

    fun clear() {
        buffer.clear()
        revision++
        val f = logFile ?: return
        synchronized(fileLock) {
            runCatching { if (f.exists()) f.writeText("") }
        }
    }
}
