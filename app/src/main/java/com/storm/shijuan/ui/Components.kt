package com.storm.shijuan.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.storm.shijuan.data.Offline

/** 根据应用风格呈现通用对话框，内容与关闭行为由调用方控制。 */
@Composable
fun AdaptiveDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {},
) {
    val style = LocalAppThemeStyle.current
    val isEink = LocalEinkMode.current
    when {
        style == AppThemeStyle.MiuiX -> {
            val show = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
            top.yukonga.miuix.kmp.extra.SuperDialog(
                show = show,
                onDismissRequest = onDismissRequest,
            ) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                ) {
                    title()
                    Spacer(Modifier.height(18.dp))
                    text()
                    Spacer(Modifier.height(20.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        dismissButton()
                        confirmButton()
                    }
                }
            }
        }
        style == AppThemeStyle.Prism && !isEink -> {
            PrismDialog(
                onDismissRequest = onDismissRequest,
                title = title,
                text = text,
                confirmButton = confirmButton,
                dismissButton = dismissButton,
            )
        }
        else -> {
            AlertDialog(
                onDismissRequest = onDismissRequest,
                shape = RoundedCornerShape(24.dp),
                title = title,
                text = text,
                confirmButton = confirmButton,
                dismissButton = dismissButton,
            )
        }
    }
}

/** 通用底部表单：Prism 下采用 FlClash 浮卡式抽屉，其他主题使用标准 ModalBottomSheet。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    contentScroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    if (isPrism) {
        FlClashModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            contentScroll = contentScroll,
            content = content,
        )
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            content = content,
        )
    }
}

/** 书籍封面：无图时按书名生成一个稳定的色块底纹 */
@Composable
fun BookCover(
    cover: String,
    name: String,
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
) {
    val einkMode = LocalEinkMode.current
    val palette = listOf(
        Color(0xFF8C5A2B), Color(0xFF6B7A5A), Color(0xFF7A5560),
        Color(0xFF4F6B78), Color(0xFF8A6A3A), Color(0xFF6A5A78),
    )
    val color = if (einkMode) Color(0xFF333333) else palette[Math.abs(name.hashCode()) % palette.size]
    val shape = RoundedCornerShape(corner)
    val grayscaleFilter = remember(einkMode) {
        if (einkMode) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (einkMode) Brush.linearGradient(listOf(color, color))
                else Brush.linearGradient(listOf(color, color.copy(alpha = 0.72f)))
            )
    ) {
        if (cover.isNotBlank()) {
            val ctx = LocalContext.current
            val online = Offline.isOnline(ctx)
            val localFile = remember(cover) { CoverCache.existingFile(ctx, cover) }
            val req = remember(cover, localFile, online) {
                if (localFile != null) {
                    ImageRequest.Builder(ctx)
                        .data(localFile)
                        .build()
                } else {
                    ImageRequest.Builder(ctx)
                        .data(cover)
                        .diskCacheKey(cover)
                        .networkCachePolicy(if (online) CachePolicy.ENABLED else CachePolicy.DISABLED)
                        .build()
                }
            }
            AsyncImage(
                model = req,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                colorFilter = grayscaleFilter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(10.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = name.take(12),
                    color = Color.White.copy(alpha = 0.94f),
                    fontSize = (11 + (10 - minOf(name.length, 10)) * 0.7f).sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 16.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 进度条（细） */
@Composable
fun ThinProgress(progress: Float, modifier: Modifier = Modifier) {
    val einkMode = LocalEinkMode.current
    val target = progress.coerceIn(0f, 1f)
    val p by if (einkMode) androidx.compose.runtime.rememberUpdatedState(target) else animateFloatAsState(target, label = "p")
    val barShape = RoundedCornerShape(2.dp)
    Box(
        modifier = modifier
            .height(3.dp)
            .clip(barShape)
            .background(MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(p)
                .clip(barShape)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}

/** 空状态 */
@Composable
fun EmptyState(title: String, subtitle: String = "", action: (@Composable () -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("卷", fontSize = 44.sp, color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

/** 轻量状态文字标签（无胶囊底色） */
@Composable
fun TinyTag(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = color.copy(alpha = 0.9f),
        maxLines = 1,
    )
}
