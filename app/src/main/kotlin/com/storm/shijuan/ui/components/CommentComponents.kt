package com.storm.shijuan.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.BookComment
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.source.novel.CommentChallengeException
import com.storm.shijuan.data.source.novel.CommentRepo
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.ui.sources.CloudflareVerifyDialog
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.prismShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
 * 极简原生细分割线，适配常规主题与墨水屏。
 */
@Composable
private fun CommentHairlineDivider(modifier: Modifier = Modifier) {
    val isEink = LocalEinkMode.current
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.5.dp,
        color = if (isEink) {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        },
    )
}

/**
 * 评论头像：非墨水屏且有头像地址时使用 Coil 加载，否则显示干净的用户名首字圆形占位。
 */
@Composable
private fun CommentAvatar(
    user: String,
    avatar: String,
    size: Dp = 26.dp,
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
            fontSize = 11.sp,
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
    val shape = if (isPrism) prismShape(10.dp) else RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = if (isEink) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f)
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
                modifier = Modifier.size(15.dp),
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
 * 评论配图缩略图展示（单图自适应、多图横向滑动），兼容 4 套主题与墨水屏。
 */
@Composable
private fun CommentImageStrip(
    images: List<String>,
    onImageClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return
    val isEink = LocalEinkMode.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val shape = if (isPrism) prismShape(8.dp) else RoundedCornerShape(8.dp)
    val bgColor = if (isEink) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
    }
    val borderMod = if (isEink) {
        Modifier.border(0.75.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f), shape)
    } else {
        Modifier
    }

    if (images.size == 1) {
        Box(
            modifier = modifier
                .widthIn(min = 96.dp, max = 210.dp)
                .heightIn(min = 96.dp, max = 180.dp)
                .clip(shape)
                .background(bgColor)
                .then(borderMod)
                .clickable { onImageClick(0) },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = images[0],
                contentDescription = "评论配图",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .widthIn(min = 96.dp, max = 210.dp)
                    .heightIn(min = 96.dp, max = 180.dp),
            )
        }
    } else {
        LazyRow(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = images,
                key = { idx, url -> "cmt_img_${idx}_${url.hashCode()}" },
            ) { idx, url ->
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(shape)
                        .background(bgColor)
                        .then(borderMod)
                        .clickable { onImageClick(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        model = url,
                        contentDescription = "评论配图 ${idx + 1}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/**
 * 评论配图全屏大图预览弹窗，支持多图切换与墨水屏高对比模式。
 */
@Composable
private fun CommentImagePreviewDialog(
    images: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
) {
    if (images.isEmpty()) return
    val isEink = LocalEinkMode.current
    var currentIdx by remember(images, initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, images.lastIndex))
    }
    val bgColor = if (isEink) MaterialTheme.colorScheme.surface else Color.Black.copy(alpha = 0.92f)
    val fgColor = if (isEink) MaterialTheme.colorScheme.onSurface else Color.White

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgColor)
                .statusBarsPadding()
                .navigationBarsPadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        ) {
            AsyncImage(
                model = images[currentIdx],
                contentDescription = "评论大图 ${currentIdx + 1}",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 56.dp),
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (images.size > 1) {
                    Text(
                        text = "${currentIdx + 1} / ${images.size}",
                        fontSize = 13.sp,
                        color = fgColor,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭预览",
                        tint = fgColor,
                    )
                }
            }

            if (images.size > 1) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { if (currentIdx > 0) currentIdx-- },
                        enabled = currentIdx > 0,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = "上一张",
                            tint = if (currentIdx > 0) fgColor else fgColor.copy(alpha = 0.35f),
                        )
                    }
                    IconButton(
                        onClick = { if (currentIdx < images.lastIndex) currentIdx++ },
                        enabled = currentIdx < images.lastIndex,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "下一张",
                            tint = if (currentIdx < images.lastIndex) fgColor else fgColor.copy(alpha = 0.35f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 单条书评 / 章节评论（拾卷极简原生列表风格，无厚重外框，由外部列表以 0.5dp 细线分隔）。
 * 适配 Material 3、MiuiX、Prism 与墨水屏 4 套主题。
 */
@Composable
fun BookCommentCard(
    comment: BookComment,
    supportsReplies: Boolean,
    onOpenReplies: (BookComment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isEink = LocalEinkMode.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    var previewImageIndex by remember(comment.id, comment.images) { mutableStateOf<Int?>(null) }
    val timeText = remember(comment.timeMs) { formatCommentTime(comment.timeMs) }
    val floorText = remember(comment.floor) {
        val raw = comment.floor.trim()
        when {
            raw.isEmpty() -> ""
            raw.startsWith("#") || raw.endsWith("#") || raw.contains("楼") -> raw
            else -> "#$raw"
        }
    }
    val isForumPost = comment.content.isBlank() && comment.title.isNotBlank() && comment.images.isEmpty()
    val canOpenReplies = supportsReplies && (comment.replyCount > 0 || comment.replies.isNotEmpty() || isForumPost)
    val showFooter = comment.likes > 0 || canOpenReplies

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (isForumPost && canOpenReplies) {
                    Modifier.clickable { onOpenReplies(comment) }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        // 顶部栏：26dp 头像 + 用户名 + 作者徽章 + 楼层 + 右对齐时间
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CommentAvatar(user = comment.user, avatar = comment.avatar, size = 26.dp)
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = comment.user.ifBlank { "书友" },
                    fontSize = 13.sp,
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
                        color = if (isEink) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        },
                    ) {
                        Text(
                            text = "作者",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isEink) {
                                MaterialTheme.colorScheme.surface
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                if (floorText.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = floorText,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        maxLines = 1,
                    )
                }
            }
            if (timeText.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = timeText,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                )
            }
        }

        // 可选加粗标题
        if (comment.title.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = comment.title.trim(),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 20.sp,
            )
        }

        // 可选引用块（ESJ 等站点引用原文）
        if (comment.quote.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = if (isPrism) prismShape(6.dp) else RoundedCornerShape(6.dp),
                color = if (isEink) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.35f)
                },
                border = if (isEink) {
                    BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f))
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
                            .width(2.5.dp)
                            .fillMaxHeight()
                            .background(
                                if (isEink) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                            ),
                    )
                    Text(
                        text = comment.quote.trim(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 19.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }

        // 舒适行距正文
        if (comment.content.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = comment.content.trim(),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 22.sp,
            )
        }

        // 评论配图（章评 / 楼中楼回复 / QQ 阅读书评）
        if (comment.images.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            CommentImageStrip(
                images = comment.images,
                onImageClick = { idx -> previewImageIndex = idx },
            )
        }

        // 轻底色圆角内嵌回复预览（最多展示 2 条）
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
                shape = if (isPrism) prismShape(8.dp) else RoundedCornerShape(8.dp),
                color = if (isEink) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
                },
                border = if (isEink) {
                    BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f))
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
                        val replyText = reply.content.trim()
                        val imageTag = when {
                            reply.images.size > 1 -> "[图片×${reply.images.size}]"
                            reply.images.size == 1 -> "[图片]"
                            else -> ""
                        }
                        val annotated = buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = userNameColor)) {
                                append(reply.user.ifBlank { "书友" })
                            }
                            append("：")
                            if (replyText.isNotEmpty()) append(replyText)
                            if (imageTag.isNotEmpty()) {
                                if (replyText.isNotEmpty()) append(" ")
                                withStyle(SpanStyle(color = userNameColor)) {
                                    append(imageTag)
                                }
                            }
                        }
                        Text(
                            text = annotated,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                            lineHeight = 18.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 紧凑低饱和度底部栏（点赞数 + 查看全部 N 条回复 ›）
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
                            modifier = Modifier.size(13.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = comment.likes.toString(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                    }
                }
                if (canOpenReplies) {
                    val replyLabel = when {
                        isForumPost && comment.replyCount > 0 -> "查看正文与 ${comment.replyCount} 条回复 ›"
                        isForumPost -> "查看正文 ›"
                        comment.replyCount > 0 -> "查看全部 ${comment.replyCount} 条回复 ›"
                        else -> "查看回复 ›"
                    }
                    Text(
                        text = replyLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isEink) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onOpenReplies(comment) }
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }

    val activePreviewIdx = previewImageIndex
    if (activePreviewIdx != null && comment.images.isNotEmpty()) {
        CommentImagePreviewDialog(
            images = comment.images,
            initialIndex = activePreviewIdx,
            onDismiss = { previewImageIndex = null },
        )
    }
}

/**
 * 书籍详情页右侧滑出书评抽屉：
 * - 首次展开时懒加载书评，支持手动刷新与分页「加载更多」。
 * - 采用极简原生列表风格与 0.5dp 细分割线，适配 4 套主题。
 */
@Composable
fun BookCommentsSideDrawer(
    book: Book,
    store: Store,
    isOpen: Boolean,
    openFraction: Float,
    drawerWidth: Dp,
    drawerWidthPx: Float,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isEink = LocalEinkMode.current
    val scope = rememberCoroutineScope()
    val supportsReplies = remember(book.sourceId) { CommentRepo.supportsReplies(book.sourceId) }

    var comments by remember(book.url, book.sourceId) { mutableStateOf<List<BookComment>>(emptyList()) }
    var totalCount by remember(book.url, book.sourceId) { mutableIntStateOf(0) }
    var nextCursor by remember(book.url, book.sourceId) { mutableStateOf("") }
    var hasMore by remember(book.url, book.sourceId) { mutableStateOf(false) }
    var notice by remember(book.url, book.sourceId) { mutableStateOf("") }
    var loading by remember(book.url, book.sourceId) { mutableStateOf(false) }
    var loadingMore by remember(book.url, book.sourceId) { mutableStateOf(false) }
    var error by remember(book.url, book.sourceId) { mutableStateOf("") }
    var challengeTarget by remember(book.url, book.sourceId) { mutableStateOf<CommentChallengeException?>(null) }
    var showVerifyDialog by remember(book.url, book.sourceId) { mutableStateOf(false) }
    var loadedOnce by remember(book.url, book.sourceId) { mutableStateOf(false) }
    var activeReplyComment by remember(book.url, book.sourceId) { mutableStateOf<BookComment?>(null) }
    var loadJob by remember(book.url, book.sourceId) { mutableStateOf<Job?>(null) }

    fun loadBookComments(cursor: String = "", append: Boolean = false, forceRefresh: Boolean = false) {
        val targetBook = book
        if (!append) loadJob?.cancel()
        loadJob = scope.launch {
            if (append) {
                loadingMore = true
            } else {
                loading = true
                error = ""
                challengeTarget = null
            }
            val result = withContext(Dispatchers.IO) {
                CommentRepo.getBookComments(
                    book = targetBook,
                    cursor = cursor,
                    forceRefresh = forceRefresh,
                    store = store,
                )
            }
            if (book.url != targetBook.url || book.sourceId != targetBook.sourceId) return@launch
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
                challengeTarget = null
                loadedOnce = true
            }.onFailure { err ->
                if (!append) {
                    error = err.message?.takeIf { it.isNotBlank() } ?: "书评加载失败"
                    challengeTarget = err as? CommentChallengeException
                }
                loadedOnce = true
            }
            loading = false
            loadingMore = false
        }
    }

    DisposableEffect(book.url, book.sourceId) {
        onDispose { loadJob?.cancel() }
    }

    LaunchedEffect(isOpen, book.url, book.sourceId) {
        if (isOpen && !loadedOnce && !loading) {
            loadBookComments(cursor = "", append = false, forceRefresh = false)
        }
    }

    val clampedFraction = openFraction.coerceIn(0f, 1f)
    if (clampedFraction > 0.001f || isOpen) {
        val scrimAlpha = if (isEink) 0.16f * clampedFraction else 0.42f * clampedFraction
        Box(modifier = modifier.fillMaxSize()) {
            // 半透明遮罩（点击关闭抽屉）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
            )

            // 右侧滑出书评面板
            Surface(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(drawerWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        translationX = (1f - clampedFraction) * drawerWidthPx
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = if (isEink) {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f))
                } else {
                    null
                },
                shadowElevation = if (isEink) 0.dp else 12.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    // 顶部栏：书评标题 + 总数 + 刷新 + 关闭
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "书评",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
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
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = { loadBookComments(cursor = "", append = false, forceRefresh = true) },
                            enabled = !loading,
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新书评")
                        }
                        IconButton(onClick = onClose) {
                            Icon(Icons.Rounded.Close, contentDescription = "关闭书评")
                        }
                    }

                    CommentHairlineDivider()

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        if (notice.isNotBlank()) {
                            item(key = "drawer_comments_notice") {
                                CommentNoticeBanner(
                                    notice = notice,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }

                        when {
                            loading && comments.isEmpty() -> {
                                item(key = "drawer_comments_loading") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 36.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        SlimLoadingIndicator(message = "正在加载书评…", size = 76.dp)
                                    }
                                }
                            }
                            error.isNotBlank() && comments.isEmpty() -> {
                                item(key = "drawer_comments_error") {
                                    EmptyState(
                                        title = if (challengeTarget != null) "需要安全验证" else "书评没加载出来",
                                        subtitle = error,
                                        action = {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (challengeTarget != null) {
                                                    Button(onClick = { showVerifyDialog = true }) {
                                                        Text("安全验证")
                                                    }
                                                    OutlinedButton(onClick = { loadBookComments(cursor = "", append = false, forceRefresh = true) }) {
                                                        Text("重试")
                                                    }
                                                } else {
                                                    Button(onClick = { loadBookComments(cursor = "", append = false, forceRefresh = true) }) {
                                                        Text("重试")
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                            loadedOnce && comments.isEmpty() -> {
                                item(key = "drawer_comments_empty") {
                                    EmptyState(
                                        title = "暂无书评",
                                        subtitle = if (notice.isNotBlank()) notice else "这本书目前还没有书评，点击刷新试试",
                                    )
                                }
                            }
                            else -> {
                                itemsIndexed(
                                    items = comments,
                                    key = { idx, item -> "drawer_comment_${idx}_${item.id}" },
                                ) { idx, comment ->
                                    BookCommentCard(
                                        comment = comment,
                                        supportsReplies = supportsReplies,
                                        onOpenReplies = { activeReplyComment = it },
                                    )
                                    if (idx < comments.lastIndex) {
                                        CommentHairlineDivider(Modifier.padding(horizontal = 16.dp))
                                    }
                                }
                                if (hasMore) {
                                    item(key = "drawer_comments_load_more") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            OutlinedButton(
                                                onClick = { loadBookComments(cursor = nextCursor, append = true) },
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
        }
    }

    val verifyChallenge = challengeTarget
    if (showVerifyDialog && verifyChallenge != null) {
        CloudflareVerifyDialog(
            url = verifyChallenge.verifyUrl,
            sourceName = verifyChallenge.sourceName,
            store = store,
            onDismiss = { showVerifyDialog = false },
            onVerified = {
                showVerifyDialog = false
                loadBookComments(cursor = "", append = false, forceRefresh = true)
            },
        )
    }

    val replyTarget = activeReplyComment
    if (replyTarget != null) {
        CommentRepliesBottomSheet(
            sourceId = book.sourceId,
            book = book,
            parentComment = replyTarget,
            store = store,
            onDismiss = { activeReplyComment = null },
        )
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
    store: Store? = null,
    onDismiss: () -> Unit,
) {
    val isEink = LocalEinkMode.current
    val isPrismSheet = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val scope = rememberCoroutineScope()
    val targetBook = remember(sourceId, book) {
        if (sourceId.isNotBlank() && book.sourceId != sourceId) book.copy(sourceId = sourceId) else book
    }
    val isForumThread = remember(parentComment.id, parentComment.content, parentComment.title) {
        parentComment.content.isBlank() && parentComment.title.isNotBlank()
    }

    var resolvedParent by remember(parentComment.id, sourceId) { mutableStateOf(parentComment) }
    var replies by remember(parentComment.id, sourceId) { mutableStateOf<List<BookComment>>(emptyList()) }
    var totalCount by remember(parentComment.id, sourceId) { mutableIntStateOf(parentComment.replyCount) }
    var nextCursor by remember(parentComment.id, sourceId) { mutableStateOf("") }
    var hasMore by remember(parentComment.id, sourceId) { mutableStateOf(false) }
    var notice by remember(parentComment.id, sourceId) { mutableStateOf("") }
    var loading by remember(parentComment.id, sourceId) { mutableStateOf(true) }
    var loadingMore by remember(parentComment.id, sourceId) { mutableStateOf(false) }
    var error by remember(parentComment.id, sourceId) { mutableStateOf("") }
    var challengeTarget by remember(parentComment.id, sourceId) { mutableStateOf<CommentChallengeException?>(null) }
    var showVerifyDialog by remember(parentComment.id, sourceId) { mutableStateOf(false) }

    fun loadReplies(cursor: String = "", append: Boolean = false, forceRefresh: Boolean = false) {
        scope.launch {
            if (append) {
                loadingMore = true
            } else {
                loading = true
                error = ""
                challengeTarget = null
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
                var incoming = page.comments
                var pageNotice = page.notice
                if (!append && isForumThread && incoming.firstOrNull()?.floor == "1#") {
                    val mainPost = incoming.first()
                    resolvedParent = parentComment.copy(
                        user = parentComment.user.ifBlank { mainPost.user },
                        avatar = parentComment.avatar.ifBlank { mainPost.avatar },
                        title = parentComment.title.ifBlank { mainPost.title },
                        content = mainPost.content,
                        timeMs = if (mainPost.timeMs > 0L) mainPost.timeMs else parentComment.timeMs,
                        floor = mainPost.floor,
                    )
                    incoming = incoming.drop(1)
                }
                if (!append && incoming.isEmpty() && parentComment.replies.isNotEmpty()) {
                    incoming = parentComment.replies
                    if (parentComment.replyCount > parentComment.replies.size && pageNotice.isBlank()) {
                        pageNotice = "当前书评仅支持展示前 ${parentComment.replies.size} 条精选回复"
                    }
                }
                replies = if (append) {
                    (replies + incoming).distinctBy { "${it.id}_${it.timeMs}_${it.content.hashCode()}" }
                } else {
                    incoming
                }
                if (page.totalCount > 0) totalCount = page.totalCount
                nextCursor = page.nextCursor
                hasMore = page.hasMore && page.nextCursor.isNotBlank()
                notice = pageNotice
                error = ""
                challengeTarget = null
            }.onFailure { err ->
                if (!append) {
                    error = err.message?.takeIf { it.isNotBlank() } ?: "回复加载失败"
                    challengeTarget = err as? CommentChallengeException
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
                    .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sheetTitle = when {
                    isForumThread && totalCount > 0 -> "书评详情 ($totalCount)"
                    isForumThread -> "书评详情"
                    totalCount > 0 -> "回复 ($totalCount)"
                    else -> "评论回复"
                }
                Text(
                    text = sheetTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }

            CommentHairlineDivider()

            LazyColumn(
                modifier = Modifier.weight(1f),
                userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                item(key = "parent_comment") {
                    BookCommentCard(
                        comment = resolvedParent.copy(replies = emptyList()),
                        supportsReplies = false,
                        onOpenReplies = {},
                    )
                }

                item(key = "replies_divider") {
                    if (isEink) {
                        CommentHairlineDivider()
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainerLow),
                        )
                    }
                }

                if (notice.isNotBlank()) {
                    item(key = "replies_notice") {
                        CommentNoticeBanner(
                            notice = notice,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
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
                                        text = if (isForumThread) "正在加载正文与回复…" else "正在加载回复…",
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
                                title = if (challengeTarget != null) "需要安全验证" else "回复加载失败",
                                subtitle = error,
                                action = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (challengeTarget != null && store != null) {
                                            Button(onClick = { showVerifyDialog = true }) {
                                                Text("安全验证")
                                            }
                                            OutlinedButton(onClick = { loadReplies(forceRefresh = true) }) {
                                                Text("重试")
                                            }
                                        } else {
                                            Button(onClick = { loadReplies(forceRefresh = true) }) {
                                                Text("重试")
                                            }
                                        }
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
                        ) { idx, reply ->
                            BookCommentCard(
                                comment = reply,
                                supportsReplies = false,
                                onOpenReplies = {},
                            )
                            if (idx < replies.lastIndex) {
                                CommentHairlineDivider(Modifier.padding(horizontal = 16.dp))
                            }
                        }
                        if (hasMore) {
                            item(key = "replies_load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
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

    val verifyChallenge = challengeTarget
    if (showVerifyDialog && verifyChallenge != null && store != null) {
        CloudflareVerifyDialog(
            url = verifyChallenge.verifyUrl,
            sourceName = verifyChallenge.sourceName,
            store = store,
            onDismiss = { showVerifyDialog = false },
            onVerified = {
                showVerifyDialog = false
                loadReplies(cursor = "", append = false, forceRefresh = true)
            },
        )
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
                    .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 6.dp),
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

            CommentHairlineDivider()

            LazyColumn(
                modifier = Modifier.weight(1f),
                userScrollEnabled = LocalFlClashSheetScrollEnabled.current,
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                if (notice.isNotBlank()) {
                    item(key = "chapter_comments_notice") {
                        CommentNoticeBanner(
                            notice = notice,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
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
                        ) { idx, comment ->
                            BookCommentCard(
                                comment = comment,
                                supportsReplies = supportsReplies,
                                onOpenReplies = { activeReplyComment = it },
                            )
                            if (idx < comments.lastIndex) {
                                CommentHairlineDivider(Modifier.padding(horizontal = 16.dp))
                            }
                        }
                        if (hasMore) {
                            item(key = "chapter_comments_load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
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
