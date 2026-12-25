package com.storm.shijuan.ui

import android.graphics.Canvas as AndroidCanvas
import android.graphics.DashPathEffect
import android.graphics.Paint as AndroidPaint
import android.text.Layout as AndroidLayout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.BookNoteEntry
import com.storm.shijuan.data.NoteHighlightColor

/** 阅读器长按选中的文本状态 */
data class ActiveReaderSelection(
    val sourceText: String,
    val range: IntRange,
    /** 分页模式下为当前页码，滚动模式下为 -1 */
    val pageIndex: Int = -1,
    /** 滚动模式下为段落下标，分页模式下为 -1 */
    val paragraphIndex: Int = -1,
    /** 长按位置的纵向比例 [0, 1]，用于自动决定悬浮菜单显示在上方还是下方 */
    val anchorYFraction: Float = 0.5f,
) {
    val selectedText: String
        get() {
            if (sourceText.isEmpty()) return ""
            val start = range.first.coerceIn(0, sourceText.lastIndex)
            val end = range.last.coerceIn(start, sourceText.lastIndex)
            return sourceText.substring(start, end + 1).trim()
        }
}

/** 笔记在某段正文中的字符区间命中结果 */
data class NoteVisualMatch(
    val note: BookNoteEntry,
    val range: IntRange,
)

object ReaderTextSelection {

    private val SENTENCE_END_CHARS = setOf('。', '！', '？', '!', '?', '；', ';', '…')
    private val CLOSING_QUOTES = setOf('”', '’', '」', '』', '》', '）', ')', '"', '\'')

    private fun isBlankChar(c: Char): Boolean = c.isWhitespace() || c == '\u3000'

    /** 根据长按命中的字符下标，自动定位所属完整句子的闭区间 [start..end] */
    fun findSentenceRange(text: String, charOffset: Int): IntRange? {
        if (text.isBlank()) return null
        val len = text.length
        var idx = charOffset.coerceIn(0, len - 1)
        // 如果点在空白或换行上，就近找一个非空白字符
        if (isBlankChar(text[idx])) {
            var left = idx - 1
            var right = idx + 1
            var found = -1
            while (left >= 0 || right < len) {
                if (right < len && !isBlankChar(text[right])) {
                    found = right
                    break
                }
                if (left >= 0 && !isBlankChar(text[left])) {
                    found = left
                    break
                }
                left--
                right++
            }
            if (found < 0) return null
            idx = found
        }

        // 向前找到句首（换行或上一句结束标点之后）
        var start = idx
        while (start > 0) {
            val prev = text[start - 1]
            if (prev == '\n') break
            if (prev in SENTENCE_END_CHARS) {
                // 如果当前字符本身就是紧跟句末的右引号，继续往前归入本句
                if (text[start] in CLOSING_QUOTES && start == idx) {
                    start--
                    continue
                }
                break
            }
            if (prev in CLOSING_QUOTES && start >= 2 && text[start - 2] in SENTENCE_END_CHARS) {
                break
            }
            start--
        }

        // 向后找到句尾（包含句末标点与紧随的右引号）
        var end = idx
        while (end < len - 1) {
            val ch = text[end]
            if (ch == '\n') {
                end--
                break
            }
            if (ch in SENTENCE_END_CHARS) {
                while (end + 1 < len && (text[end + 1] in SENTENCE_END_CHARS || text[end + 1] in CLOSING_QUOTES)) {
                    end++
                }
                break
            }
            end++
        }

        return trimRange(text, start, end)
    }

    /** 向前扩展一句 */
    fun expandPrevSentence(text: String, current: IntRange): IntRange {
        if (text.isBlank()) return current
        var probe = current.first - 1
        while (probe >= 0 && isBlankChar(text[probe])) probe--
        if (probe < 0) return current
        val prev = findSentenceRange(text, probe) ?: return current
        return trimRange(text, minOf(prev.first, current.first), current.last) ?: current
    }

    /** 向后扩展一句 */
    fun expandNextSentence(text: String, current: IntRange): IntRange {
        if (text.isBlank()) return current
        var probe = current.last + 1
        while (probe < text.length && isBlankChar(text[probe])) probe++
        if (probe >= text.length) return current
        val next = findSentenceRange(text, probe) ?: return current
        return trimRange(text, current.first, maxOf(current.last, next.last)) ?: current
    }

    /** 扩展为包含当前选区的完整段落 */
    fun expandParagraph(text: String, current: IntRange): IntRange {
        if (text.isBlank()) return current
        var start = current.first.coerceIn(0, text.lastIndex)
        while (start > 0 && text[start - 1] != '\n') start--
        var end = current.last.coerceIn(start, text.lastIndex)
        while (end < text.lastIndex && text[end + 1] != '\n') end++
        return trimRange(text, start, end) ?: current
    }

    private fun trimRange(text: String, rawStart: Int, rawEnd: Int): IntRange? {
        if (text.isEmpty()) return null
        var s = rawStart.coerceIn(0, text.lastIndex)
        var e = rawEnd.coerceIn(0, text.lastIndex)
        while (s <= e && isBlankChar(text[s])) s++
        while (e >= s && isBlankChar(text[e])) e--
        return if (s <= e) s..e else null
    }

    /** 在一段正文中定位所有已划线句段的字符区间 */
    fun findHighlightRanges(text: String, highlights: List<String>): List<IntRange> {
        if (text.isEmpty() || highlights.isEmpty()) return emptyList()
        val ranges = ArrayList<IntRange>()
        for (raw in highlights) {
            val h = raw.trim()
            if (h.length < 2) continue
            var from = 0
            while (from < text.length) {
                val found = text.indexOf(h, from)
                if (found < 0) break
                ranges.add(found until (found + h.length))
                from = found + h.length
            }
        }
        return ranges
    }

    /** 在一段正文中定位结构化划线/批注的字符区间 */
    fun findNoteVisualMatches(text: String, notes: List<BookNoteEntry>): List<NoteVisualMatch> {
        if (text.isEmpty() || notes.isEmpty()) return emptyList()
        val out = ArrayList<NoteVisualMatch>()
        for (note in notes) {
            val h = note.quote.trim()
            if (h.length < 2) continue
            var from = 0
            while (from < text.length) {
                val found = text.indexOf(h, from)
                if (found < 0) break
                out.add(NoteVisualMatch(note, found until (found + h.length)))
                from = found + h.length
            }
        }
        return out
    }

    /** 点击正文时判断是否命中已有划线/批注（重叠时优先返回带批注的条目） */
    fun findNoteAtCharOffset(text: String, notes: List<BookNoteEntry>, charOffset: Int): BookNoteEntry? {
        if (text.isEmpty() || notes.isEmpty() || charOffset < 0 || charOffset >= text.length) return null
        val hits = findNoteVisualMatches(text, notes).filter { charOffset in it.range }
        if (hits.isEmpty()) return null
        return hits.firstOrNull { it.note.hasAnnotation }?.note ?: hits.first().note
    }

    fun isAlreadyHighlighted(selected: String, highlights: List<String>): Boolean {
        val norm = selected.trim()
        if (norm.isBlank()) return false
        return highlights.any { h ->
            val t = h.trim()
            t.isNotBlank() && (t == norm || t.contains(norm) || norm.contains(t))
        }
    }

    fun findMatchingNote(selected: String, notes: List<BookNoteEntry>): BookNoteEntry? {
        val norm = selected.trim()
        if (norm.isBlank()) return null
        return notes.firstOrNull { it.quote.trim() == norm }
            ?: notes.firstOrNull {
                val t = it.quote.trim()
                t.isNotBlank() && (t.contains(norm) || norm.contains(t))
            }
    }

    /** 为 Android Canvas / StaticLayout 构建带划线与选区高亮的 Spannable（兼容旧签名） */
    fun buildSpannable(
        text: String,
        highlights: List<String>,
        activeSelection: IntRange?,
        highlightBg: Int,
        selectionBg: Int,
    ): CharSequence {
        if (text.isEmpty() || (highlights.isEmpty() && activeSelection == null)) return text
        val hlRanges = findHighlightRanges(text, highlights)
        if (hlRanges.isEmpty() && activeSelection == null) return text

        val sp = SpannableString(text)
        for (r in hlRanges) {
            val s = r.first.coerceIn(0, text.length)
            val e = (r.last + 1).coerceIn(s, text.length)
            if (e > s) {
                sp.setSpan(BackgroundColorSpan(highlightBg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sp.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (activeSelection != null) {
            val s = activeSelection.first.coerceIn(0, text.length)
            val e = (activeSelection.last + 1).coerceIn(s, text.length)
            if (e > s) {
                sp.setSpan(BackgroundColorSpan(selectionBg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sp
    }

    /** 为 Android Canvas / StaticLayout 构建多色划线 + 批注 Spannable */
    fun buildSpannableForNotes(
        text: String,
        notes: List<BookNoteEntry>,
        activeSelection: IntRange?,
        isDarkPaper: Boolean,
        isEink: Boolean,
        selectionBg: Int,
    ): CharSequence {
        if (text.isEmpty() || (notes.isEmpty() && activeSelection == null)) return text
        val matches = findNoteVisualMatches(text, notes)
        if (matches.isEmpty() && activeSelection == null) return text

        val sp = SpannableString(text)
        for (m in matches) {
            val s = m.range.first.coerceIn(0, text.length)
            val e = (m.range.last + 1).coerceIn(s, text.length)
            if (e > s) {
                val bg = m.note.color.bgArgb(isDarkPaper, isEink)
                sp.setSpan(BackgroundColorSpan(bg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (!m.note.hasAnnotation) {
                    sp.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        if (activeSelection != null) {
            val s = activeSelection.first.coerceIn(0, text.length)
            val e = (activeSelection.last + 1).coerceIn(s, text.length)
            if (e > s) {
                sp.setSpan(BackgroundColorSpan(selectionBg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sp
    }

    /** 在 Android Canvas（分页 / 仿真翻页模式）上为带批注的划线绘制虚线下划线与句末批注角标点 */
    fun drawAnnotatedNoteMarksOnCanvas(
        canvas: AndroidCanvas,
        layout: AndroidLayout,
        text: String,
        notes: List<BookNoteEntry>,
        isEink: Boolean,
        density: Float,
    ) {
        val annotatedNotes = notes.filter { it.hasAnnotation }
        if (annotatedNotes.isEmpty() || text.isEmpty()) return
        val matches = findNoteVisualMatches(text, annotatedNotes)
        if (matches.isEmpty()) return

        val strokePx = (1.75f * density).coerceAtLeast(2f)
        val dashOn = (4.5f * density).coerceAtLeast(6f)
        val dashOff = (3.0f * density).coerceAtLeast(4f)
        val dotRadius = (3.4f * density).coerceAtLeast(4.5f)
        val dashPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeWidth = strokePx
            pathEffect = DashPathEffect(floatArrayOf(dashOn, dashOff), 0f)
        }
        val dotPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.FILL
        }

        for (m in matches) {
            val colorInt = if (isEink) 0xFF111111.toInt() else m.note.color.accentArgb
            dashPaint.color = colorInt
            dotPaint.color = colorInt

            val startOffset = m.range.first.coerceIn(0, text.lastIndex)
            val endExclusive = (m.range.last + 1).coerceIn(startOffset + 1, text.length)
            val startLine = layout.getLineForOffset(startOffset)
            val endLine = layout.getLineForOffset((endExclusive - 1).coerceAtLeast(startOffset))

            for (line in startLine..endLine) {
                val segStart = if (line == startLine) startOffset else layout.getLineStart(line)
                val segEnd = if (line == endLine) endExclusive else layout.getLineVisibleEnd(line)
                if (segEnd <= segStart) continue
                val left = layout.getPrimaryHorizontal(segStart)
                val right = if (segEnd >= layout.getLineEnd(line) && line < endLine) {
                    layout.getLineRight(line)
                } else {
                    layout.getPrimaryHorizontal(segEnd).coerceAtLeast(left)
                }
                val baselineY = layout.getLineBaseline(line) + (3.2f * density)
                canvas.drawLine(left, baselineY, right, baselineY, dashPaint)
                if (line == endLine) {
                    // 句末小圆点角标：清晰提示此处有个人批注
                    canvas.drawCircle(
                        (right + dotRadius * 0.9f).coerceAtMost(layout.width.toFloat() - dotRadius),
                        baselineY - dotRadius * 0.5f,
                        dotRadius,
                        dotPaint,
                    )
                }
            }
        }
    }

    /** 为 Compose 滚动阅读模式的 Text 构建带划线与选区高亮的 AnnotatedString（兼容旧签名） */
    fun buildAnnotated(
        text: String,
        highlights: List<String>,
        activeSelection: IntRange?,
        highlightBg: Color,
        selectionBg: Color,
    ): AnnotatedString {
        if (text.isEmpty() || (highlights.isEmpty() && activeSelection == null)) {
            return AnnotatedString(text)
        }
        val hlRanges = findHighlightRanges(text, highlights)
        if (hlRanges.isEmpty() && activeSelection == null) {
            return AnnotatedString(text)
        }
        return buildAnnotatedString {
            append(text)
            for (r in hlRanges) {
                val s = r.first.coerceIn(0, text.length)
                val e = (r.last + 1).coerceIn(s, text.length)
                if (e > s) {
                    addStyle(
                        SpanStyle(
                            background = highlightBg,
                            textDecoration = TextDecoration.Underline,
                        ),
                        start = s,
                        end = e,
                    )
                }
            }
            if (activeSelection != null) {
                val s = activeSelection.first.coerceIn(0, text.length)
                val e = (activeSelection.last + 1).coerceIn(s, text.length)
                if (e > s) {
                    addStyle(
                        SpanStyle(background = selectionBg),
                        start = s,
                        end = e,
                    )
                }
            }
        }
    }

    /** 为 Compose 滚动阅读模式构建多色划线与批注 AnnotatedString */
    fun buildAnnotatedForNotes(
        text: String,
        notes: List<BookNoteEntry>,
        activeSelection: IntRange?,
        isDarkPaper: Boolean,
        isEink: Boolean,
        selectionBg: Color,
    ): AnnotatedString {
        if (text.isEmpty() || (notes.isEmpty() && activeSelection == null)) {
            return AnnotatedString(text)
        }
        val matches = findNoteVisualMatches(text, notes)
        if (matches.isEmpty() && activeSelection == null) {
            return AnnotatedString(text)
        }
        return buildAnnotatedString {
            append(text)
            for (m in matches) {
                val s = m.range.first.coerceIn(0, text.length)
                val e = (m.range.last + 1).coerceIn(s, text.length)
                if (e > s) {
                    addStyle(
                        SpanStyle(
                            background = Color(m.note.color.bgArgb(isDarkPaper, isEink)),
                            textDecoration = if (m.note.hasAnnotation) TextDecoration.None else TextDecoration.Underline,
                        ),
                        start = s,
                        end = e,
                    )
                }
            }
            if (activeSelection != null) {
                val s = activeSelection.first.coerceIn(0, text.length)
                val e = (activeSelection.last + 1).coerceIn(s, text.length)
                if (e > s) {
                    addStyle(
                        SpanStyle(background = selectionBg),
                        start = s,
                        end = e,
                    )
                }
            }
        }
    }

    /** 在 Compose 滚动模式的 DrawScope 上为带批注的划线绘制彩色虚线下划线与句末批注角标 */
    fun drawAnnotatedNoteMarksOnDrawScope(
        drawScope: DrawScope,
        layout: TextLayoutResult,
        text: String,
        notes: List<BookNoteEntry>,
        isEink: Boolean,
    ) {
        val annotatedNotes = notes.filter { it.hasAnnotation }
        if (annotatedNotes.isEmpty() || text.isEmpty()) return
        val matches = findNoteVisualMatches(text, annotatedNotes)
        if (matches.isEmpty()) return

        val strokePx = with(drawScope) { 1.7.dp.toPx() }
        val dashEffect = PathEffect.dashPathEffect(
            floatArrayOf(with(drawScope) { 4.5.dp.toPx() }, with(drawScope) { 3.dp.toPx() }),
            0f,
        )
        val dotRadius = with(drawScope) { 3.2.dp.toPx() }

        for (m in matches) {
            val accent = if (isEink) Color.Black else Color(m.note.color.accentArgb)
            val startOffset = m.range.first.coerceIn(0, text.lastIndex)
            val endOffset = m.range.last.coerceIn(startOffset, text.lastIndex)
            val startLine = layout.getLineForOffset(startOffset)
            val endLine = layout.getLineForOffset(endOffset)

            for (line in startLine..endLine) {
                val lineStart = if (line == startLine) startOffset else layout.getLineStart(line)
                val lineEnd = if (line == endLine) endOffset else (layout.getLineEnd(line, visibleEnd = true) - 1).coerceAtLeast(lineStart)
                if (lineEnd < lineStart || lineEnd >= text.length) continue
                val startBox = layout.getBoundingBox(lineStart)
                val endBox = layout.getBoundingBox(lineEnd)
                val y = layout.getLineBottom(line) - strokePx * 0.5f
                drawScope.drawLine(
                    color = accent,
                    start = Offset(startBox.left, y),
                    end = Offset(endBox.right, y),
                    strokeWidth = strokePx,
                    pathEffect = dashEffect,
                )
                if (line == endLine) {
                    drawScope.drawCircle(
                        color = accent,
                        radius = dotRadius,
                        center = Offset(
                            (endBox.right + dotRadius * 0.8f).coerceAtMost(drawScope.size.width - dotRadius),
                            y - dotRadius * 0.4f,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * 长按正文弹出的悬浮文本操作菜单：
 * - 第一行：复制 / 划线（或取消） / 批注 / 卡片
 * - 第二行：5 色快速划线圆点
 * - 第三行：← 前扩 / 后扩 → / 整段 / 关闭
 */
@Composable
fun ReaderSelectionMenu(
    visible: Boolean,
    isHighlighted: Boolean,
    hasAnnotation: Boolean = false,
    selectedColor: NoteHighlightColor = NoteHighlightColor.AMBER,
    canExpandPrev: Boolean,
    canExpandNext: Boolean,
    anchorYFraction: Float,
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onToggleHighlight: () -> Unit,
    onPickColor: (NoteHighlightColor) -> Unit = {},
    onAnnotate: () -> Unit = {},
    onExpandPrev: () -> Unit,
    onExpandNext: () -> Unit,
    onExpandParagraph: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isEink = LocalEinkMode.current
    val shape = if (isPrism) prismShape(20.dp) else RoundedCornerShape(18.dp)
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val borderColor = if (isEink) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    }

    // 长按在下半屏则菜单浮在上方，上半屏则浮在下方，尽量不遮挡选中正文
    val verticalAlign = if (anchorYFraction > 0.52f) Alignment.TopCenter else Alignment.BottomCenter
    val outerPad = if (anchorYFraction > 0.52f) {
        PaddingValues(top = 18.dp, start = 16.dp, end = 16.dp)
    } else {
        PaddingValues(bottom = 28.dp, start = 16.dp, end = 16.dp)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(outerPad),
        contentAlignment = verticalAlign,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = if (isEink) fadeIn() else fadeIn() + scaleIn(initialScale = 0.92f),
            exit = if (isEink) fadeOut() else fadeOut() + scaleOut(targetScale = 0.92f),
        ) {
            Surface(
                shape = shape,
                color = surfaceColor,
                tonalElevation = if (isEink) 0.dp else 6.dp,
                shadowElevation = if (isEink) 0.dp else 10.dp,
                border = BorderStroke(if (isEink) 1.2.dp else 0.8.dp, borderColor),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 第一行：复制 · 划线 · 批注 · 卡片
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SelectionActionButton(
                            icon = Icons.Rounded.ContentCopy,
                            label = "复制",
                            onClick = onCopy,
                        )
                        SelectionActionButton(
                            icon = if (isHighlighted) Icons.Rounded.FormatUnderlined else Icons.Rounded.BorderColor,
                            label = if (isHighlighted) "取消划线" else "划线",
                            highlighted = isHighlighted,
                            onClick = onToggleHighlight,
                        )
                        SelectionActionButton(
                            icon = Icons.Rounded.EditNote,
                            label = if (hasAnnotation) "改批注" else "批注",
                            highlighted = true,
                            onClick = onAnnotate,
                        )
                        SelectionActionButton(
                            icon = Icons.Rounded.AutoAwesome,
                            label = "卡片",
                            onClick = onShare,
                        )
                    }

                    // 第二行：5 色快捷圆点（点击直接以该色划线或改色）
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 2.dp),
                    ) {
                        NoteHighlightColor.entries.forEach { c ->
                            val isCurrent = isHighlighted && selectedColor == c
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color(c.accentArgb))
                                    .border(
                                        width = if (isCurrent) 2.dp else 0.dp,
                                        color = if (isCurrent) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                        shape = CircleShape,
                                    )
                                    .clickable { onPickColor(c) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isCurrent) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = c.label,
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.width(248.dp),
                        thickness = 0.5.dp,
                        color = borderColor,
                    )

                    // 第三行：选区微调栏（单手快速扩选前一句 / 后一句 / 整段）
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SelectionAdjustChip(
                            label = "← 前扩",
                            enabled = canExpandPrev,
                            onClick = onExpandPrev,
                        )
                        SelectionAdjustChip(
                            label = "后扩 →",
                            enabled = canExpandNext,
                            onClick = onExpandNext,
                        )
                        SelectionAdjustChip(
                            label = "整段",
                            enabled = true,
                            onClick = onExpandParagraph,
                        )
                        Surface(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "取消选择",
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionActionButton(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val contentColor = if (highlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp), tint = contentColor)
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
        )
    }
}

@Composable
private fun SelectionAdjustChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = { if (enabled) onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (enabled) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
        },
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

