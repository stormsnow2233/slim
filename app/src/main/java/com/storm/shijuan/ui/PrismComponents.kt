package com.storm.shijuan.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.round

/** Prism 不画 Material 水波纹，按压反馈交给缩放/高亮。 */
object PrismNoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PrismNoIndicationNode()
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

private class PrismNoIndicationNode : Modifier.Node()

/**
 * FlClash 风格的丝滑气泡弹出菜单：
 * - 根据锚点实时计算展开原点（精准从点击按钮中心绽放，支持向下/向上自适应）
 * - 展开：低阻尼弹簧非对称缩放（scaleX 0.80->1 / scaleY 0.72->1）+ 无延迟快速淡入 + 轻微位移动效
 * - 收起：缩放与淡出并行缩回锚点，避免“先消失再缩回”的割裂感
 */
@Composable
fun PrismDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 282.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    var rendered by remember { mutableStateOf(expanded) }
    val unfold = remember { Animatable(0f) }
    val reveal = remember { Animatable(0f) }
    var transformOrigin by remember { mutableStateOf(TransformOrigin(0.92f, 0f)) }
    var openedAbove by remember { mutableStateOf(false) }

    LaunchedEffect(expanded) {
        if (expanded) {
            rendered = true
            unfold.snapTo(0f)
            reveal.snapTo(0f)
            coroutineScope {
                launch {
                    reveal.animateTo(
                        1f,
                        tween(
                            durationMillis = 140,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
                launch {
                    unfold.animateTo(
                        1f,
                        spring(dampingRatio = 0.72f, stiffness = 300f),
                    )
                }
            }
        } else if (rendered) {
            coroutineScope {
                launch {
                    reveal.animateTo(
                        0f,
                        tween(durationMillis = 150, easing = FastOutSlowInEasing),
                    )
                }
                launch {
                    unfold.animateTo(
                        0f,
                        tween(durationMillis = 175, easing = FastOutSlowInEasing),
                    )
                }
            }
            rendered = false
        }
    }

    if (!rendered) return

    val isDark = prismIsDark()
    val density = LocalDensity.current
    val marginPx = with(density) { 8.dp.roundToPx() }
    val liftPx = with(density) { 10.dp.toPx() }
    val positionProvider = remember(marginPx) {
        PrismMenuPositionProvider(
            marginPx = marginPx,
            onCalculated = { origin, above ->
                transformOrigin = origin
                openedAbove = above
            },
        )
    }
    val menuShape = prismShape(20.dp)
    val borderColor = if (isDark) {
        Color.White.copy(alpha = 0.12f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)
    }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            modifier = modifier
                .width(width)
                .graphicsLayer {
                    val p = unfold.value.coerceIn(0f, 1.10f)
                    scaleX = 0.56f + 0.44f * p
                    scaleY = 0.48f + 0.52f * p
                    alpha = reveal.value.coerceIn(0f, 1f)
                    val dir = if (openedAbove) 1f else -1f
                    translationY = dir * (1f - p.coerceIn(0f, 1f)) * liftPx
                    this.transformOrigin = transformOrigin
                },
            shape = menuShape,
            color = prismFloatingColor(),
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(0.8.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = if (isDark) 14.dp else 10.dp,
        ) {
            Column(
                modifier = Modifier
                    .animateContentSize(
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f),
                    )
                    .padding(vertical = 6.dp),
                content = content,
            )
        }
    }
}

private class PrismMenuPositionProvider(
    private val marginPx: Int,
    private val onCalculated: (TransformOrigin, Boolean) -> Unit,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val preferredX = if (layoutDirection == LayoutDirection.Rtl) {
            anchorBounds.left
        } else {
            anchorBounds.right - popupContentSize.width
        }
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val x = preferredX.coerceIn(0, maxX)

        var y = anchorBounds.bottom + marginPx
        var above = false
        if (y + popupContentSize.height > windowSize.height) {
            y = anchorBounds.top - popupContentSize.height - marginPx
            above = true
        }
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val clampedY = y.coerceIn(0, maxY)

        val originX = if (popupContentSize.width > 0) {
            ((anchorBounds.center.x - x).toFloat() / popupContentSize.width).coerceIn(0.08f, 0.92f)
        } else {
            0.92f
        }
        val originY = if (above) 1f else 0f
        onCalculated(TransformOrigin(originX, originY), above)

        return IntOffset(x, clampedY)
    }
}

/** FlClash 的五档表面：page / card / block / inset / floating。 */
@Composable
fun prismIsDark(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

@Composable
fun prismCardColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (prismIsDark()) scheme.surfaceContainer else scheme.surfaceBright
}

@Composable
fun prismBlockColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (prismIsDark()) scheme.surfaceContainerHigh else scheme.surfaceContainer
}

@Composable
fun prismInsetColor(): Color = MaterialTheme.colorScheme.surfaceContainerHighest

@Composable
fun prismFloatingColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (prismIsDark()) scheme.surfaceContainerHigh else scheme.surfaceBright
}

@Composable
fun prismDividerColor(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)

/**
 * FlClash / Prism 交错入场动效：
 * 列表或卡片首次出现时以极轻快的淡入 + 轻微上浮 + 0.97->1.0 缩放逐项涟漪浮现。
 * 仅在 Prism 主题且非墨水屏下启用，避免列表快速滚动时造成干扰（超过 maxAnimatedIndex 立即静止显示）。
 */
@Composable
fun Modifier.prismStaggeredEnter(
    index: Int,
    maxAnimatedIndex: Int = 10,
    offsetY: Dp = 16.dp,
): Modifier {
    val active = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    if (!active || index > maxAnimatedIndex) return this
    val progress = remember { Animatable(0f) }
    val density = LocalDensity.current
    val offsetPx = with(density) { offsetY.toPx() }
    LaunchedEffect(Unit) {
        val delayMs = (index.coerceAtLeast(0) * 28L).coerceAtMost(240L)
        if (delayMs > 0L) kotlinx.coroutines.delay(delayMs)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
        )
    }
    return this.graphicsLayer {
        val p = progress.value.coerceIn(0f, 1.05f)
        val clamped = p.coerceIn(0f, 1f)
        alpha = clamped
        translationY = (1f - clamped) * offsetPx
        val s = 0.968f + 0.032f * p
        scaleX = s
        scaleY = s
    }
}

/**
 * FlClash 风格分组卡片：中性填充层级，无描边、无阴影，内容增减时自带物理弹簧尺寸过渡。
 */
@Composable
fun PrismCardGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val isEink = LocalEinkMode.current
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = modifier.fillMaxWidth().clip(shape),
        shape = shape,
        color = prismCardColor(),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isEink) Modifier
                    else Modifier.animateContentSize(animationSpec = PrismMotion.ContentSizeSpring)
                ),
            content = content,
        )
    }
}

/**
 * FlClash / Material 3 风格列表行：按压物理微缩 + 图标轻弹 + 箭头微推 + 副标题渐变过渡。
 */
@Composable
fun PrismPreferenceItem(
    title: String,
    subtitle: String = "",
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconBg: Color = Color.Transparent,
    onClick: (() -> Unit)? = null,
    endAction: @Composable (() -> Unit)? = null,
) {
    val isEink = LocalEinkMode.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val rowScale by animateFloatAsState(
        targetValue = if (isPrism && onClick != null && isPressed) 0.985f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 580f),
        label = "prism-pref-scale",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (isPrism && onClick != null && isPressed) 1.09f else 1f,
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 520f),
        label = "prism-pref-icon-scale",
    )
    val chevronShiftPx by animateFloatAsState(
        targetValue = if (isPrism && onClick != null && isPressed) 6f else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 540f),
        label = "prism-pref-chevron",
    )
    val activeIconTint by animateColorAsState(
        targetValue = if (isPrism && onClick != null && isPressed) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(140),
        label = "prism-pref-icon-tint",
    )

    val rowModifier = Modifier
        .fillMaxWidth()
        .graphicsLayer {
            scaleX = rowScale
            scaleY = rowScale
        }
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = androidx.compose.material3.ripple(),
                    onClick = onClick,
                )
            } else Modifier
        )
        .padding(horizontal = 16.dp, vertical = 14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = activeIconTint,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
            )
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 20.sp,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                if (isPrism) {
                    androidx.compose.animation.AnimatedContent(
                        targetState = subtitle,
                        transitionSpec = {
                            (androidx.compose.animation.fadeIn(tween(180)) +
                                androidx.compose.animation.slideInVertically(tween(180)) { it / 3 }) togetherWith
                                androidx.compose.animation.fadeOut(tween(100))
                        },
                        label = "prism-pref-subtitle",
                    ) { sub ->
                        Text(
                            text = sub,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp,
                        )
                    }
                } else {
                    Text(
                        text = subtitle,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }
        }
        if (endAction != null) {
            Spacer(Modifier.width(8.dp))
            endAction()
        } else if (onClick != null) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isPressed) 0.85f else 0.45f),
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { translationX = chevronShiftPx },
            )
        }
    }
}

/**
 * FlClash / Material 3 开关：切换时带物理弹簧微弹反馈与细腻触感。
 */
@Composable
fun PrismSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val bounce = remember { Animatable(1f) }
    LaunchedEffect(checked) {
        if (!isPrism) return@LaunchedEffect
        bounce.snapTo(0.92f)
        bounce.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.48f, stiffness = 560f),
        )
    }
    Switch(
        checked = checked,
        onCheckedChange = if (onCheckedChange != null) {
            { next ->
                if (isPrism) HapticUtil.tick(ctx)
                onCheckedChange(next)
            }
        } else null,
        modifier = modifier.graphicsLayer {
            scaleX = bounce.value
            scaleY = bounce.value
        },
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = scheme.onPrimary,
            checkedTrackColor = scheme.primary,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = scheme.outline,
            uncheckedTrackColor = scheme.surfaceContainerHighest,
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
private fun animateDpF(target: Dp, label: String): Dp =
    androidx.compose.animation.core.animateDpAsState(
        targetValue = target,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 650f),
        label = label,
    ).value

/**
 * FlClash / Material 3 滑块：厚轨道、主色进度与带 ripple 的圆钮。
 */
@Composable
fun PrismSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = SliderDefaults.colors(
            thumbColor = scheme.primary,
            activeTrackColor = scheme.primary,
            activeTickColor = scheme.primary,
            inactiveTrackColor = scheme.surfaceContainerHighest,
            inactiveTickColor = scheme.onSurfaceVariant,
        ),
    )
}

/**
 * FlClash 风格物理弹簧按压微缩反馈：按压轻柔下沉、松手干脆回弹，同时保留 Material ripple。
 */
@Composable
fun Modifier.prismPressable(
    onClick: (() -> Unit)?,
    enabled: Boolean = true,
    pressScale: Float = 0.968f,
): Modifier {
    if (onClick == null) return this
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    if (!isPrism) return this.clickable(enabled = enabled, onClick = onClick)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressScale else 1f,
        animationSpec = spring(dampingRatio = 0.64f, stiffness = 560f),
        label = "prism-press-scale",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = androidx.compose.material3.ripple(),
            enabled = enabled,
            onClick = onClick,
        )
}

/** 支持长按的 FlClash 物理弹簧按压微缩修饰符（适用于书架书籍卡片等 combinedClickable 场景） */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Modifier.prismCombinedPressable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    pressScale: Float = 0.956f,
): Modifier {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    if (!isPrism) {
        return this.combinedClickable(
            enabled = enabled,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    }
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressScale else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 540f),
        label = "prism-combined-scale",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .combinedClickable(
            interactionSource = interactionSource,
            indication = androidx.compose.material3.ripple(),
            enabled = enabled,
            onClick = onClick,
            onLongClick = onLongClick,
        )
}

/** FlClash 风格对话框：Material 3 浮层色、弹簧缩放 + 柔和上浮入场 + 对称优雅收起。 */
@Composable
fun PrismDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dismissCallback by rememberUpdatedState(onDismissRequest)
    val density = LocalDensity.current
    val liftPx = with(density) { 14.dp.toPx() }

    fun dismissSmoothly() {
        if (closing) return
        closing = true
        scope.launch {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(135, easing = FastOutLinearInEasing),
            )
            dismissCallback()
        }
    }

    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        )
    }

    Dialog(
        onDismissRequest = { dismissSmoothly() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val p = progress.value
        val clamped = p.coerceIn(0f, 1f)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp)
                .graphicsLayer {
                    val s = 0.90f + 0.10f * p.coerceIn(0f, 1.06f)
                    scaleX = s
                    scaleY = s
                    alpha = clamped
                    translationY = (1f - clamped) * liftPx
                },
            shape = RoundedCornerShape(28.dp),
            color = prismFloatingColor(),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.padding(24.dp)) {
                title()
                Spacer(Modifier.height(12.dp))
                text()
                Spacer(Modifier.height(22.dp))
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
}

/** 抽屉内容自身是否允许滚动：中档/拖动中由外层卡片接管手势，展开后才允许内容滚动。 */
val LocalFlClashSheetScrollEnabled = compositionLocalOf { true }

/**
 * FlClash / iOS 27 风格底部抽屉：
 * - 中档停靠在 9/16 高度，左右和底部各留 8dp，整体是一张圆角浮卡；
 * - 往上拖时一档过渡到 0.9 高度，卡片同步向两侧展开直至贴满屏幕；
 * - 松开后按速度/位置吸附到中档或全展开，拖得太低则关闭。
 * - `contentScroll = false` 用于内容自带 LazyColumn / verticalScroll 的页面，
 *   这些内容可通过 [LocalFlClashSheetScrollEnabled] 在完全展开后再开启自身滚动。
 */
@Composable
fun FlClashModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    contentScroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var progress by remember { mutableFloatStateOf(0f) }
    var appear by remember { mutableFloatStateOf(0f) }
    var closing by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissRequest by rememberUpdatedState(onDismissRequest)

    fun close() {
        if (closing) return
        closing = true
        settleJob?.cancel()
        scope.launch {
            animate(
                initialValue = appear,
                targetValue = 0f,
                animationSpec = tween(180, easing = FastOutSlowInEasing),
            ) { value, _ -> appear = value }
            dismissRequest()
        }
    }

    LaunchedEffect(Unit) {
        animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 1f, stiffness = 333.33f),
        ) { value, _ -> appear = value }
    }

    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = true,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            val mediumHeight = maxHeight * (9f / 16f)
            val largeHeight = maxHeight * 0.9f
            val dragRangePx = with(density) { (largeHeight - mediumHeight).toPx() }

            val p = progress.coerceIn(0f, 1f)
            val float = 1f - p
            val sideInset = 8.dp * float
            val bottomInset = sideInset
            val cardHeight = (mediumHeight + (largeHeight - mediumHeight) * progress.coerceIn(-0.3f, 1f))
                .coerceAtLeast(48.dp)
            val cardShape = RoundedCornerShape(
                topStart = 38.dp,
                topEnd = 38.dp,
                bottomStart = 38.dp * float,
                bottomEnd = 38.dp * float,
            )

            val dragState = rememberDraggableState { delta ->
                progress = (progress - delta / dragRangePx).coerceIn(-0.3f, 1f)
            }
            val scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f * appear.coerceIn(0f, 1f))

            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scrimColor)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { close() },
                )

                Surface(
                    modifier = modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = sideInset, end = sideInset, bottom = bottomInset)
                        .height(cardHeight)
                        .graphicsLayer {
                            translationY = (1f - appear) * (size.height + bottomInset.toPx())
                        }
                        .draggable(
                            state = dragState,
                            orientation = Orientation.Vertical,
                            onDragStarted = { settleJob?.cancel() },
                            onDragStopped = { velocity ->
                                val v = velocity / dragRangePx
                                if (progress < -0.12f || (progress <= 0f && v > 1.1f)) {
                                    close()
                                } else {
                                    val target = if (v < -0.9f || progress > 0.5f) 1f else 0f
                                    settleJob?.cancel()
                                    settleJob = scope.launch {
                                        animate(
                                            initialValue = progress,
                                            targetValue = target,
                                            animationSpec = spring(
                                                dampingRatio = if (target == 1f && progress < 1f) 0.8f else 1f,
                                                stiffness = 333.33f,
                                            ),
                                        ) { value, _ -> progress = value }
                                    }
                                }
                            },
                        ),
                    shape = cardShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 0.dp,
                    shadowElevation = if (p < 1f) 18.dp else 0.dp,
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(30.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(36.dp)
                                    .height(4.dp)
                                    .background(
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                        CircleShape,
                                    ),
                            )
                        }
                        val sheetScrollState = rememberScrollState()
                        CompositionLocalProvider(LocalFlClashSheetScrollEnabled provides (p >= 0.999f)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .then(
                                        if (contentScroll && p >= 0.999f) {
                                            Modifier.verticalScroll(sheetScrollState)
                                        } else {
                                            Modifier
                                        },
                                    ),
                                content = content,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * FlClash / Prism 同款横向伪液态玻璃滑动分段控件（复刻侧边栏手感）：
 * - 支持直接点击任意选项，也支持按住胶囊左右丝滑拖动切换；
 * - 拖动时胶囊具备速度拉伸形变（scaleX/scaleY）与高光描边；
 * - 使用 ClipOp.Difference + ClipOp.Intersect 像素级裁切文字，胶囊扫过文字时逐像素平滑变色；
 * - 滑过每个档位触发清脆线性马达震动反馈。
 */
@Composable
fun <T> PrismLiquidSegmentedBar(
    items: List<Pair<T, String>>,
    selectedItem: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    outerCorner: Dp = 18.dp,
    pillCorner: Dp = 14.dp,
    fontSize: androidx.compose.ui.unit.TextUnit = 12.sp,
    useLiquidGlassPill: Boolean = false,
) {
    if (items.isEmpty()) return
    val isDark = prismIsDark()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val ctx = LocalContext.current
    val outerShape = RoundedCornerShape(outerCorner)
    val pillShape = RoundedCornerShape(pillCorner)
    val primary = MaterialTheme.colorScheme.primary
    val activeAccent = if (useLiquidGlassPill) {
        if (isDark) androidx.compose.ui.graphics.lerp(primary, Color.White, 0.16f)
        else primary
    } else {
        MaterialTheme.colorScheme.onPrimary
    }

    val selectedIndex = remember(items, selectedItem) {
        items.indexOfFirst { it.first == selectedItem }.coerceAtLeast(0)
    }

    BoxWithConstraints(
        modifier = modifier
            .clip(outerShape)
            .background(
                if (useLiquidGlassPill) {
                    if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.055f)
                } else {
                    prismInsetColor()
                }
            )
            .padding(4.dp),
    ) {
        val count = items.size
        val itemWidthDp = maxWidth / count
        val itemWidthPx = with(density) { itemWidthDp.toPx() }.coerceAtLeast(1f)
        val maxOffsetPx = ((count - 1) * itemWidthPx).coerceAtLeast(0f)

        var isDragging by remember(count) { mutableStateOf(false) }
        var dragOffsetPx by remember(count) { mutableFloatStateOf(selectedIndex * itemWidthPx) }
        var dragVelocityTarget by remember(count) { mutableFloatStateOf(0f) }
        var lastHapticIndex by remember(count) { mutableIntStateOf(selectedIndex) }

        val pillOffsetPx by animateFloatAsState(
            targetValue = if (isDragging) dragOffsetPx else selectedIndex * itemWidthPx,
            animationSpec = if (isDragging) {
                spring(dampingRatio = 0.88f, stiffness = 1600f)
            } else {
                spring(dampingRatio = 0.72f, stiffness = 380f)
            },
            label = "prism-seg-x",
        )
        val dragProgress by animateFloatAsState(
            targetValue = if (isDragging) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.65f, stiffness = 380f),
            label = "prism-seg-drag",
        )
        val velocityStretch by animateFloatAsState(
            targetValue = if (isDragging) dragVelocityTarget else 0f,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
            label = "prism-seg-stretch",
        )

        val currentSelectedIndex by rememberUpdatedState(selectedIndex)
        val currentItems by rememberUpdatedState(items)
        val currentOnSelect by rememberUpdatedState(onSelect)

        val baseScale = 1f + 0.045f * dragProgress
        val stretchX = baseScale + 0.040f * velocityStretch
        val squeezeY = baseScale - 0.020f * velocityStretch
        val pillCornerPx = with(density) { pillCorner.toPx() }
        val heightPx = with(density) { height.toPx() }

        val pillFillColor = if (useLiquidGlassPill) {
            if (isDark) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.92f)
        } else {
            primary
        }
        val pillBorderBrush = Brush.verticalGradient(
            colors = if (isDark) {
                listOf(
                    Color.White.copy(alpha = 0.12f + 0.22f * dragProgress),
                    Color.White.copy(alpha = 0.03f + 0.08f * dragProgress),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.40f + 0.45f * dragProgress),
                    Color.Black.copy(alpha = 0.04f + 0.06f * dragProgress),
                )
            },
        )

        val buildPillClipPath: () -> Path = {
            val w = itemWidthPx * stretchX
            val h = heightPx * squeezeY
            val cx = pillOffsetPx + itemWidthPx / 2f
            val cy = heightPx / 2f
            Path().apply {
                addRoundRect(
                    RoundRect(
                        left = cx - w / 2f,
                        top = cy - h / 2f,
                        right = cx + w / 2f,
                        bottom = cy + h / 2f,
                        cornerRadius = CornerRadius(pillCornerPx, pillCornerPx),
                    ),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .pointerInput(count, itemWidthPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            dragVelocityTarget = 0f
                            val cur = pillOffsetPx
                            dragOffsetPx = cur
                            lastHapticIndex = kotlin.math.round(cur / itemWidthPx).toInt().coerceIn(0, count - 1)
                            if (offset.x < cur || offset.x > cur + itemWidthPx) {
                                val jumped = (offset.x - itemWidthPx / 2f).coerceIn(0f, maxOffsetPx)
                                dragOffsetPx = jumped
                                val newIdx = kotlin.math.round(jumped / itemWidthPx).toInt().coerceIn(0, count - 1)
                                if (newIdx != lastHapticIndex) {
                                    lastHapticIndex = newIdx
                                    HapticUtil.tick(ctx)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val next = (dragOffsetPx + dragAmount).coerceIn(0f, maxOffsetPx)
                            dragOffsetPx = next
                            dragVelocityTarget = (kotlin.math.abs(dragAmount) / 30f).coerceIn(0f, 1f)
                            val newIdx = kotlin.math.round(next / itemWidthPx).toInt().coerceIn(0, count - 1)
                            if (newIdx != lastHapticIndex) {
                                lastHapticIndex = newIdx
                                HapticUtil.tick(ctx)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onDragEnd = {
                            val target = kotlin.math.round(dragOffsetPx / itemWidthPx).toInt().coerceIn(0, count - 1)
                            dragVelocityTarget = 0f
                            isDragging = false
                            if (target != currentSelectedIndex) {
                                currentOnSelect(currentItems[target].first)
                            }
                        },
                        onDragCancel = {
                            dragVelocityTarget = 0f
                            isDragging = false
                        },
                    )
                },
        ) {
            // 1) 底层：可拖动变形的伪液态玻璃/主色滑块胶囊
            Box(
                modifier = Modifier
                    .offset { IntOffset(kotlin.math.round(pillOffsetPx).toInt(), 0) }
                    .graphicsLayer {
                        scaleX = stretchX
                        scaleY = squeezeY
                    }
                    .width(itemWidthDp)
                    .fillMaxHeight()
                    .clip(pillShape)
                    .background(pillFillColor)
                    .border(
                        width = (0.7f + 0.45f * dragProgress).dp,
                        brush = pillBorderBrush,
                        shape = pillShape,
                    ),
            )

            // 2) 中层：未选中态文字（用 ClipOp.Difference 镂空滑块区域）
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        clipPath(buildPillClipPath(), clipOp = ClipOp.Difference) {
                            this@drawWithContent.drawContent()
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { idx, (key, label) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(pillShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (idx != selectedIndex) HapticUtil.tick(ctx)
                                onSelect(key)
                            }
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = fontSize,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            // 3) 顶层：选中态高亮文字（用 ClipOp.Intersect 严格裁切在滑块内，滑过逐像素变色）
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        clipPath(buildPillClipPath(), clipOp = ClipOp.Intersect) {
                            this@drawWithContent.drawContent()
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { (_, label) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = fontSize,
                            fontWeight = FontWeight.SemiBold,
                            color = activeAccent,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
