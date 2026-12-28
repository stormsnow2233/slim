package com.storm.shijuan.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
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
import com.storm.shijuan.data.network.Offline
import com.storm.shijuan.ui.CoverCache
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.LocalMascotEnabled
import com.storm.shijuan.ui.theme.prismShape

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

/** 书籍封面：无图时按书名生成一个稳定的色块底纹；已读完时附加香槟金边框与徽章 */
@Composable
fun BookCover(
    cover: String,
    name: String,
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
    finished: Boolean = false,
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
    val finishedBorderModifier = if (finished) {
        val borderBrush = if (einkMode) {
            Brush.linearGradient(listOf(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurface))
        } else {
            Brush.linearGradient(
                listOf(
                    Color(0xFFF6D365),
                    Color(0xFFD49B35),
                    Color(0xFFF2C85B),
                ),
            )
        }
        Modifier.border(width = 2.4.dp, brush = borderBrush, shape = shape)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (einkMode) Brush.linearGradient(listOf(color, color))
                else Brush.linearGradient(listOf(color, color.copy(alpha = 0.72f)))
            )
            .then(finishedBorderModifier)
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

        if (finished) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(
                        color = if (einkMode) MaterialTheme.colorScheme.onSurface else Color(0xE6C98F28),
                        shape = RoundedCornerShape(999.dp),
                    )
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            ) {
                Text(
                    text = "已读完",
                    color = if (einkMode) MaterialTheme.colorScheme.surface else Color.White,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Apple Books 风格的「标记已读完 / 设定读完日期」弹窗（支持今天/昨天/系统日历任意选日）。 */
@Composable
fun FinishedDateDialog(
    title: String,
    initialDate: String,
    alreadyFinished: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    onUnmark: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val today = remember { com.storm.shijuan.data.storage.ReadingStatsStore.todayKey() }
    val yesterday = remember {
        val cal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
        com.storm.shijuan.data.storage.ReadingStatsStore.formatDateKey(
            cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }
    var selectedDate by remember(initialDate) {
        mutableStateOf(initialDate.trim().ifBlank { today })
    }

    fun openSystemDatePicker() {
        val parts = selectedDate.split("-")
        val cal = java.util.Calendar.getInstance()
        val y = parts.getOrNull(0)?.toIntOrNull() ?: cal.get(java.util.Calendar.YEAR)
        val m = ((parts.getOrNull(1)?.toIntOrNull() ?: (cal.get(java.util.Calendar.MONTH) + 1)) - 1).coerceIn(0, 11)
        val d = (parts.getOrNull(2)?.toIntOrNull() ?: cal.get(java.util.Calendar.DAY_OF_MONTH)).coerceIn(1, 31)
        android.app.DatePickerDialog(
            ctx,
            { _, pickedY, pickedM, pickedD ->
                selectedDate = com.storm.shijuan.data.storage.ReadingStatsStore.formatDateKey(pickedY, pickedM + 1, pickedD)
            },
            y,
            m,
            d,
        ).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (alreadyFinished) "编辑读完日期" else "标记为已读完") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "《$title》",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "读完日期：$selectedDate",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedDate == today,
                        onClick = { selectedDate = today },
                        label = { Text("今天", fontSize = 12.sp) },
                    )
                    FilterChip(
                        selected = selectedDate == yesterday,
                        onClick = { selectedDate = yesterday },
                        label = { Text("昨天", fontSize = 12.sp) },
                    )
                    FilterChip(
                        selected = selectedDate != today && selectedDate != yesterday,
                        onClick = { openSystemDatePicker() },
                        label = { Text("选日期", fontSize = 12.sp) },
                    )
                }
                if (alreadyFinished && onUnmark != null) {
                    Spacer(Modifier.height(2.dp))
                    OutlinedButton(
                        onClick = {
                            onUnmark()
                            onDismiss()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("取消已读完标记", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(selectedDate)
                    onDismiss()
                },
            ) {
                Text("保存日期")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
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
        if (LocalMascotEnabled.current) {
            SlimEmptyCompanion(size = 132.dp)
            Spacer(Modifier.height(10.dp))
        } else {
            Text("卷", fontSize = 44.sp, color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(14.dp))
        }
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

/** 通用剪贴板复制工具（替代已废弃的 LocalClipboardManager） */
fun copyTextToClipboard(
    context: android.content.Context,
    text: String,
    label: String = "拾卷",
) {
    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    cm?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
}

/** 通用圆角卡片容器（Prism 下使用 FlClash 卡片表面色，其余主题使用柔和描边卡片） */
@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && onClick != null) 0.982f else 1f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 820f),
        label = "surface_card_press",
    )
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val effectiveShape = if (isPrism) prismShape(20.dp) else shape
    val baseModifier = if (isPrism) {
        modifier
            .scale(scale)
            .clip(effectiveShape)
            .background(prismCardColor())
    } else {
        modifier
            .scale(scale)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f), shape)
    }
    Box(
        modifier = baseModifier.then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
                    onClick = onClick,
                )
            } else Modifier
        ),
        content = content,
    )
}

/** 侧栏入口按钮 (DrawerButton) */
@Composable
fun DrawerButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 780f),
        label = "drawer-press",
    )
    val baseMod = modifier
        .size(42.dp)
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(RoundedCornerShape(14.dp))
    Box(
        modifier = baseMod.clickable(
            interactionSource = interaction,
            indication = ripple(bounded = false, radius = 22.dp, color = accent),
            onClick = onClick,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Menu,
            contentDescription = "切换小说 / 漫画",
            tint = ink.copy(alpha = 0.80f),
            modifier = Modifier.size(22.dp),
        )
    }
}


