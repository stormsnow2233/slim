package com.storm.shijuan.ui

import android.content.Context
import android.graphics.Canvas
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.storm.shijuan.R
import com.storm.shijuan.data.PAGE_MODE_CURL
import com.storm.shijuan.data.PAGE_MODE_MANGA
import com.storm.shijuan.data.PAGE_MODE_SLIDE
import com.storm.shijuan.data.ReaderPrefs
import kotlinx.coroutines.launch

/**
 * 每一页的内容形态（参考 MewX 文库分页器模型）：
 * - Text: 文本切片（由 PageView 的 StaticLayout 高性能绘制）
 * - Image: 独立插图页（由 Coil 异步加载居中展示，支持点按全屏大图预览）
 */
private fun imageReferer(url: String): String = when {
    url.contains("wenku8", ignoreCase = true) || url.contains("777743", ignoreCase = true) -> "https://www.wenku8.cc/"
    url.contains("sfacg", ignoreCase = true) -> "https://m.sfacg.com/"
    url.contains("esjzone", ignoreCase = true) -> "https://www.esjzone.cc/"
    url.contains("faloo", ignoreCase = true) -> "https://wap.faloo.com/"
    else -> ""
}

sealed class PageSlice {
    data class Text(val content: String, val showTitle: Boolean) : PageSlice()
    data class Image(val url: String) : PageSlice()
}

/** 分页结果：每页对应正文的一段字符区间 [start, end) 或独立插图 */
object TextPaginator {

    fun paginate(
        text: String,
        paint: TextPaint,
        width: Int,
        firstHeight: Int,
        otherHeight: Int,
        spacingMult: Float,
    ): List<Pair<Int, Int>> {
        if (text.isEmpty() || width <= 0) return listOf(0 to 0)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setLineSpacing(0f, spacingMult)
            .setIncludePad(false)
            .build()

        val pages = ArrayList<Pair<Int, Int>>()
        val total = layout.lineCount
        var line = 0
        while (line < total) {
            val limit = if (pages.isEmpty()) firstHeight else otherHeight
            val top = layout.getLineTop(line)
            var end = line
            while (end < total && layout.getLineBottom(end) - top <= limit) end++
            if (end == line) end = line + 1          // 一行都放不下也得放一行，防止死循环
            pages.add(layout.getLineStart(line) to layout.getLineEnd(end - 1))
            line = end
        }
        return pages.ifEmpty { listOf(0 to text.length) }
    }

    /** 段落整理：按行拆段，去掉空行，可选首行缩进（插图标记行不加缩进） */
    fun normalize(text: String, indent: Boolean): String {
        val sb = StringBuilder()
        text.split("\n").forEach { raw ->
            val p = raw.trim()
            if (p.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append('\n')
                if (indent && !p.startsWith("<!--image-->")) sb.append("\u3000\u3000")
                sb.append(p)
            }
        }
        return sb.toString()
    }

    /**
     * 图文混合切页：遇到轻小说插图时生成独立插图页（MewX IMAGE_DEPENDENT 模型），
     * 文字段落按可用高度静态排版切片。
     */
    fun paginateBlocks(
        text: String,
        paint: TextPaint,
        width: Int,
        firstHeight: Int,
        otherHeight: Int,
        spacingMult: Float,
    ): List<PageSlice> {
        if (text.isBlank() || width <= 0) return listOf(PageSlice.Text("", true))
        val imgRegex = Regex("<!--image-->([\\s\\S]*?)<!--image-->")
        val matches = imgRegex.findAll(text).toList()
        if (matches.isEmpty()) {
            val ranges = paginate(text, paint, width, firstHeight, otherHeight, spacingMult)
            return ranges.mapIndexed { i, (from, to) ->
                val slice = text.substring(from.coerceIn(0, text.length), to.coerceIn(from, text.length))
                PageSlice.Text(slice, i == 0)
            }
        }

        val slices = ArrayList<PageSlice>()
        var lastIdx = 0
        var isFirst = true

        for (match in matches) {
            val textBefore = text.substring(lastIdx, match.range.first).trim()
            if (textBefore.isNotEmpty()) {
                val fH = if (isFirst) firstHeight else otherHeight
                val ranges = paginate(textBefore, paint, width, fH, otherHeight, spacingMult)
                for (r in ranges) {
                    val slice = textBefore.substring(r.first.coerceIn(0, textBefore.length), r.second.coerceIn(r.first, textBefore.length))
                    slices.add(PageSlice.Text(slice, isFirst))
                    isFirst = false
                }
            }
            val imgUrl = match.groupValues[1].trim()
            if (imgUrl.isNotEmpty()) {
                slices.add(PageSlice.Image(imgUrl))
                isFirst = false
            }
            lastIdx = match.range.last + 1
        }

        if (lastIdx < text.length) {
            val remaining = text.substring(lastIdx).trim()
            if (remaining.isNotEmpty()) {
                val fH = if (isFirst) firstHeight else otherHeight
                val ranges = paginate(remaining, paint, width, fH, otherHeight, spacingMult)
                for (r in ranges) {
                    val slice = remaining.substring(r.first.coerceIn(0, remaining.length), r.second.coerceIn(r.first, remaining.length))
                    slices.add(PageSlice.Text(slice, isFirst))
                    isFirst = false
                }
            }
        }

        return slices.ifEmpty { listOf(PageSlice.Text("", true)) }
    }
}

/**
 * 单页绘制。
 * 标题和正文各用一份 StaticLayout，排版跟滚动模式一致，
 * 不会被 Compose 与系统排版的行高差劈开。
 */
class PageView(context: Context) : View(context) {

    private var titleLayout: StaticLayout? = null
    private var bodyLayout: StaticLayout? = null
    private var rawBodyText: String = ""
    private var annotatedNotes: List<com.storm.shijuan.data.BookNoteEntry> = emptyList()
    private var isEinkDraw: Boolean = false
    private var titleBlock = 0
    private var lastKey: Any? = null

    /** 同内容不重复排版：翻页滑动时省掉大量无用计算 */
    fun renderIfChanged(
        key: Any,
        title: String,
        titlePaint: TextPaint,
        body: CharSequence,
        bodyPaint: TextPaint,
        width: Int,
        spacingMult: Float,
        titleGapPx: Int,
        rawText: String = body.toString(),
        notes: List<com.storm.shijuan.data.BookNoteEntry> = emptyList(),
        isEink: Boolean = false,
    ) {
        if (key == lastKey) return
        lastKey = key
        render(title, titlePaint, body, bodyPaint, width, spacingMult, titleGapPx, rawText, notes, isEink)
    }

    fun render(
        title: String,
        titlePaint: TextPaint,
        body: CharSequence,
        bodyPaint: TextPaint,
        width: Int,
        spacingMult: Float,
        titleGapPx: Int,
        rawText: String = body.toString(),
        notes: List<com.storm.shijuan.data.BookNoteEntry> = emptyList(),
        isEink: Boolean = false,
    ) {
        rawBodyText = rawText
        annotatedNotes = notes
        isEinkDraw = isEink
        titleLayout = if (title.isBlank()) null else runCatching {
            StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, width)
                .setIncludePad(false)
                .build()
        }.getOrNull()
        titleBlock = (titleLayout?.height ?: 0) + if (titleLayout != null) titleGapPx else 0

        bodyLayout = runCatching {
            StaticLayout.Builder.obtain(body, 0, body.length, bodyPaint, width)
                .setLineSpacing(0f, spacingMult)
                .setIncludePad(false)
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
        }.getOrNull()
        invalidate()
    }

    /** 根据触摸坐标反查命中的正文字符下标（用于长按选句与点按已有划线） */
    fun getCharOffsetAt(x: Float, y: Float): Int {
        val layout = bodyLayout ?: return 0
        if (layout.text.isEmpty()) return 0
        val adjY = (y - paddingTop - titleBlock).toInt().coerceIn(0, (layout.height - 1).coerceAtLeast(0))
        val line = layout.getLineForVertical(adjY)
        val adjX = (x - paddingLeft).coerceAtLeast(0f)
        return layout.getOffsetForHorizontal(line, adjX).coerceIn(0, layout.text.length - 1)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        titleLayout?.draw(canvas)
        canvas.translate(0f, titleBlock.toFloat())
        bodyLayout?.let { layout ->
            layout.draw(canvas)
            if (annotatedNotes.isNotEmpty()) {
                ReaderTextSelection.drawAnnotatedNoteMarksOnCanvas(
                    canvas = canvas,
                    layout = layout,
                    text = rawBodyText,
                    notes = annotatedNotes,
                    isEink = isEinkDraw,
                    density = resources.displayMetrics.density,
                )
            }
        }
        canvas.restore()
    }
}

/**
 * 章内分页阅读区。还有下一章时，多出一页用于接收末页之后的滑动，
 * 这一页不计入正文页数和进度。
 */
@Composable
fun PagedChapter(
    bodyText: String,
    title: String,
    prefs: ReaderPrefs,
    colors: ReaderTheme,
    modifier: Modifier = Modifier,
    initialPage: Int = 0,
    hasNextChapter: Boolean,
    highlights: List<String> = emptyList(),
    chapterNotes: List<com.storm.shijuan.data.BookNoteEntry> = emptyList(),
    activeSelection: ActiveReaderSelection? = null,
    onPagerReady: (ReaderPagerHandle, Int) -> Unit,
    onPageChanged: (Int) -> Unit,
    onNextChapter: () -> Unit,
    onImageClick: (String) -> Unit = {},
    onPagesContent: (List<String>) -> Unit = {},
    onCenterTap: () -> Unit = {},
    onTap: (x: Float, width: Int) -> Unit = { _, _ -> },
    onNoteTap: (com.storm.shijuan.data.BookNoteEntry) -> Unit = {},
    onTextLongPress: (pageIndex: Int, pageText: String, charOffset: Int, anchorYFraction: Float) -> Unit = { _, _, _, _ -> },
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }

        val themeStyle = LocalAppThemeStyle.current
        val globalFontId = LocalGlobalFontId.current
        val effectiveFontId = prefs.fontId.ifBlank { globalFontId }
        val context = LocalContext.current
        val readerTypeface = remember(themeStyle, effectiveFontId) {
            com.storm.shijuan.data.ReaderFontManager.resolveTypeface(context, effectiveFontId, themeStyle, bold = false)
        }
        val titleTypeface = remember(themeStyle, effectiveFontId) {
            com.storm.shijuan.data.ReaderFontManager.resolveTypeface(context, effectiveFontId, themeStyle, bold = true)
        }

        val bodyPaint = remember(density, prefs.fontSize, colors.text, readerTypeface) {
            TextPaint().apply {
                isAntiAlias = true
                textSize = with(density) { prefs.fontSize.dp.toPx() }
                color = colors.text.toArgb()
                typeface = readerTypeface
            }
        }
        val titlePaint = remember(density, prefs.fontSize, colors.text, titleTypeface) {
            TextPaint().apply {
                isAntiAlias = true
                textSize = with(density) { (prefs.fontSize + 3).dp.toPx() }
                color = colors.text.toArgb()
                typeface = titleTypeface
                isFakeBoldText = true
            }
        }
        val gapPx = with(density) { 22.dp.toPx() }.toInt()

        val titleH = remember(title, wPx, prefs.fontSize, titleTypeface, gapPx) {
            if (title.isBlank() || wPx <= 0) 0 else runCatching {
                StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, wPx.toInt())
                    .setIncludePad(false)
                    .build().height + gapPx
            }.getOrDefault(0)
        }

        val pages = remember(bodyText, wPx, hPx, prefs.fontSize, prefs.lineHeight, prefs.indent, titleH, readerTypeface) {
            if (bodyText.isBlank() || wPx <= 0) listOf(PageSlice.Text("", true))
            else TextPaginator.paginateBlocks(
                text = bodyText,
                paint = bodyPaint,
                width = wPx.toInt(),
                firstHeight = (hPx - titleH - with(density) { 4.dp.toPx() }).toInt().coerceAtLeast(60),
                otherHeight = (hPx - with(density) { 4.dp.toPx() }).toInt(),
                spacingMult = prefs.lineHeight,
            )
        }

        val einkMode = LocalEinkMode.current
        val isCurlMode = prefs.pageMode == PAGE_MODE_CURL && !einkMode
        val isMangaRtl = prefs.pageMode == PAGE_MODE_MANGA
        val isDarkPaper = remember(colors.bg) { ThemeColorGenerator.calculateLuminance(colors.bg) < 0.45f }
        val highlightBgInt = if (isDarkPaper) 0x4CD4A84F else 0x44E8A838
        val selectionBgInt = if (isDarkPaper) 0x667C9BFF else 0x554F6EF7
        val textLongPressState = rememberUpdatedState(onTextLongPress)
        val tapState = rememberUpdatedState(onTap)
        val noteTapState = rememberUpdatedState(onNoteTap)
        val highlightsState = rememberUpdatedState(highlights)
        val chapterNotesState = rememberUpdatedState(chapterNotes)
        val activeSelectionState = rememberUpdatedState(activeSelection)
        val haptic = LocalHapticFeedback.current
        val densityVal = density.density

        if (isCurlMode) {
            val reportPage = rememberUpdatedState(onPageChanged)
            val nextChapter = rememberUpdatedState(onNextChapter)
            val centerTap = rememberUpdatedState(onCenterTap)
            val imageClick = rememberUpdatedState(onImageClick)
            val imageScope = rememberCoroutineScope()
            val curlImageLoader = remember(context, imageScope) {
                CurlBitmapLoader(context, imageScope, maxEntries = 10)
            }
            key(wPx, hPx, bodyText, title, colors.bg, colors.text, prefs.fontSize, prefs.lineHeight, effectiveFontId) {
                val curlView = remember(context) { BookCurlView(context) }
                LaunchedEffect(curlView, pages.size, hasNextChapter) {
                    curlView.jumpToPage(initialPage.coerceIn(0, pages.lastIndex))
                    onPagerReady(curlView.pagerHandle, pages.size)
                    onPagesContent(pages.map { if (it is PageSlice.Text) it.content else "" })
                }
                LaunchedEffect(curlView, highlights, chapterNotes, activeSelection) {
                    curlView.invalidatePageCache()
                    curlView.invalidate()
                }
                fun resolveCurlCharOffset(pageIdx: Int, x: Float, y: Float): Int? {
                    val slice = pages.getOrNull(pageIdx) as? PageSlice.Text ?: return null
                    if (slice.content.isBlank() || wPx <= 0f) return null
                    val tBlock = if (!slice.showTitle || title.isBlank()) 0 else titleH
                    val bodyLayout = runCatching {
                        StaticLayout.Builder.obtain(slice.content, 0, slice.content.length, bodyPaint, wPx.toInt())
                            .setLineSpacing(0f, prefs.lineHeight)
                            .setIncludePad(false)
                            .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
                            .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                            .build()
                    }.getOrNull() ?: return null
                    val adjY = (y - tBlock).toInt()
                    if (adjY < 0 || adjY > bodyLayout.height) return null
                    val line = bodyLayout.getLineForVertical(adjY.coerceIn(0, (bodyLayout.height - 1).coerceAtLeast(0)))
                    return bodyLayout.getOffsetForHorizontal(line, x.coerceAtLeast(0f))
                        .coerceIn(0, slice.content.length - 1)
                }
                val handleCurlTapIntercept: (Int, Float, Float) -> Boolean = { pageIdx, x, y ->
                    val notes = chapterNotesState.value
                    val slice = pages.getOrNull(pageIdx) as? PageSlice.Text
                    if (slice != null && notes.isNotEmpty() && activeSelectionState.value == null) {
                        val charOffset = resolveCurlCharOffset(pageIdx, x, y)
                        val hit = if (charOffset != null) {
                            ReaderTextSelection.findNoteAtCharOffset(slice.content, notes, charOffset)
                        } else null
                        if (hit != null) {
                            noteTapState.value(hit)
                            true
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                }
                val handleCurlLongPress: (Int, Float, Float) -> Unit = { pageIdx, x, y ->
                    val slice = pages.getOrNull(pageIdx)
                    if (slice is PageSlice.Text && slice.content.isNotBlank() && wPx > 0f) {
                        val charOffset = resolveCurlCharOffset(pageIdx, x, y) ?: 0
                        val yFrac = (y / hPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        textLongPressState.value(pageIdx, slice.content, charOffset, yFrac)
                    }
                }
                val providePageBitmap: (Int, Int, Int) -> android.graphics.Bitmap? = { pageIndex, w, h ->
                    val onImgReady = {
                        curlView.invalidatePageCache()
                        curlView.invalidate()
                    }
                    // 预加载相邻插图页，翻到插图页时直接命中缓存
                    listOf(pageIndex - 1, pageIndex + 1).forEach { adjIdx ->
                        val adj = pages.getOrNull(adjIdx)
                        if (adj is PageSlice.Image) {
                            curlImageLoader.request(adj.url, w, h, emptyMap(), onImgReady)
                        }
                    }
                    val sel = activeSelectionState.value
                    val selRange = if (sel != null && sel.pageIndex == pageIndex) sel.range else null
                    renderPageSliceToBitmap(
                        slice = pages.getOrNull(pageIndex),
                        title = title,
                        titlePaint = titlePaint,
                        bodyPaint = bodyPaint,
                        spacingMult = prefs.lineHeight,
                        titleGapPx = gapPx,
                        bgColorInt = colors.bg.toArgb(),
                        textColorInt = colors.text.toArgb(),
                        width = w,
                        height = h,
                        highlights = highlightsState.value,
                        chapterNotes = chapterNotesState.value,
                        isDarkPaper = isDarkPaper,
                        isEink = einkMode,
                        density = densityVal,
                        activeSelectionRange = selRange,
                        highlightBgInt = highlightBgInt,
                        selectionBgInt = selectionBgInt,
                        imageLoader = curlImageLoader,
                        onImageReady = onImgReady,
                    )
                }
                AndroidView(
                    factory = {
                        curlView.apply {
                            totalPages = pages.size
                            hasNextChapterPlaceholder = hasNextChapter
                            bgColorInt = colors.bg.toArgb()
                            this.onPageSettled = { page -> reportPage.value(page.coerceIn(0, pages.lastIndex)) }
                            this.onNextChapterRequested = { nextChapter.value() }
                            this.onCenterTap = { centerTap.value() }
                            this.onSingleTapIntercept = handleCurlTapIntercept
                            this.onLongPress = handleCurlLongPress
                            this.onMiddleTap = { pageIndex, normY ->
                                val slice = pages.getOrNull(pageIndex)
                                if (slice is PageSlice.Image && normY in 0.16f..0.84f) {
                                    val vw = width.coerceAtLeast(1)
                                    val vh = height.coerceAtLeast(1)
                                    if (curlImageLoader.isFailed(slice.url, vw, vh)) {
                                        curlImageLoader.retry(slice.url, vw, vh, emptyMap()) {
                                            invalidatePageCache()
                                            invalidate()
                                        }
                                    } else {
                                        imageClick.value(slice.url)
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                            pageBitmapProvider = providePageBitmap
                            jumpToPage(initialPage.coerceIn(0, pages.lastIndex))
                        }
                    },
                    update = { v ->
                        v.totalPages = pages.size
                        v.hasNextChapterPlaceholder = hasNextChapter
                        v.bgColorInt = colors.bg.toArgb()
                        v.onPageSettled = { page -> reportPage.value(page.coerceIn(0, pages.lastIndex)) }
                        v.onNextChapterRequested = { nextChapter.value() }
                        v.onCenterTap = { centerTap.value() }
                        v.onSingleTapIntercept = handleCurlTapIntercept
                        v.onLongPress = handleCurlLongPress
                        v.onMiddleTap = { pageIndex, normY ->
                            val slice = pages.getOrNull(pageIndex)
                            if (slice is PageSlice.Image && normY in 0.16f..0.84f) {
                                val vw = v.width.coerceAtLeast(1)
                                val vh = v.height.coerceAtLeast(1)
                                if (curlImageLoader.isFailed(slice.url, vw, vh)) {
                                    curlImageLoader.retry(slice.url, vw, vh, emptyMap()) {
                                        v.invalidatePageCache()
                                        v.invalidate()
                                    }
                                } else {
                                    imageClick.value(slice.url)
                                }
                                true
                            } else {
                                false
                            }
                        }
                        v.pageBitmapProvider = providePageBitmap
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else key(wPx, hPx, bodyText, title, isMangaRtl) {
            val pager = rememberPagerState(initialPage = initialPage.coerceIn(0, pages.lastIndex)) {
                pages.size + if (hasNextChapter) 1 else 0
            }
            val reportPage = rememberUpdatedState(onPageChanged)
            val nextChapter = rememberUpdatedState(onNextChapter)
            LaunchedEffect(pager, pages.size, hasNextChapter) {
                onPagerReady(PagerStateHandle(pager), pages.size)
                onPagesContent(pages.map { if (it is PageSlice.Text) it.content else "" })
                snapshotFlow { pager.settledPage }.collect { page ->
                    if (hasNextChapter && page == pages.size) {
                        nextChapter.value()
                    } else {
                        reportPage.value(page.coerceIn(0, pages.lastIndex))
                    }
                }
            }

            HorizontalPager(
                state = pager,
                reverseLayout = isMangaRtl,
                // 甩动时逐页吸附，先停在末页，再滑进下一章。
                flingBehavior = PagerDefaults.flingBehavior(pager, pagerSnapDistance = PagerSnapDistance.atMost(1)),
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize(),
            ) { i ->
                val page = pages.getOrNull(i)
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (einkMode) Modifier
                            else Modifier.pageTurnEffect(
                                pagerState = pager,
                                page = i,
                                pageMode = prefs.pageMode,
                                bgColor = colors.bg,
                            )
                        )
                ) {
                    when (page) {
                        is PageSlice.Text -> {
                            val pageViewRef = remember(i) { mutableStateOf<PageView?>(null) }
                            val selRange = if (activeSelection != null && activeSelection.pageIndex == i) {
                                activeSelection.range
                            } else {
                                null
                            }
                            val spannedBody = remember(page.content, highlights, chapterNotes, selRange, highlightBgInt, selectionBgInt, isDarkPaper, einkMode) {
                                if (chapterNotes.isNotEmpty()) {
                                    ReaderTextSelection.buildSpannableForNotes(
                                        text = page.content,
                                        notes = chapterNotes,
                                        activeSelection = selRange,
                                        isDarkPaper = isDarkPaper,
                                        isEink = einkMode,
                                        selectionBg = selectionBgInt,
                                    )
                                } else {
                                    ReaderTextSelection.buildSpannable(
                                        text = page.content,
                                        highlights = highlights,
                                        activeSelection = selRange,
                                        highlightBg = highlightBgInt,
                                        selectionBg = selectionBgInt,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(page.content, i) {
                                        detectTapGestures(
                                            onTap = { offset ->
                                                val notes = chapterNotesState.value
                                                val hitNote = if (notes.isNotEmpty() && activeSelectionState.value == null && page.content.isNotBlank()) {
                                                    val charIdx = pageViewRef.value?.getCharOffsetAt(offset.x, offset.y)
                                                    if (charIdx != null) {
                                                        ReaderTextSelection.findNoteAtCharOffset(page.content, notes, charIdx)
                                                    } else null
                                                } else null
                                                if (hitNote != null) {
                                                    noteTapState.value(hitNote)
                                                } else {
                                                    tapState.value(offset.x, size.width)
                                                }
                                            },
                                            onLongPress = { offset ->
                                                if (page.content.isNotBlank()) {
                                                    val charIdx = pageViewRef.value?.getCharOffsetAt(offset.x, offset.y) ?: 0
                                                    val yFrac = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    textLongPressState.value(i, page.content, charIdx, yFrac)
                                                }
                                            },
                                        )
                                    },
                            ) {
                                AndroidView(
                                    factory = { ctx -> PageView(ctx).also { pageViewRef.value = it } },
                                    update = { v ->
                                        pageViewRef.value = v
                                        v.renderIfChanged(
                                            key = listOf(page, title, bodyPaint, titlePaint, wPx, prefs.lineHeight, gapPx, highlights, chapterNotes, selRange, highlightBgInt, selectionBgInt, einkMode),
                                            title = if (page.showTitle) title else "",
                                            titlePaint = titlePaint,
                                            body = spannedBody,
                                            bodyPaint = bodyPaint,
                                            width = wPx.toInt(),
                                            spacingMult = prefs.lineHeight,
                                            titleGapPx = gapPx,
                                            rawText = page.content,
                                            notes = chapterNotes,
                                            isEink = einkMode,
                                        )
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        is PageSlice.Image -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 8.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(page.url.trim())
                                        .addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/122.0.0.0 Mobile Safari/537.36")
                                        .addHeader("Referer", imageReferer(page.url))
                                        .crossfade(!einkMode)
                                        .build(),
                                    contentDescription = "插图",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onImageClick(page.url) }
                                )
                            }
                        }
                        null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("下一章", color = colors.text.copy(alpha = 0.55f))
                        }
                    }
                }
            }
        }
    }
}

/**
 * 翻书动画修饰符：
 * - PAGE_MODE_SLIDE (1): 原生左右平推
 * - PAGE_MODE_MANGA (2): 日漫翻书（配合 reverseLayout = true 从右向左翻，带书脊阴影与轻微纸张景深）
 * - PAGE_MODE_CURL (3): 仿真翻书（3D 书脊翻折 + 下层投射阴影）
 */
fun Modifier.pageTurnEffect(
    pagerState: PagerState,
    page: Int,
    pageMode: Int,
    bgColor: Color,
): Modifier = when (pageMode) {
    PAGE_MODE_CURL -> {
        val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
        this
            .zIndex(if (pageOffset >= 0f) 1f - pageOffset.coerceIn(0f, 1f) else 0f)
            .background(bgColor)
            .graphicsLayer {
                when {
                    pageOffset < -1f || pageOffset > 1f -> {
                        alpha = 0f
                    }
                    pageOffset >= 0f -> {
                        // 上层书页向左滑出揭开下层书页
                        translationX = 0f
                    }
                    else -> {
                        // 下层书页固定在原位等待揭开
                        translationX = pageOffset * size.width
                    }
                }
            }
            .drawWithContent {
                drawContent()
                if (pageOffset in 0.001f..1f) {
                    // 翻起页右侧边缘阴影
                    val edgeWidth = (size.width * 0.05f).coerceAtLeast(12f)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.28f)),
                            startX = (size.width - edgeWidth).coerceAtLeast(0f),
                            endX = size.width,
                        ),
                        topLeft = Offset((size.width - edgeWidth).coerceAtLeast(0f), 0f),
                        size = Size(edgeWidth, size.height),
                    )
                } else if (pageOffset in -1f..-0.001f) {
                    // 下层书页被遮挡时的柔和投影
                    val progress = (-pageOffset).coerceIn(0f, 1f)
                    drawRect(color = Color.Black.copy(alpha = 0.25f * progress))
                }
            }
    }

    PAGE_MODE_MANGA -> {
        val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
        this
            .graphicsLayer {
                if (pageOffset in 0f..1f) {
                    val scale = 1f - 0.035f * pageOffset
                    scaleX = scale
                    scaleY = scale
                    alpha = 1f - 0.12f * pageOffset
                }
            }
            .drawWithContent {
                drawContent()
                if (pageOffset in 0.001f..1f) {
                    // 日漫右翻书脊微阴影（右侧装订线）
                    val spineW = (size.width * 0.06f).coerceAtLeast(12f)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.20f * pageOffset)),
                            startX = (size.width - spineW).coerceAtLeast(0f),
                            endX = size.width,
                        ),
                        topLeft = Offset((size.width - spineW).coerceAtLeast(0f), 0f),
                        size = Size(spineW, size.height),
                    )
                }
            }
    }

    else -> this
}

/**
 * 翻页方式多选项（支持 4 种以上模式自适应换行，避免窄弹窗溢出）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> PageTurnModeGrid(
    items: List<Pair<T, String>>,
    selectedItem: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    if (isPrism && items.size in 2..4) {
        PrismLiquidSegmentedBar(
            items = items,
            selectedItem = selectedItem,
            onSelect = onSelect,
            modifier = modifier.fillMaxWidth(),
            height = 38.dp,
            outerCorner = 16.dp,
            pillCorner = 12.dp,
            fontSize = 12.sp,
            useLiquidGlassPill = false,
        )
        return
    }
    val outerShape = RoundedCornerShape(16.dp)
    val itemShape = RoundedCornerShape(12.dp)
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        maxItemsInEachRow = 4,
    ) {
        items.forEach { (key, label) ->
            val isSelected = selectedItem == key
            val pillBg = when {
                !isSelected -> Color.Transparent
                isMiuix -> MaterialTheme.colorScheme.surface
                else -> MaterialTheme.colorScheme.primary
            }
            val textColor = when {
                isSelected && isMiuix -> MaterialTheme.colorScheme.primary
                isSelected -> MaterialTheme.colorScheme.onPrimary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(itemShape)
                    .then(
                        if (isSelected && isMiuix) {
                            Modifier.shadow(1.5.dp, itemShape)
                        } else Modifier
                    )
                    .background(pillBg)
                    .clickable { onSelect(key) }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = textColor,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun renderPageSliceToBitmap(
    slice: PageSlice?,
    title: String,
    titlePaint: TextPaint,
    bodyPaint: TextPaint,
    spacingMult: Float,
    titleGapPx: Int,
    bgColorInt: Int,
    textColorInt: Int,
    width: Int,
    height: Int,
    highlights: List<String> = emptyList(),
    chapterNotes: List<com.storm.shijuan.data.BookNoteEntry> = emptyList(),
    isDarkPaper: Boolean = false,
    isEink: Boolean = false,
    density: Float = 2f,
    activeSelectionRange: IntRange? = null,
    highlightBgInt: Int = 0x44E8A838,
    selectionBgInt: Int = 0x554F6EF7,
    imageLoader: CurlBitmapLoader? = null,
    onImageReady: (() -> Unit)? = null,
): android.graphics.Bitmap? {
    if (width <= 0 || height <= 0) return null
    if (slice is PageSlice.Image && imageLoader != null && onImageReady != null) {
        val pad = (width * 0.025f).coerceIn(8f, 24f)
        return renderImagePageToBitmap(
            url = slice.url,
            headers = emptyMap(),
            width = width,
            height = height,
            bgColorInt = bgColorInt,
            textColorInt = textColorInt,
            paddingX = pad,
            paddingY = pad * 1.2f,
            cornerRadiusPx = pad,
            placeholderText = "插图加载中…",
            failedText = "插图加载失败（点中间重试）",
            imageLoader = imageLoader,
            onImageReady = onImageReady,
        )
    }
    val bmp = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(bgColorInt)
    when (slice) {
        is PageSlice.Text -> {
            val titleLayout = if (!slice.showTitle || title.isBlank()) null else runCatching {
                StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, width)
                    .setIncludePad(false)
                    .build()
            }.getOrNull()
            val titleBlock = (titleLayout?.height ?: 0) + if (titleLayout != null) titleGapPx else 0
            val spannedBody = if (chapterNotes.isNotEmpty()) {
                ReaderTextSelection.buildSpannableForNotes(
                    text = slice.content,
                    notes = chapterNotes,
                    activeSelection = activeSelectionRange,
                    isDarkPaper = isDarkPaper,
                    isEink = isEink,
                    selectionBg = selectionBgInt,
                )
            } else {
                ReaderTextSelection.buildSpannable(
                    text = slice.content,
                    highlights = highlights,
                    activeSelection = activeSelectionRange,
                    highlightBg = highlightBgInt,
                    selectionBg = selectionBgInt,
                )
            }
            val bodyLayout = runCatching {
                StaticLayout.Builder.obtain(spannedBody, 0, spannedBody.length, bodyPaint, width)
                    .setLineSpacing(0f, spacingMult)
                    .setIncludePad(false)
                    .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
                    .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                    .build()
            }.getOrNull()
            canvas.save()
            titleLayout?.draw(canvas)
            canvas.translate(0f, titleBlock.toFloat())
            bodyLayout?.let { layout ->
                layout.draw(canvas)
                if (chapterNotes.isNotEmpty()) {
                    ReaderTextSelection.drawAnnotatedNoteMarksOnCanvas(
                        canvas = canvas,
                        layout = layout,
                        text = slice.content,
                        notes = chapterNotes,
                        isEink = isEink,
                        density = density,
                    )
                }
            }
            canvas.restore()
        }
        is PageSlice.Image -> {
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = textColorInt
                alpha = 140
                textSize = bodyPaint.textSize * 0.9f
                textAlign = android.graphics.Paint.Align.CENTER
            }
            canvas.drawText("[插图]", width * 0.5f, height * 0.5f, p)
        }
        null -> {
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = textColorInt
                alpha = 140
                textSize = bodyPaint.textSize
                textAlign = android.graphics.Paint.Align.CENTER
            }
            canvas.drawText("下一章", width * 0.5f, height * 0.5f, p)
        }
    }
    return bmp
}

internal fun renderImagePageToBitmap(
    url: String,
    headers: Map<String, String>,
    width: Int,
    height: Int,
    bgColorInt: Int,
    textColorInt: Int,
    paddingX: Float,
    paddingY: Float,
    cornerRadiusPx: Float,
    placeholderText: String,
    failedText: String,
    imageLoader: CurlBitmapLoader,
    onImageReady: () -> Unit,
): android.graphics.Bitmap? {
    if (width <= 0 || height <= 0) return null
    val pageBmp = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = Canvas(pageBmp)
    canvas.drawColor(bgColorInt)

    val clean = url.trim()
    val loaded = imageLoader.getCached(clean, width, height)
    if (loaded != null && !loaded.isRecycled) {
        val availW = (width - paddingX * 2f).coerceAtLeast(1f)
        val availH = (height - paddingY * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / loaded.width.coerceAtLeast(1), availH / loaded.height.coerceAtLeast(1))
        val drawW = loaded.width * scale
        val drawH = loaded.height * scale
        val left = (width - drawW) * 0.5f
        val top = (height - drawH) * 0.5f
        val dst = android.graphics.RectF(left, top, left + drawW, top + drawH)
        val imgPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
        if (cornerRadiusPx > 0.5f) {
            val path = android.graphics.Path().apply {
                addRoundRect(dst, cornerRadiusPx, cornerRadiusPx, android.graphics.Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(path)
            canvas.drawBitmap(loaded, null, dst, imgPaint)
            canvas.restore()
        } else {
            canvas.drawBitmap(loaded, null, dst, imgPaint)
        }
        return pageBmp
    }

    val isFailed = imageLoader.isFailed(clean, width, height)
    if (!isFailed) {
        imageLoader.request(clean, width, height, headers, onImageReady)
    }
    val msg = if (isFailed) failedText else placeholderText
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = textColorInt
        alpha = 155
        textSize = (width * 0.036f).coerceIn(28f, 44f)
        textAlign = android.graphics.Paint.Align.CENTER
    }
    canvas.drawText(msg, width * 0.5f, height * 0.5f, p)
    return pageBmp
}

internal class CurlBitmapLoader(
    private val context: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    maxEntries: Int = 10,
) {
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(maxEntries) {}
    private val inFlight = java.util.Collections.synchronizedSet(HashSet<String>())
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun keyOf(url: String, w: Int, h: Int): String = "$url|${w}x$h"

    fun getCached(url: String, width: Int, height: Int): android.graphics.Bitmap? {
        val clean = url.trim()
        if (clean.isEmpty() || width <= 0 || height <= 0) return null
        val key = keyOf(clean, width, height)
        val bmp = cache.get(key) ?: return null
        return if (bmp.isRecycled) {
            cache.remove(key)
            null
        } else {
            bmp
        }
    }

    fun isFailed(url: String, width: Int, height: Int): Boolean =
        failed.contains(keyOf(url.trim(), width, height))

    fun retry(url: String, width: Int, height: Int, headers: Map<String, String>, onReady: () -> Unit) {
        failed.remove(keyOf(url.trim(), width, height))
        request(url, width, height, headers, onReady)
    }

    fun request(
        url: String,
        width: Int,
        height: Int,
        headers: Map<String, String>,
        onReady: () -> Unit,
    ) {
        val clean = url.trim()
        if (clean.isEmpty() || width <= 0 || height <= 0) return
        val key = keyOf(clean, width, height)
        if (getCached(clean, width, height) != null || failed.contains(key)) return
        if (!inFlight.add(key)) return

        scope.launch {
            try {
                val reqBuilder = if (headers.isEmpty()) {
                    ImageRequest.Builder(context)
                        .data(clean)
                        .addHeader(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/122.0.0.0 Mobile Safari/537.36",
                        )
                        .apply {
                            val ref = imageReferer(clean)
                            if (ref.isNotBlank()) addHeader("Referer", ref)
                        }
                } else {
                    ComicImages.pageRequest(context, clean, headers)
                }
                val request = reqBuilder
                    .size(width.coerceAtLeast(1), height.coerceAtLeast(1))
                    .scale(coil.size.Scale.FIT)
                    .allowHardware(false)
                    .build()

                val result = ComicImages.loader(context).execute(request)
                val drawable = (result as? coil.request.SuccessResult)?.drawable
                val bmp = drawableToSoftwareBitmap(drawable)
                if (bmp != null && !bmp.isRecycled) {
                    failed.remove(key)
                    cache.put(key, bmp)
                } else {
                    failed.add(key)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                failed.add(key)
            } finally {
                inFlight.remove(key)
            }
            onReady()
        }
    }

    private fun drawableToSoftwareBitmap(drawable: android.graphics.drawable.Drawable?): android.graphics.Bitmap? {
        if (drawable == null) return null
        if (drawable is android.graphics.drawable.BitmapDrawable) {
            val b = drawable.bitmap
            if (b != null && !b.isRecycled) {
                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
                    b.config != android.graphics.Bitmap.Config.HARDWARE
                ) {
                    return b
                }
                return b.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            }
        }
        val w = drawable.intrinsicWidth.coerceAtLeast(1)
        val h = drawable.intrinsicHeight.coerceAtLeast(1)
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        return bmp
    }
}
