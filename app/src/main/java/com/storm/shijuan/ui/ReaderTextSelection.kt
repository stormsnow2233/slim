package com.storm.shijuan.ui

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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

    fun isAlreadyHighlighted(selected: String, highlights: List<String>): Boolean {
        val norm = selected.trim()
        if (norm.isBlank()) return false
        return highlights.any { h ->
            val t = h.trim()
            t.isNotBlank() && (t == norm || t.contains(norm) || norm.contains(t))
        }
    }

    /** 为 Android Canvas / StaticLayout 构建带划线与选区高亮的 Spannable */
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

    /** 为 Compose 滚动阅读模式的 Text 构建带划线与选区高亮的 AnnotatedString */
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
}

/**
 * 长按正文弹出的悬浮文本操作菜单：
 * - 第一行：复制 / 分享（直达书摘卡片） / 划线（或取消划线）
 * - 第二行：← 前扩 / 后扩 → / 整段 / 关闭
 */
@Composable
fun ReaderSelectionMenu(
    visible: Boolean,
    isHighlighted: Boolean,
    canExpandPrev: Boolean,
    canExpandNext: Boolean,
    anchorYFraction: Float,
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onToggleHighlight: () -> Unit,
    onExpandPrev: () -> Unit,
    onExpandNext: () -> Unit,
    onExpandParagraph: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val shape = if (isPrism) prismShape(20.dp) else RoundedCornerShape(18.dp)
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)

    // 长按在下半屏则菜单浮在上方，上半屏则浮在下方，尽量不遮挡选中正文
    val verticalAlign = if (anchorYFraction > 0.52f) Alignment.TopCenter else Alignment.BottomCenter
    val outerPad = if (anchorYFraction > 0.52f) {
        PaddingValues(top = 18.dp, start = 20.dp, end = 20.dp)
    } else {
        PaddingValues(bottom = 28.dp, start = 20.dp, end = 20.dp)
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
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f),
        ) {
            Surface(
                shape = shape,
                color = surfaceColor,
                tonalElevation = 6.dp,
                shadowElevation = 10.dp,
                border = BorderStroke(0.8.dp, borderColor),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 主操作栏：复制 · 分享 · 划线
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SelectionActionButton(
                            icon = Icons.Rounded.ContentCopy,
                            label = "复制",
                            onClick = onCopy,
                        )
                        SelectionActionButton(
                            icon = Icons.Rounded.Share,
                            label = "分享",
                            highlighted = true,
                            onClick = onShare,
                        )
                        SelectionActionButton(
                            icon = if (isHighlighted) Icons.Rounded.FormatUnderlined else Icons.Rounded.BorderColor,
                            label = if (isHighlighted) "取消划线" else "划线",
                            highlighted = isHighlighted,
                            onClick = onToggleHighlight,
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.width(220.dp),
                        thickness = 0.5.dp,
                        color = borderColor,
                    )

                    // 选区微调栏：单手快速扩选前一句 / 后一句 / 整段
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
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp), tint = contentColor)
        Text(
            text = label,
            fontSize = 12.sp,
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
