package com.storm.shijuan.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ThumbUpOffAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.BookComment
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.source.novel.CommentRepo
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.prismShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60L * MINUTE_MS
private const val DAY_MS = 24L * HOUR_MS
private const val WEEK_MS = 7L * DAY_MS

/**
 * 将评论时间戳格式化为易读的相对时间或日期字符串。
 * 每次在函数内部创建 `SimpleDateFormat`，避免静态共享实例的线程安全问题。
 */
fun formatCommentTime(timeMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timeMs <= 0L) return ""
    val diff = (nowMs - timeMs).coerceAtLeast(0L)
    return when {
        diff < MINUTE_MS -> "刚刚"
        diff < HOUR_MS -> "${diff / MINUTE_MS}分钟前"
        diff < DAY_MS -> "${diff / HOUR_MS}小时前"
        diff < WEEK_MS -> "${diff / DAY_MS}天前"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(timeMs))
    }
}

/**
 * 评论头像：非墨水屏且有头像地址时使用 Coil 加载，否则显示干净的用户名首字圆形占位。
 */
@Composable
private fun CommentAvatar(
    user: String,
    avatar: String,
    size: Dp = 28.dp,
) {
    val isEink = LocalEinkMode.current
    val initial = remember(user) {
        user.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "读"
    }
    val bgColor = if (isEink) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
    }
    val fgColor = if (isEink) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val borderMod = if (isEink) {
        Modifier.border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), CircleShape)
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor)
            .then(borderMod),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fgColor,
        )
        if (avatar.isNotBlank() && !isEink) {
            AsyncImage(
                model = avatar,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape),
            )
        }
    }
}

/**
 * 评论区提示横幅（如站方维护公告、仅展示首页等提示）。
 */
@Composable
fun CommentNoticeBanner(
    notice: String,
    modifier: Modifier = Modifier,
) {
    if (notice.isBlank()) return
    val isEink = LocalEinkMode.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = if (isEink) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        },
        border = if (isEink) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
        } else {
            null
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (isEink) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = if (isEink) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSecondaryContainer,
                lineHeight = 18.sp,
            )
        }
    }
}

/**
 * 单条书评 / 章节评论卡片，适配 Material 3、MiuiX、Prism 与墨水屏 4 套主题。
 */
@Composable
fun BookCommentCard(
    comment: BookComment,
    supportsReplies: Boolean,
    onOpenReplies: (BookComment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isEink = LocalEinkMode.current
    val style = LocalAppThemeStyle.current
    val isMiuix = style == AppThemeStyle.MiuiX && !isEink
    val isPrism = style == AppThemeStyle.Prism && !isEink

    val cardBody: @Composable () -> Unit = {
        BookCommentCardBody(
            comment = comment,
            supportsReplies = supportsReplies,
            onOpenReplies = onOpenReplies,
        )
    }

    when {
        isEink -> {
            Surface(
                modifier = modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f)),
            ) {
                Box(Modifier.padding(14.dp)) { cardBody() }
            }
        }
        isMiuix -> {
            MiuixCard(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
            ) {
                Box(Modifier.padding(14.dp)) { cardBody() }
            }
        }
        isPrism -> {
            Surface(
                modifier = modifier.fillMaxWidth(),
                shape = prismShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            ) {
                Box(Modifier.padding(14.dp)) { cardBody() }
            }
        }
        else -> {
            Surface(
                modifier = modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f),
            ) {
                Box(Modifier.padding(14.dp)) { cardBody() }
            }
        }
    }
}

@Composable
private fun BookCommentCardBody(
    comment: BookComment,
    supportsReplies: Boolean,
    onOpenReplies: (BookComment) -> Unit,
) {
    val isEink = LocalEinkMode.current
    val timeText = remember(comment.timeMs) { formatCommentTime(comment.timeMs) }
    val floorText = remember(comment.floor) {
        val raw = comment.floor.trim()
        when {
            raw.isEmpty() -> ""
            raw.startsWith("#") || raw.contains("楼") -> raw
            else -> "#$raw"
        }
    }
    val canOpenReplies = supportsReplies && (comment.replyCount > 0 || comment.replies.isNotEmpty())
    val showFooter = comment.likes > 0 || canOpenReplies

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶部栏：头像 + 用户名 + 作者徽章 + 楼层 + 时间
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CommentAvatar(user = comment.user, avatar = comment.avatar, size = 28.dp)
            Spacer(Modifier.width(9.dp))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = comment.user.ifBlank { "书友" },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (comment.isAuthor) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isEink) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    ) {
                        Text(
                            text = "作者",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isEink) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                if (floorText.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = floorText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (timeText.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        // 可选标题
        if (comment.title.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = comment.title.trim(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 20.sp,
            )
        }

        // 可选引用块
        if (comment.quote.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = if (isEink) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                },
                border = if (isEink) {
                    BorderStroke(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f))
                } else {
                    null
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .background(
                                if (isEink) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.primary,
                            ),
                    )
                    Text(
                        text = comment.quote.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 19.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }

        // 正文内容
        if (comment.content.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = comment.content.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 22.sp,
            )
        }

        // 内嵌回复预览（最多展示 2 条）
        if (comment.replies.isNotEmpty()) {
            val previewReplies = remember(comment.replies) { comment.replies.take(2) }
            Spacer(Modifier.height(9.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (canOpenReplies) {
                            Modifier.clickable { onOpenReplies(comment) }
                        } else {
                            Modifier
                        },
                    ),
                shape = RoundedCornerShape(10.dp),
                color = if (isEink) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                },
                border = if (isEink) {
                    BorderStroke(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f))
                } else {
                    null
                },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    previewReplies.forEach { reply ->
                        val userNameColor = if (isEink) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        val annotated = buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = userNameColor)) {
                                append(reply.user.ifBlank { "书友" })
                            }
                            append("：")
                            append(reply.content.trim())
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 18.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 底部互动栏：点赞数 / 回复入口
        if (showFooter) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (comment.likes > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.ThumbUpOffAlt,
                            contentDescription = "点赞",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = comment.likes.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (canOpenReplies) {
                    val replyLabel = if (comment.replyCount > 0) "${comment.replyCount} 条回复" else "查看回复"
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isEink) {
                            MaterialTheme.colorScheme.surface
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                        },
                        border = if (isEink) {
                            BorderStroke(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
                        } else {
                            null
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onOpenReplies(comment) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChatBubbleOutline,
                                contentDescription = "回复",
                                modifier = Modifier.size(14.dp),
                                tint = if (isEink) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = replyLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = if (isEink) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 楼中楼回复底部弹窗：顶部展示父评论，下方分页加载回复列表。
 */
@Composable
fun CommentRepliesBottomSheet(
    sourceId: String,
    book: Book,
    parentComment: BookComment,
    onDismiss: () -> Unit,
) {
    val isEink = LocalEinkMode.current
    val isPrismSheet = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val scope = rememberCoroutineScope()
    val targetBook = remember(sourceId, book) {
        if (sourceId.isNotBlank() && book.sourceId != sourceId) book.copy(sourceId = sourceId) else book
    }

    var replies by remember(parentComment.id, sourceId) { mutableStateOf<List<BookComment>>(emptyList()) }
    var totalCount by remember(parentComment.id, sourceId) { mutableIntStateOf(parentComment.replyCount) }
    var nextCursor by remember(parentComment.id, sourceId) { mutableStateOf("") }
    var hasMore by remember(parentComment.id, sourceId) { mutableStateOf(false) }
    var notice by remember(parentComment.id, sourceId) { mutableStateOf("") }
    var loading by remember(parentComment.id, sourceId) { mutableStateOf(true) }
    var loadingMore by remember(parentComment.id, sourceId) { mutableStateOf(false) }
    var error by remember(parentComment.id, sourceId) { mutableStateOf("") }

    fun loadReplies(cursor: String = "", append: Boolean = false, forceRefresh: Boolean = false) {
        scope.launch {
            if (append) {
                loadingMore = true
            } else {
                loading = true
                error = ""
            }
            val result = withContext(Dispatchers.IO) {
                CommentRepo.getReplies(
                    book = targetBook,
                    commentId = parentComment.id,
                    cursor = cursor,
                    forceRefresh = forceRefresh,
                )
            }
            result.onSuccess { page ->
                replies = if (append) {
                    (replies + page.comments).distinctBy { "${it.id}_${it.timeMs}_${it.content.hashCode()}" }
                } else {
                    page.comments
                }
                if (page.totalCount > 0) totalCount = page.totalCount
                nextCursor = page.nextCursor
                hasMore = page.hasMore && page.nextCursor.isNotBlank()
                notice = page.notice
                error = ""
            }.onFailure { err ->
                if (!append) {
                    error = err.message?.takeIf { it.isNotBlank() } ?: "回复加载失败"
                }
            }
            loading = false
            loadingMore = false
        }
    }

    LaunchedEffect(parentComment.id, sourceId) {
        loadReplies(cursor = "", append = false, forceRefresh = false)
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        contentScroll = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (isPrismSheet) 1f else 0.82f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (totalCount > 0) "回复 ($totalCount)" else "评论回复",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "parent_comment") {
                    BookCommentCard(
                        comment = parentComment.copy(replies = emptyList()),
                        supportsReplies = false,
                        onOpenReplies = {},
                    )
                }

                item(key = "replies_divider") {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }

                if (notice.isNotBlank()) {
                    item(key = "replies_notice") {
                        CommentNoticeBanner(notice = notice)
                    }
                }

                when {
                    loading -> {
                        item(key = "replies_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "正在加载回复…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    error.isNotBlank() && replies.isEmpty() -> {
                        item(key = "replies_error") {
                            EmptyState(
                                title = "回复加载失败",
                                subtitle = error,
                                action = {
                                    Button(onClick = { loadReplies(forceRefresh = true) }) {
                                        Text("重试")
                                    }
                                },
                            )
                        }
                    }
                    replies.isEmpty() -> {
                        item(key = "replies_empty") {
                            EmptyState(
                                title = "暂无更多回复",
                                subtitle = "这条评论下还没有其他回复",
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(
                            items = replies,
                            key = { idx, item -> "reply_${idx}_${item.id}" },
                        ) { _, reply ->
                            BookCommentCard(
                                comment = reply,
                                supportsReplies = false,
                                onOpenReplies = {},
                            )
                        }
                        if (hasMore) {
                            item(key = "replies_load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    OutlinedButton(
                                        onClick = { loadReplies(cursor = nextCursor, append = true) },
                                        enabled = !loadingMore,
                                    ) {
                                        if (loadingMore) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(if (loadingMore) "加载中…" else "加载更多回复")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 阅读器内「本章评论」底部弹窗：支持刷新、分页加载，以及二级打开楼中楼回复。
 */
@Composable
fun ChapterCommentsBottomSheet(
    book: Book,
    chapter: Chapter,
    store: Store,
    onDismiss: () -> Unit,
) {
    val isEink = LocalEinkMode.current
    val isPrismSheet = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val scope = rememberCoroutineScope()
    val supportsReplies = remember(book.sourceId) { CommentRepo.supportsReplies(book.sourceId) }

    var comments by remember(book.url, chapter.url) { mutableStateOf<List<BookComment>>(emptyList()) }
    var totalCount by remember(book.url, chapter.url) { mutableIntStateOf(0) }
    var nextCursor by remember(book.url, chapter.url) { mutableStateOf("") }
    var hasMore by remember(book.url, chapter.url) { mutableStateOf(false) }
    var notice by remember(book.url, chapter.url) { mutableStateOf("") }
    var loading by remember(book.url, chapter.url) { mutableStateOf(true) }
    var loadingMore by remember(book.url, chapter.url) { mutableStateOf(false) }
    var error by remember(book.url, chapter.url) { mutableStateOf("") }
    var activeReplyComment by remember(book.url, chapter.url) { mutableStateOf<BookComment?>(null) }

    fun loadChapterComments(cursor: String = "", append: Boolean = false, forceRefresh: Boolean = false) {
        scope.launch {
            if (append) {
                loadingMore = true
            } else {
                loading = true
                error = ""
            }
            val result = withContext(Dispatchers.IO) {
                CommentRepo.getChapterComments(
                    book = book,
                    chapter = chapter,
                    cursor = cursor,
                    forceRefresh = forceRefresh,
                    store = store,
                )
            }
            result.onSuccess { page ->
                comments = if (append) {
                    (comments + page.comments).distinctBy { "${it.id}_${it.timeMs}_${it.content.hashCode()}" }
                } else {
                    page.comments
                }
                if (page.totalCount > 0) totalCount = page.totalCount
                nextCursor = page.nextCursor
                hasMore = page.hasMore && page.nextCursor.isNotBlank()
                notice = page.notice
                error = ""
            }.onFailure { err ->
                if (!append) {
                    error = err.message?.takeIf { it.isNotBlank() } ?: "本章评论加载失败"
                }
            }
            loading = false
            loadingMore = false
        }
    }

    LaunchedEffect(book.url, chapter.url) {
        loadChapterComments(cursor = "", append = false, forceRefresh = false)
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        contentScroll = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (isPrismSheet) 1f else 0.86f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "本章评论",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val shownCount = if (totalCount > 0) totalCount else comments.size
                        if (shownCount > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "$shownCount 条",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (chapter.name.isNotBlank()) {
                        Text(
                            text = chapter.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = { loadChapterComments(cursor = "", append = false, forceRefresh = true) },
                    enabled = !loading,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新评论")
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            LazyColumn(
                modifier = Modifier.weight(1f),
                userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (notice.isNotBlank()) {
                    item(key = "chapter_comments_notice") {
                        CommentNoticeBanner(notice = notice)
                    }
                }

                when {
                    loading -> {
                        item(key = "chapter_comments_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                SlimLoadingIndicator(message = "正在加载本章评论…", size = 72.dp)
                            }
                        }
                    }
                    error.isNotBlank() && comments.isEmpty() -> {
                        item(key = "chapter_comments_error") {
                            EmptyState(
                                title = "本章评论加载失败",
                                subtitle = error,
                                action = {
                                    Button(onClick = { loadChapterComments(forceRefresh = true) }) {
                                        Text("重试")
                                    }
                                },
                            )
                        }
                    }
                    comments.isEmpty() -> {
                        item(key = "chapter_comments_empty") {
                            EmptyState(
                                title = "本章暂无评论",
                                subtitle = "换一章看看，或稍后点击右上角刷新",
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(
                            items = comments,
                            key = { idx, item -> "ch_comment_${idx}_${item.id}" },
                        ) { _, comment ->
                            BookCommentCard(
                                comment = comment,
                                supportsReplies = supportsReplies,
                                onOpenReplies = { activeReplyComment = it },
                            )
                        }
                        if (hasMore) {
                            item(key = "chapter_comments_load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    OutlinedButton(
                                        onClick = { loadChapterComments(cursor = nextCursor, append = true) },
                                        enabled = !loadingMore,
                                    ) {
                                        if (loadingMore) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(if (loadingMore) "加载中…" else "加载更多")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val replyTarget = activeReplyComment
    if (replyTarget != null) {
        CommentRepliesBottomSheet(
            sourceId = book.sourceId,
            book = book,
            parentComment = replyTarget,
            onDismiss = { activeReplyComment = null },
        )
    }
}
