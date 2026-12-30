package com.storm.shijuan

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.ui.components.prismPressable
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.prismShape
import kotlin.math.roundToInt

/** 断网时的常驻提示条：说清楚现在是离线、能看到什么，并给一个手动重测 */
@Composable
internal fun OfflineBar(onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "📴 离线模式，只显示本机已存内容",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(
                    "重新检测",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * 侧边栏：小说 / 漫画模式切换、缓存、设置。
 */
@Composable
internal fun SectionDrawer(
    current: Section,
    showJm: Boolean = false,
    openProgress: Float = 1f,
    onPick: (Section) -> Unit,
    onOpenCache: () -> Unit = {},
    onOpenNotes: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val isEink = LocalEinkMode.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val sections = remember(showJm) {
        if (showJm && com.storm.shijuan.data.source.SourcePackBridge.hasExtraComicSection) Section.entries
        else Section.entries.filter { it != Section.JM }
    }

    if (isMiuix || isEink) {
        ModalDrawerSheet(
            drawerShape = RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp),
            modifier = Modifier.width(312.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val drawerHeight = maxHeight
                val isShortHeight = drawerHeight < 640.dp
                val itemVerticalPadding = if (isShortHeight) 14.dp else 22.dp
                val scrollState = rememberScrollState()

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = drawerHeight)
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(Modifier.height(if (isShortHeight) 12.dp else 16.dp))
                            Column(Modifier.padding(start = 28.dp, end = 20.dp)) {
                                Text("拾卷", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                Text("看小说，也看漫画", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(if (isShortHeight) 12.dp else 20.dp))

                            sections.forEach { s ->
                                val on = s == current
                                val itemShape = RoundedCornerShape(16.dp)
                                val itemBg = when {
                                    !on -> Color.Transparent
                                    isMiuix -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                }
                                Row(
                                    modifier = Modifier
                                        .padding(horizontal = 14.dp, vertical = 4.dp)
                                        .fillMaxWidth()
                                        .clip(itemShape)
                                        .background(itemBg)
                                        .clickable { onPick(s) }
                                        .padding(horizontal = 16.dp, vertical = itemVerticalPadding),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = s.icon,
                                        contentDescription = s.label,
                                        tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                        modifier = Modifier.size(24.dp),
                                    )
                                    Spacer(Modifier.width(16.dp))
                                    Text(
                                        text = s.label,
                                        fontSize = 20.sp,
                                        fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                                        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (on && isMiuix) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "已选择",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                            Spacer(Modifier.height(10.dp))

                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenCache() }
                                    .padding(horizontal = 16.dp, vertical = itemVerticalPadding),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.FolderOpen, "下载", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(16.dp))
                                Text("下载", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            }
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                            Spacer(Modifier.height(8.dp))

                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenNotes() }
                                    .padding(horizontal = 16.dp, vertical = itemVerticalPadding),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.EditNote, "笔记", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(16.dp))
                                Text("笔记", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            }

                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenStats() }
                                    .padding(horizontal = 16.dp, vertical = itemVerticalPadding),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.BarChart, "统计", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(16.dp))
                                Text("统计", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            }

                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenSettings() }
                                    .padding(horizontal = 16.dp, vertical = itemVerticalPadding),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.Settings, "设置", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f), modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(16.dp))
                                Text("设置", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
        return
    }

    // ── 仅 Prism 主题：FlClash 同款「伪液态玻璃」悬浮胶囊侧栏（像素级玻璃遮罩 + 柔和配色） ──
    val primary = MaterialTheme.colorScheme.primary
    val activeAccent = if (isDark) {
        androidx.compose.ui.graphics.lerp(primary, Color.White, 0.14f)
    } else {
        androidx.compose.ui.graphics.lerp(primary, Color.White, 0.24f)
    }
    val drawerBg = if (isDark) Color(0xFF111318) else MaterialTheme.colorScheme.surfaceContainerLow
    val glassContainerColor = if (isDark) Color(0xFF1D2028).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.92f)
    val glassBorderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
        } else {
            listOf(Color.White.copy(alpha = 0.96f), Color.Black.copy(alpha = 0.06f))
        },
    )
    val glassGlossBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.04f), Color.Transparent)
        } else {
            listOf(Color.White.copy(alpha = 0.40f), Color.Transparent)
        },
    )

    val outerShape = prismShape(28.dp)
    val pillShape = prismShape(22.dp)
    val itemHeight = 60.dp
    val density = LocalDensity.current
    val itemHeightPx = with(density) { itemHeight.toPx() }
    val selectedIndex = sections.indexOf(current).coerceAtLeast(0)
    val maxOffsetPx = (sections.lastIndex.coerceAtLeast(0) * itemHeightPx)
    var isDragging by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(selectedIndex * itemHeightPx) }
    var dragVelocityTarget by remember { mutableFloatStateOf(0f) }
    val pillOffsetPx by animateFloatAsState(
        targetValue = if (isDragging) dragOffsetPx else selectedIndex * itemHeightPx,
        animationSpec = if (isDragging) {
            spring(dampingRatio = 0.88f, stiffness = 1600f)
        } else {
            spring(dampingRatio = 0.72f, stiffness = 360f)
        },
        label = "drawerGlassPillY",
    )
    val dragProgress by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 380f),
        label = "drawerGlassDragProgress",
    )
    val velocityStretch by animateFloatAsState(
        targetValue = if (isDragging) dragVelocityTarget else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "drawerGlassStretch",
    )
    val haptic = LocalHapticFeedback.current
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnPick by rememberUpdatedState(onPick)

    val activeIndex = if (isDragging) {
        (dragOffsetPx / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
    } else {
        selectedIndex
    }
    var lastHapticIndex by remember { mutableIntStateOf(selectedIndex) }

    // 胶囊本体颜色保持静息与拖动一致（纯净中性磨砂灰，不使用 Android shadow 避免半透明内部透出灰块）
    val pillColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.065f)
    val pillFillBrush = Brush.verticalGradient(
        colors = listOf(pillColor, pillColor),
    )
    val pillBorderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(
                Color.White.copy(alpha = 0.08f + 0.16f * dragProgress),
                Color.White.copy(alpha = 0.02f + 0.06f * dragProgress),
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.35f + 0.50f * dragProgress),
                Color.Black.copy(alpha = 0.04f + 0.06f * dragProgress),
            )
        },
    )

    ModalDrawerSheet(
        drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
        drawerContainerColor = drawerBg,
        modifier = Modifier.width(312.dp),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val drawerHeight = maxHeight
            val scrollState = rememberScrollState()
            val canScroll by remember { derivedStateOf { scrollState.maxValue in 1 until Int.MAX_VALUE } }
            LaunchedEffect(canScroll) {
                if (canScroll) {
                    isDragging = false
                    dragVelocityTarget = 0f
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = drawerHeight)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // 顶部标题区（随侧栏打开柔和浮入）
                        val p0 = openProgress.coerceIn(0f, 1f)
                        val p1 = ((openProgress - 0.08f) / 0.92f).coerceIn(0f, 1f)
                        Column(
                            Modifier
                                .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 18.dp)
                                .graphicsLayer {
                                    alpha = 0.25f + 0.75f * p0
                                    translationX = -14.dp.toPx() * (1f - p0)
                                },
                        ) {
                            Text(
                                "拾卷",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "看小说，也看漫画",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        // 1. 伪液态玻璃悬浮主导航胶囊（支持点击与上下滑动切换；可滚动时让位给整栏垂直滚动）
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    alpha = 0.20f + 0.80f * p1
                                    translationX = -20.dp.toPx() * (1f - p1)
                                    val s = 0.96f + 0.04f * p1
                                    scaleX = s
                                    scaleY = s
                                }
                                .shadow(
                                    elevation = if (isDark) 16.dp else 12.dp,
                                    shape = outerShape,
                                    ambientColor = primary.copy(alpha = 0.14f),
                                    spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.14f),
                                )
                                .clip(outerShape)
                                .background(glassContainerColor)
                                .background(glassGlossBrush)
                                .border(width = 1.dp, brush = glassBorderBrush, shape = outerShape)
                                .padding(6.dp),
                        ) {
                            val dragModifier = if (!canScroll) {
                                Modifier.pointerInput(sections.size, itemHeightPx) {
                                    detectVerticalDragGestures(
                                        onDragStart = { offset ->
                                            isDragging = true
                                            dragVelocityTarget = 0f
                                            val cur = pillOffsetPx
                                            dragOffsetPx = cur
                                            lastHapticIndex = (cur / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                            if (offset.y < cur || offset.y > cur + itemHeightPx) {
                                                val jumped = (offset.y - itemHeightPx / 2f).coerceIn(0f, maxOffsetPx)
                                                dragOffsetPx = jumped
                                                val newIdx = (jumped / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                                if (newIdx != lastHapticIndex) {
                                                    lastHapticIndex = newIdx
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            }
                                        },
                                        onVerticalDrag = { change, dragAmount ->
                                            change.consume()
                                            val next = (dragOffsetPx + dragAmount).coerceIn(0f, maxOffsetPx)
                                            dragOffsetPx = next
                                            dragVelocityTarget = (kotlin.math.abs(dragAmount) / 36f).coerceIn(0f, 1f)
                                            val newIdx = (next / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                            if (newIdx != lastHapticIndex) {
                                                lastHapticIndex = newIdx
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        },
                                        onDragEnd = {
                                            val target = (dragOffsetPx / itemHeightPx).roundToInt().coerceIn(0, sections.lastIndex)
                                            dragVelocityTarget = 0f
                                            isDragging = false
                                            if (target != currentSelectedIndex) {
                                                currentOnPick(sections[target])
                                            }
                                        },
                                        onDragCancel = {
                                            dragVelocityTarget = 0f
                                            isDragging = false
                                        },
                                    )
                                }
                            } else {
                                Modifier
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(dragModifier),
                            ) {
                                // 上下滑动的 FlClash 伪液态玻璃滑块：像素级遮罩裁切（仅玻璃滑块覆盖到的文字/图标变主色）
                                val baseScale = 1f + 0.055f * dragProgress
                                val stretchY = baseScale + 0.045f * velocityStretch
                                val squeezeX = baseScale - 0.020f * velocityStretch
                                val pillRadiusPx = with(density) { 22.dp.toPx() }
                                val buildPillClipPath: (Float) -> Path = { totalWidth ->
                                    val w = totalWidth * squeezeX
                                    val h = itemHeightPx * stretchY
                                    val cx = totalWidth / 2f
                                    val cy = pillOffsetPx + itemHeightPx / 2f
                                    Path().apply {
                                        addRoundRect(
                                            RoundRect(
                                                left = cx - w / 2f,
                                                top = cy - h / 2f,
                                                right = cx + w / 2f,
                                                bottom = cy + h / 2f,
                                                cornerRadius = CornerRadius(pillRadiusPx, pillRadiusPx),
                                            ),
                                        )
                                    }
                                }

                                // 1) 底层：玻璃胶囊底板（去掉 Modifier.shadow，避免半透明胶囊内部透出灰色投影块）
                                Box(
                                    modifier = Modifier
                                        .offset { IntOffset(0, pillOffsetPx.roundToInt()) }
                                        .graphicsLayer {
                                            scaleX = squeezeX
                                            scaleY = stretchY
                                        }
                                        .fillMaxWidth()
                                        .height(itemHeight)
                                        .clip(pillShape)
                                        .background(pillFillBrush)
                                        .border(
                                            width = (0.8f + 0.4f * dragProgress).dp,
                                            brush = pillBorderBrush,
                                            shape = pillShape,
                                        ),
                                )

                                // 2) 中层：未选中态图标与文字（用 ClipOp.Difference 镂空玻璃滑块区域，避免叠字重影）
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .drawWithContent {
                                            clipPath(buildPillClipPath(size.width), clipOp = ClipOp.Difference) {
                                                this@drawWithContent.drawContent()
                                            }
                                        },
                                ) {
                                    sections.forEach { s ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(itemHeight)
                                                .clip(pillShape)
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                ) { onPick(s) }
                                                .padding(horizontal = 16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = s.icon,
                                                contentDescription = s.label,
                                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                                modifier = Modifier.size(23.dp),
                                            )
                                            Spacer(Modifier.width(14.dp))
                                            Text(
                                                text = s.label,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }

                                // 3) 顶层：选中主色图标与文字（用 ClipOp.Intersect 严格裁切在玻璃滑块内，实现“玻璃扫过逐像素变色”）
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .drawWithContent {
                                            clipPath(buildPillClipPath(size.width), clipOp = ClipOp.Intersect) {
                                                this@drawWithContent.drawContent()
                                            }
                                        },
                                ) {
                                    sections.forEach { s ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(itemHeight)
                                                .padding(horizontal = 16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = s.icon,
                                                contentDescription = null,
                                                tint = activeAccent,
                                                modifier = Modifier.size(23.dp),
                                            )
                                            Spacer(Modifier.width(14.dp))
                                            Text(
                                                text = s.label,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = activeAccent,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(14.dp))

                        // 2. 底部工具栏伪液态玻璃悬浮胶囊（下载 / 设置），竖屏固定底部、横屏随整栏滚动
                        val pBottom = ((openProgress - 0.16f) / 0.84f).coerceIn(0f, 1f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    alpha = 0.20f + 0.80f * pBottom
                                    translationX = -24.dp.toPx() * (1f - pBottom)
                                    val s = 0.96f + 0.04f * pBottom
                                    scaleX = s
                                    scaleY = s
                                }
                                .shadow(
                                    elevation = if (isDark) 14.dp else 10.dp,
                                    shape = outerShape,
                                    ambientColor = primary.copy(alpha = 0.10f),
                                    spotColor = Color.Black.copy(alpha = if (isDark) 0.40f else 0.12f),
                                )
                                .clip(outerShape)
                                .background(glassContainerColor)
                                .background(glassGlossBrush)
                                .border(width = 1.dp, brush = glassBorderBrush, shape = outerShape)
                                .padding(6.dp),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                        .clip(pillShape)
                                        .prismPressable(onClick = onOpenCache, pressScale = 0.965f)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FolderOpen,
                                        contentDescription = "下载",
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = "下载",
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                        .clip(pillShape)
                                        .prismPressable(onClick = onOpenNotes, pressScale = 0.965f)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.EditNote,
                                        contentDescription = "笔记",
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = "笔记",
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                        .clip(pillShape)
                                        .prismPressable(onClick = onOpenStats, pressScale = 0.965f)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.BarChart,
                                        contentDescription = "统计",
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = "统计",
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                        .clip(pillShape)
                                        .prismPressable(onClick = onOpenSettings, pressScale = 0.965f)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = "设置",
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f),
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = "设置",
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}
