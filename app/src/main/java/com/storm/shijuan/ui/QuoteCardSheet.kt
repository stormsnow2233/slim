package com.storm.shijuan.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class QuoteCardTheme(
    val id: String,
    val name: String,
    val bgStart: Int,
    val bgEnd: Int,
    val cardColor: Int,
    val cardBorder: Int,
    val textColor: Int,
    val metaColor: Int,
    val accentColor: Int,
    val isDark: Boolean,
)

enum class QuoteFontStyle(val id: String, val label: String) {
    SERIF("serif", "衬线书卷"),
    ITALIC_SERIF("italic", "斜体诗韵"),
    SANS("sans", "现代无衬线"),
    MONO("mono", "复古等宽"),
}

enum class QuoteFontSize(val label: String, val px: Float) {
    SMALL("小", 42f),
    MEDIUM("中", 50f),
    LARGE("大", 60f),
}

val QuoteCardThemes = listOf(
    QuoteCardTheme(
        id = "paper",
        name = "宣纸暖玉",
        bgStart = 0xFFF3EBDD.toInt(),
        bgEnd = 0xFFE9DEC9.toInt(),
        cardColor = 0xFFFAF6EE.toInt(),
        cardBorder = 0x229C4A2F,
        textColor = 0xFF231D16.toInt(),
        metaColor = 0xFF7B6E5E.toInt(),
        accentColor = 0xFF9C4A2F.toInt(),
        isDark = false,
    ),
    QuoteCardTheme(
        id = "prism_mist",
        name = "青岚雾蓝",
        bgStart = 0xFFDCE6FF.toInt(),
        bgEnd = 0xFFEDF2FF.toInt(),
        cardColor = 0xEBFFFFFF.toInt(),
        cardBorder = 0x264F6EF7,
        textColor = 0xFF1A2238.toInt(),
        metaColor = 0xFF5D6A8A.toInt(),
        accentColor = 0xFF4F6EF7.toInt(),
        isDark = false,
    ),
    QuoteCardTheme(
        id = "ink_night",
        name = "松烟墨夜",
        bgStart = 0xFF10131C.toInt(),
        bgEnd = 0xFF1D2434.toInt(),
        cardColor = 0xFF171C28.toInt(),
        cardBorder = 0x33D4AF72,
        textColor = 0xFFECE6D8.toInt(),
        metaColor = 0xFF9EA6BA.toInt(),
        accentColor = 0xFFD4AF72.toInt(),
        isDark = true,
    ),
    QuoteCardTheme(
        id = "sunset",
        name = "落霞绯红",
        bgStart = 0xFFFFD6C4.toInt(),
        bgEnd = 0xFFF6C2D1.toInt(),
        cardColor = 0xF0FFF9F5.toInt(),
        cardBorder = 0x28C85A53,
        textColor = 0xFF331D1E.toInt(),
        metaColor = 0xFF8A5D60.toInt(),
        accentColor = 0xFFC85A53.toInt(),
        isDark = false,
    ),
    QuoteCardTheme(
        id = "bamboo",
        name = "竹影青瓷",
        bgStart = 0xFFD5E6DA.toInt(),
        bgEnd = 0xFFEAF3EC.toInt(),
        cardColor = 0xF2F7FBF8.toInt(),
        cardBorder = 0x283F6E54,
        textColor = 0xFF1B2D23.toInt(),
        metaColor = 0xFF5A7565.toInt(),
        accentColor = 0xFF3F6E54.toInt(),
        isDark = false,
    ),
    QuoteCardTheme(
        id = "minimal",
        name = "极简白卡",
        bgStart = 0xFFECEEF2.toInt(),
        bgEnd = 0xFFF5F6F8.toInt(),
        cardColor = 0xFFFFFFFF.toInt(),
        cardBorder = 0x1A000000,
        textColor = 0xFF111317.toInt(),
        metaColor = 0xFF6B7280.toInt(),
        accentColor = 0xFF111317.toInt(),
        isDark = false,
    ),
)

object QuoteCardRenderer {

    /** 将章节正文拆分为适合摘录的候选句段（过滤图片标记与过短噪音） */
    fun extractCandidateQuotes(rawContent: String, maxItems: Int = 36): List<String> {
        val cleaned = rawContent
            .replace(Regex("\\[IMG:[^\\]]+]"), "")
            .replace("\r\n", "\n")
        val out = LinkedHashSet<String>()
        for (para in cleaned.split("\n")) {
            val p = para.trim().replace(Regex("[\\u3000\\s]+"), " ")
            if (p.length < 6) continue
            if (p.length <= 72) {
                out.add(p)
            } else {
                // 长段落按句末标点拆成易读短句
                val sentences = p.split(Regex("(?<=[。！？!?…”」])")).map { it.trim() }.filter { it.length >= 6 }
                if (sentences.isEmpty()) {
                    out.add(p.take(90))
                } else {
                    for (s in sentences) {
                        out.add(s)
                        if (out.size >= maxItems) break
                    }
                }
            }
            if (out.size >= maxItems) break
        }
        return out.toList()
    }

    private fun resolveTypeface(style: QuoteFontStyle): Typeface = when (style) {
        QuoteFontStyle.SERIF -> Typeface.SERIF
        QuoteFontStyle.ITALIC_SERIF -> Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        QuoteFontStyle.SANS -> Typeface.SANS_SERIF
        QuoteFontStyle.MONO -> Typeface.MONOSPACE
    }

    /** 渲染 1080px 宽高清书摘卡片 PNG */
    fun renderBitmap(
        quote: String,
        bookName: String,
        author: String,
        chapterName: String,
        theme: QuoteCardTheme,
        fontStyle: QuoteFontStyle,
        fontSize: QuoteFontSize,
        centered: Boolean,
        showSourceMeta: Boolean,
        showSeal: Boolean,
        customBgBitmap: Bitmap? = null,
        annotation: String = "",
    ): Bitmap {
        val width = 1080
        val outerPad = 76f
        val innerPadH = 84f
        val innerPadTop = 104f
        val innerPadBottom = 86f
        val textWidth = (width - (outerPad + innerPadH) * 2).toInt().coerceAtLeast(360)

        val tf = resolveTypeface(fontStyle)
        val displayQuote = quote.trim().ifBlank { "在这里输入或选择你想分享的句子……" }
        val displayAnnotation = annotation.trim()

        val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (customBgBitmap != null) 0xFF1F1C18.toInt() else theme.textColor
            textSize = fontSize.px
            typeface = tf
            letterSpacing = 0.04f
        }
        val alignment = if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
        val quoteLayout = StaticLayout.Builder
            .obtain(displayQuote, 0, displayQuote.length, quotePaint, textWidth)
            .setAlignment(alignment)
            .setLineSpacing(14f, 1.38f)
            .setIncludePad(false)
            .build()

        val annoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (customBgBitmap != null) 0xFF3E372F.toInt() else theme.metaColor
            textSize = (fontSize.px * 0.64f).coerceIn(28f, 36f)
            typeface = Typeface.SANS_SERIF
            letterSpacing = 0.02f
        }
        val annoLayout = if (displayAnnotation.isNotBlank()) {
            val annoWidth = (textWidth - 40).coerceAtLeast(280)
            StaticLayout.Builder
                .obtain(displayAnnotation, 0, displayAnnotation.length, annoPaint, annoWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(10f, 1.32f)
                .setIncludePad(false)
                .build()
        } else {
            null
        }

        val metaTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (customBgBitmap != null) 0xFF2B2620.toInt() else theme.textColor
            textSize = 32f
            typeface = Typeface.create(tf, Typeface.BOLD)
        }
        val metaSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (customBgBitmap != null) 0xFF6B6258.toInt() else theme.metaColor
            textSize = 25f
            typeface = Typeface.SANS_SERIF
        }

        val quoteMarkHeight = 76f
        val annoBlockHeight = if (annoLayout != null) annoLayout.height + 72f else 0f
        val dividerBlock = if (showSourceMeta || showSeal) 74f else 0f
        val metaBlock = if (showSourceMeta) {
            if (author.isNotBlank() || chapterName.isNotBlank()) 92f else 52f
        } else if (showSeal) {
            54f
        } else {
            0f
        }

        val cardHeight = innerPadTop + quoteMarkHeight + quoteLayout.height + annoBlockHeight + dividerBlock + metaBlock + innerPadBottom
        val totalHeight = (cardHeight + outerPad * 2).toInt().coerceIn(820, 4000)
        val actualCardTop = (totalHeight - cardHeight) / 2f
        val actualCardBottom = actualCardTop + cardHeight

        val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 1. 背景层：自定义相册图或主题渐变 + 柔光圆晕
        if (customBgBitmap != null) {
            drawCenterCrop(canvas, customBgBitmap, width, totalHeight)
            val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x38000000
            }
            canvas.drawRect(0f, 0f, width.toFloat(), totalHeight.toFloat(), scrim)
        } else {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, width.toFloat(), totalHeight.toFloat(),
                    theme.bgStart, theme.bgEnd, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), totalHeight.toFloat(), bgPaint)

            // 细腻环境光斑装饰
            val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = (theme.accentColor and 0x00FFFFFF) or (if (theme.isDark) 0x16000000 else 0x12000000)
            }
            canvas.drawCircle(width * 0.88f, totalHeight * 0.14f, 260f, orbPaint)
            canvas.drawCircle(width * 0.12f, totalHeight * 0.86f, 220f, orbPaint)
        }

        // 2. 悬浮卡片底板 + 柔和阴影 + 精致描边
        val cardRect = RectF(outerPad, actualCardTop, width - outerPad, actualCardBottom)
        val corner = 44f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (customBgBitmap != null) 0xF0FAF7F2.toInt() else theme.cardColor
            setShadowLayer(
                36f, 0f, 16f,
                if (theme.isDark && customBgBitmap == null) 0x66000000 else 0x22000000,
            )
        }
        canvas.drawRoundRect(cardRect, corner, corner, shadowPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = if (customBgBitmap != null) 0x55FFFFFF else theme.cardBorder
        }
        canvas.drawRoundRect(cardRect, corner, corner, borderPaint)

        // 3. 装饰性大引号
        val accent = if (customBgBitmap != null) 0xFF9C4A2F.toInt() else theme.accentColor
        val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (accent and 0x00FFFFFF) or 0x55000000
            textSize = 116f
            typeface = Typeface.SERIF
        }
        val markX = if (centered) width / 2f - markPaint.measureText("“") / 2f else outerPad + innerPadH - 12f
        val markY = actualCardTop + innerPadTop + 56f
        canvas.drawText("“", markX, markY, markPaint)

        // 4. 正文排版
        val textTop = actualCardTop + innerPadTop + quoteMarkHeight
        canvas.save()
        canvas.translate(outerPad + innerPadH, textTop)
        quoteLayout.draw(canvas)
        canvas.restore()

        // 4.5 可选个人批注区块
        if (annoLayout != null) {
            val annoBoxTop = textTop + quoteLayout.height + 34f
            val annoLeft = outerPad + innerPadH
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = (accent and 0x00FFFFFF) or 0xAA000000.toInt()
            }
            val barRect = RectF(annoLeft, annoBoxTop + 4f, annoLeft + 8f, annoBoxTop + annoLayout.height + 24f)
            canvas.drawRoundRect(barRect, 4f, 4f, barPaint)

            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accent
                textSize = 22f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.drawText("批注", annoLeft + 28f, annoBoxTop + 20f, labelPaint)
            canvas.save()
            canvas.translate(annoLeft + 28f, annoBoxTop + 34f)
            annoLayout.draw(canvas)
            canvas.restore()
        }

        // 5. 底部分割线 + 出处 + 拾卷印章
        if (showSourceMeta || showSeal) {
            val lineY = textTop + quoteLayout.height + annoBlockHeight + 46f
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = (accent and 0x00FFFFFF) or 0x33000000
                strokeWidth = 2.5f
            }
            if (centered) {
                canvas.drawLine(width / 2f - 48f, lineY, width / 2f + 48f, lineY, linePaint)
            } else {
                canvas.drawLine(outerPad + innerPadH, lineY, outerPad + innerPadH + 84f, lineY, linePaint)
            }

            val metaY = lineY + 52f
            val leftX = outerPad + innerPadH
            val rightX = width - outerPad - innerPadH

            if (showSourceMeta) {
                val titleText = "《${bookName.ifBlank { "拾卷书摘" }}》"
                val subParts = listOfNotNull(
                    author.takeIf { it.isNotBlank() },
                    chapterName.takeIf { it.isNotBlank() }?.take(22),
                ).joinToString(" · ")

                if (centered && !showSeal) {
                    metaTitlePaint.textAlign = Paint.Align.CENTER
                    metaSubPaint.textAlign = Paint.Align.CENTER
                    canvas.drawText(titleText, width / 2f, metaY, metaTitlePaint)
                    if (subParts.isNotBlank()) {
                        canvas.drawText(subParts, width / 2f, metaY + 42f, metaSubPaint)
                    }
                } else {
                    val maxMetaW = (rightX - leftX - if (showSeal) 140f else 0f).coerceAtLeast(240f)
                    val clippedTitle = ellipsizeText(titleText, metaTitlePaint, maxMetaW)
                    canvas.drawText(clippedTitle, leftX, metaY, metaTitlePaint)
                    if (subParts.isNotBlank()) {
                        val clippedSub = ellipsizeText(subParts, metaSubPaint, maxMetaW)
                        canvas.drawText(clippedSub, leftX, metaY + 42f, metaSubPaint)
                    }
                }
            }

            if (showSeal) {
                val sealW = 104f
                val sealH = 44f
                val sealLeft = if (centered && !showSourceMeta) width / 2f - sealW / 2f else rightX - sealW
                val sealTop = metaY - 26f
                val sealRect = RectF(sealLeft, sealTop, sealLeft + sealW, sealTop + sealH)
                val sealBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2.6f
                    color = accent
                }
                canvas.drawRoundRect(sealRect, 10f, 10f, sealBgPaint)
                val sealTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    textSize = 23f
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    letterSpacing = 0.14f
                }
                val fm = sealTextPaint.fontMetrics
                val cy = sealRect.centerY() - (fm.ascent + fm.descent) / 2f
                canvas.drawText("拾卷", sealRect.centerX(), cy, sealTextPaint)
            }
        }

        return bitmap
    }

    private fun drawCenterCrop(canvas: Canvas, src: Bitmap, dstW: Int, dstH: Int) {
        val srcRatio = src.width.toFloat() / src.height.coerceAtLeast(1)
        val dstRatio = dstW.toFloat() / dstH.coerceAtLeast(1)
        val srcRect = if (srcRatio > dstRatio) {
            val newW = (src.height * dstRatio).toInt()
            val left = ((src.width - newW) / 2).coerceAtLeast(0)
            Rect(left, 0, (left + newW).coerceAtMost(src.width), src.height)
        } else {
            val newH = (src.width / dstRatio).toInt()
            val top = ((src.height - newH) / 2).coerceAtLeast(0)
            Rect(0, top, src.width, (top + newH).coerceAtMost(src.height))
        }
        canvas.drawBitmap(src, srcRect, Rect(0, 0, dstW, dstH), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    private fun ellipsizeText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }

    /** 保存高清书摘卡片到系统相册 Pictures/Shijuan */
    fun saveToGallery(ctx: Context, bitmap: Bitmap): Result<String> = runCatching {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Shijuan_Quote_$stamp.png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Shijuan")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建相册图片条目")
            resolver.openOutputStream(uri)?.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 编码失败" }
            } ?: error("无法写入相册输出流")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Pictures/Shijuan/$fileName"
        } else {
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: ctx.filesDir, "Shijuan")
            dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 编码失败" }
            }
            outFile.absolutePath
        }
    }

    /** 写入缓存目录并通过系统分享面板发出 */
    fun shareBitmap(ctx: Context, bitmap: Bitmap): Result<Unit> = runCatching {
        val dir = File(ctx.cacheDir, "quote_cards").apply { mkdirs() }
        // 清理旧缓存，仅保留最新几张
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val file = File(dir, "shijuan_quote_$stamp.png")
        FileOutputStream(file).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 编码失败" }
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享书摘卡片").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(chooser)
    }
}

@Composable
fun QuoteCardSheet(
    chapterContent: String,
    bookName: String,
    author: String,
    chapterName: String,
    initialQuote: String? = null,
    initialAnnotation: String? = null,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current

    val fallbackQuote = remember(chapterContent, initialQuote) {
        initialQuote?.trim()?.ifBlank { null }
            ?: QuoteCardRenderer.extractCandidateQuotes(chapterContent, maxItems = 1).firstOrNull().orEmpty()
    }
    var quoteText by remember(fallbackQuote) { mutableStateOf(fallbackQuote) }
    var annotationText by remember(initialAnnotation) { mutableStateOf(initialAnnotation?.trim().orEmpty()) }
    var includeAnnotation by remember(initialAnnotation) { mutableStateOf(!initialAnnotation.isNullOrBlank()) }
    var selectedTheme by remember { mutableStateOf(QuoteCardThemes.first()) }
    var fontStyle by remember { mutableStateOf(QuoteFontStyle.SERIF) }
    var fontSize by remember { mutableStateOf(QuoteFontSize.MEDIUM) }
    var centered by remember { mutableStateOf(false) }
    var showMeta by remember { mutableStateOf(true) }
    var showSeal by remember { mutableStateOf(true) }
    var customBgBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var exporting by remember { mutableStateOf(false) }

    val effectiveAnnotation = if (includeAnnotation) annotationText.trim() else ""

    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val decoded = runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    while (maxDim / sample > 1600) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (decoded != null) {
                        customBgBitmap = decoded
                    } else {
                        Toast.makeText(ctx, "图片读取失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // 实时后台渲染预览图（与导出 PNG 像素级一致）
    LaunchedEffect(quoteText, effectiveAnnotation, selectedTheme, fontStyle, fontSize, centered, showMeta, showSeal, customBgBitmap) {
        val bmp = withContext(Dispatchers.Default) {
            QuoteCardRenderer.renderBitmap(
                quote = quoteText,
                bookName = bookName,
                author = author,
                chapterName = chapterName,
                theme = selectedTheme,
                fontStyle = fontStyle,
                fontSize = fontSize,
                centered = centered,
                showSourceMeta = showMeta,
                showSeal = showSeal,
                customBgBitmap = customBgBitmap,
                annotation = effectiveAnnotation,
            )
        }
        previewBitmap = bmp.asImageBitmap()
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        contentScroll = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (isPrism) 1f else 0.92f),
        ) {
            // 顶部标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("书摘卡片", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "关闭")
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(
                        rememberScrollState(),
                        enabled = LocalFlClashSheetScrollEnabled.current,
                    )
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 1. 实时高清卡片预览
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 210.dp, max = 340.dp)
                        .clip(if (isPrism) prismShape(20.dp) else RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
                    contentAlignment = Alignment.Center,
                ) {
                    val img = previewBitmap
                    if (img != null) {
                        Image(
                            bitmap = img,
                            contentDescription = "书摘预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp)
                                .clip(RoundedCornerShape(14.dp)),
                        )
                    } else {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }

                // 2. 自由编辑文案
                OutlinedTextField(
                    value = quoteText,
                    onValueChange = { quoteText = it },
                    label = { Text("书摘正文（可自由修改）", fontSize = 12.sp) },
                    minLines = 2,
                    maxLines = 4,
                    shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                // 2.5 附带我的批注
                if (includeAnnotation) {
                    OutlinedTextField(
                        value = annotationText,
                        onValueChange = { annotationText = it },
                        label = { Text("附带批注（显示在书摘下方）", fontSize = 12.sp) },
                        minLines = 2,
                        maxLines = 4,
                        shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 4. 背景风格 + 自定义相册背景
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "卡片背景",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        QuoteCardThemes.forEach { t ->
                            val isSelected = customBgBitmap == null && selectedTheme.id == t.id
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable {
                                    customBgBitmap = null
                                    selectedTheme = t
                                },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp))
                                        .background(Brush.linearGradient(listOf(Color(t.bgStart), Color(t.bgEnd))))
                                        .border(
                                            width = if (isSelected) 2.2.dp else 1.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                            shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = Color(t.accentColor),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    t.name,
                                    fontSize = 11.sp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }

                        // 相册自定义背景按钮
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable { bgPicker.launch(arrayOf("image/*")) },
                        ) {
                            val isCustom = customBgBitmap != null
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(
                                        width = if (isCustom) 2.2.dp else 1.dp,
                                        color = if (isCustom) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant,
                                        shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.Image,
                                    contentDescription = "相册选图",
                                    tint = if (isCustom) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (isCustom) "已选图" else "相册图",
                                fontSize = 11.sp,
                                color = if (isCustom) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (isCustom) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }

                // 5. 字体风格
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "字体风格",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MiuixSegmentedPicker(
                        items = QuoteFontStyle.entries.map { it to it.label },
                        selectedItem = fontStyle,
                        onSelect = { fontStyle = it },
                    )
                }

                // 6. 字号 + 对齐 + 落款开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        MiuixSegmentedPicker(
                            items = QuoteFontSize.entries.map { it to "字号${it.label}" },
                            selectedItem = fontSize,
                            onSelect = { fontSize = it },
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { centered = !centered },
                        shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                    ) {
                        Icon(
                            if (centered) Icons.Rounded.FormatAlignCenter else Icons.AutoMirrored.Rounded.FormatAlignLeft,
                            contentDescription = if (centered) "居中对齐" else "左对齐",
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilterChip(
                        selected = includeAnnotation,
                        onClick = { includeAnnotation = !includeAnnotation },
                        label = { Text("附带批注", fontSize = 12.sp) },
                        shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                    )
                    FilterChip(
                        selected = showMeta,
                        onClick = { showMeta = !showMeta },
                        label = { Text("显示书名出处", fontSize = 12.sp) },
                        shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                    )
                    FilterChip(
                        selected = showSeal,
                        onClick = { showSeal = !showSeal },
                        label = { Text("「拾卷」印章", fontSize = 12.sp) },
                        shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                    )
                }

                Spacer(Modifier.height(4.dp))
            }

            // 底部保存 & 分享操作栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (exporting) return@OutlinedButton
                        exporting = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                val bmp = QuoteCardRenderer.renderBitmap(
                                    quote = quoteText,
                                    bookName = bookName,
                                    author = author,
                                    chapterName = chapterName,
                                    theme = selectedTheme,
                                    fontStyle = fontStyle,
                                    fontSize = fontSize,
                                    centered = centered,
                                    showSourceMeta = showMeta,
                                    showSeal = showSeal,
                                    customBgBitmap = customBgBitmap,
                                    annotation = effectiveAnnotation,
                                )
                                QuoteCardRenderer.saveToGallery(ctx, bmp)
                            }
                            exporting = false
                            res.onSuccess {
                                Toast.makeText(ctx, "书摘卡片已保存到相册", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(ctx, "保存失败：${it.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = !exporting && quoteText.isNotBlank(),
                    shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("保存相册")
                }
                Button(
                    onClick = {
                        if (exporting) return@Button
                        exporting = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                val bmp = QuoteCardRenderer.renderBitmap(
                                    quote = quoteText,
                                    bookName = bookName,
                                    author = author,
                                    chapterName = chapterName,
                                    theme = selectedTheme,
                                    fontStyle = fontStyle,
                                    fontSize = fontSize,
                                    centered = centered,
                                    showSourceMeta = showMeta,
                                    showSeal = showSeal,
                                    customBgBitmap = customBgBitmap,
                                    annotation = effectiveAnnotation,
                                )
                                QuoteCardRenderer.shareBitmap(ctx, bmp)
                            }
                            exporting = false
                            res.onFailure {
                                Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = !exporting && quoteText.isNotBlank(),
                    shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("分享图片")
                }
            }
        }
    }
}
