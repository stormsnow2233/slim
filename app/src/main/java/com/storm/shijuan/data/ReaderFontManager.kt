package com.storm.shijuan.data

import android.content.Context
import android.database.Cursor
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.res.ResourcesCompat
import com.storm.shijuan.R
import com.storm.shijuan.ui.AppThemeStyle
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** 阅读器可选字体条目（内置预设或用户导入的 .ttf / .otf / .ttc 字体文件）。 */
data class ReaderFontOption(
    val id: String, // "" | "builtin:serif" | "builtin:sans" | "builtin:mono" | "file:<filename>"
    val displayName: String,
    val isCustom: Boolean = false,
)

/**
 * 阅读器自定义字体管理器：
 * - 内置 4 套免体积开销的预设（默认 / 宋体 / 黑体 / 等宽）
 * - 支持从本地存储导入 .ttf / .otf / .ttc 字体到应用私有目录 `filesDir/fonts/`
 * - 校验字体文件头与实际 Typeface 加载，避免损坏文件导致闪退
 * - 内存缓存已加载的 Typeface / FontFamily，翻页与重排零磁盘 IO
 */
object ReaderFontManager {

    const val FONT_DEFAULT = ""
    const val FONT_SERIF = "builtin:serif"
    const val FONT_SANS = "builtin:sans"
    const val FONT_MONO = "builtin:mono"
    const val FILE_PREFIX = "file:"

    private const val MAX_FONT_BYTES = 50L * 1024L * 1024L // 50 MB
    private val ALLOWED_EXTS = setOf("ttf", "otf", "ttc")

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val boldTypefaceCache = ConcurrentHashMap<String, Typeface>()
    private val composeFontCache = ConcurrentHashMap<String, FontFamily>()

    val builtinOptions: List<ReaderFontOption> = listOf(
        ReaderFontOption(FONT_DEFAULT, "默认", isCustom = false),
        ReaderFontOption(FONT_SERIF, "宋体", isCustom = false),
        ReaderFontOption(FONT_SANS, "黑体", isCustom = false),
        ReaderFontOption(FONT_MONO, "等宽", isCustom = false),
    )

    fun fontsDir(context: Context): File =
        File(context.applicationContext.filesDir, "fonts").apply { mkdirs() }

    /** 列出所有可用字体（内置预设 + 已导入自定义字体）。 */
    fun listOptions(context: Context): List<ReaderFontOption> {
        val dir = fontsDir(context)
        val custom = dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.length() > 16L && hasAllowedExtension(it.name) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                ReaderFontOption(
                    id = FILE_PREFIX + file.name,
                    displayName = cleanDisplayName(file.name),
                    isCustom = true,
                )
            }
            ?.toList()
            .orEmpty()
        return builtinOptions + custom
    }

    /** 校验字体文件魔数头（TrueType / OpenType / TTC）。 */
    internal fun isValidFontHeader(header: ByteArray): Boolean {
        if (header.size < 4) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        // 0x00010000: standard TrueType
        if (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true
        // 'OTTO': OpenType CFF
        if (b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code) return true
        // 'ttcf': TrueType Collection
        if (b0 == 't'.code && b1 == 't'.code && b2 == 'c'.code && b3 == 'f'.code) return true
        // 'true': Apple TrueType
        if (b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code) return true
        return false
    }

    internal fun hasAllowedExtension(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in ALLOWED_EXTS
    }

    internal fun sanitizeFileName(rawName: String): String {
        val trimmed = rawName.trim()
        val ext = trimmed.substringAfterLast('.', "").lowercase().let { if (it in ALLOWED_EXTS) it else "ttf" }
        val base = trimmed.substringBeforeLast('.', trimmed)
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .trim('_', ' ', '.')
            .take(36)
            .ifBlank { "custom_font_${System.currentTimeMillis() % 100000}" }
        return "$base.$ext"
    }

    internal fun cleanDisplayName(fileName: String): String =
        fileName.substringBeforeLast('.', fileName).take(14).ifBlank { "自定义字体" }

    /** 从系统文件选择器导入字体文件，成功返回对应的 fontId，失败抛出可读异常。 */
    fun importFont(context: Context, uri: Uri): ReaderFontOption {
        val appCtx = context.applicationContext
        val rawName = queryDisplayName(appCtx, uri) ?: "custom_font.ttf"
        val fileName = sanitizeFileName(rawName)
        val dir = fontsDir(appCtx)
        val tmpFile = File(dir, ".tmp_${System.currentTimeMillis()}_$fileName")

        try {
            val header = ByteArray(4)
            var headerRead = 0
            var totalBytes = 0L

            appCtx.contentResolver.openInputStream(uri)?.use { input ->
                tmpFile.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (headerRead < 4) {
                            val need = (4 - headerRead).coerceAtMost(n)
                            System.arraycopy(buf, 0, header, headerRead, need)
                            headerRead += need
                        }
                        totalBytes += n
                        if (totalBytes > MAX_FONT_BYTES) {
                            throw IllegalArgumentException("字体文件超过 50 MB 上限")
                        }
                        out.write(buf, 0, n)
                    }
                }
            } ?: throw IllegalArgumentException("无法读取所选文件")

            if (headerRead < 4 || !isValidFontHeader(header)) {
                throw IllegalArgumentException("不是有效的 TTF / OTF / TTC 字体文件")
            }

            // 实际加载验证，防止损坏字体导致崩溃
            val loaded = runCatching { Typeface.createFromFile(tmpFile) }.getOrNull()
                ?: throw IllegalArgumentException("系统无法解析该字体文件")

            val finalFile = File(dir, fileName)
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }

            val id = FILE_PREFIX + finalFile.name
            typefaceCache[id] = loaded
            boldTypefaceCache[id] = runCatching { Typeface.create(loaded, Typeface.BOLD) }.getOrDefault(loaded)
            composeFontCache[id] = FontFamily(loaded)

            return ReaderFontOption(
                id = id,
                displayName = cleanDisplayName(finalFile.name),
                isCustom = true,
            )
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    /** 删除用户导入的自定义字体文件。 */
    fun deleteCustomFont(context: Context, fontId: String): Boolean {
        if (!fontId.startsWith(FILE_PREFIX)) return false
        val name = fontId.removePrefix(FILE_PREFIX)
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
        val file = File(fontsDir(context), name)
        typefaceCache.remove(fontId)
        boldTypefaceCache.remove(fontId)
        composeFontCache.remove(fontId)
        return !file.exists() || file.delete()
    }

    /** 解析原生 Canvas / Paint 使用的 Android Typeface（供分页与仿真翻页使用）。 */
    fun resolveTypeface(
        context: Context,
        fontId: String,
        themeStyle: AppThemeStyle,
        bold: Boolean = false,
    ): Typeface {
        return when {
            fontId == FONT_SERIF -> if (bold) Typeface.create(Typeface.SERIF, Typeface.BOLD) else Typeface.SERIF
            fontId == FONT_SANS -> if (bold) Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) else Typeface.SANS_SERIF
            fontId == FONT_MONO -> if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
            fontId.startsWith(FILE_PREFIX) -> {
                val base = loadCustomTypeface(context, fontId)
                if (base != null) {
                    if (bold) {
                        boldTypefaceCache.getOrPut(fontId) {
                            runCatching { Typeface.create(base, Typeface.BOLD) }.getOrDefault(base)
                        }
                    } else {
                        base
                    }
                } else {
                    resolveDefaultThemeTypeface(context, themeStyle, bold)
                }
            }
            else -> resolveDefaultThemeTypeface(context, themeStyle, bold)
        }
    }

    /** 解析 Compose Text 使用的 FontFamily（供滚动模式与字体预览标签使用）；默认返回 null 跟随主题。 */
    fun resolveComposeFontFamily(context: Context, fontId: String): FontFamily? {
        return when {
            fontId == FONT_SERIF -> FontFamily.Serif
            fontId == FONT_SANS -> FontFamily.SansSerif
            fontId == FONT_MONO -> FontFamily.Monospace
            fontId.startsWith(FILE_PREFIX) -> {
                composeFontCache[fontId]?.let { return it }
                val tf = loadCustomTypeface(context, fontId) ?: return null
                FontFamily(tf).also { composeFontCache[fontId] = it }
            }
            else -> null
        }
    }

    private fun loadCustomTypeface(context: Context, fontId: String): Typeface? {
        typefaceCache[fontId]?.let { return it }
        val name = fontId.removePrefix(FILE_PREFIX)
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
        val file = File(fontsDir(context), name)
        if (!file.isFile) return null
        val loaded = runCatching { Typeface.createFromFile(file) }.getOrNull() ?: return null
        typefaceCache[fontId] = loaded
        return loaded
    }

    private fun resolveDefaultThemeTypeface(
        context: Context,
        themeStyle: AppThemeStyle,
        bold: Boolean,
    ): Typeface {
        return when (themeStyle) {
            AppThemeStyle.MiuiX -> runCatching {
                Typeface.create("misans", if (bold) Typeface.BOLD else Typeface.NORMAL)
            }.recoverCatching {
                ResourcesCompat.getFont(context, R.font.misans_latin)
            }.getOrNull() ?: if (bold) Typeface.DEFAULT_BOLD else Typeface.SANS_SERIF

            AppThemeStyle.Prism -> runCatching {
                ResourcesCompat.getFont(context, if (bold) R.font.google_sans_bold else R.font.google_sans_regular)
            }.recoverCatching {
                Typeface.create(if (bold) "google-sans-bold" else "google-sans", if (bold) Typeface.BOLD else Typeface.NORMAL)
            }.getOrNull() ?: if (bold) Typeface.DEFAULT_BOLD else Typeface.SANS_SERIF
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                uri.lastPathSegment
            }
        } catch (_: Throwable) {
            uri.lastPathSegment
        } finally {
            runCatching { cursor?.close() }
        }
    }
}
