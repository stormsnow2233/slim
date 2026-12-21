package com.storm.shijuan.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.ui.platform.LocalContext

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixOfficialCard
import top.yukonga.miuix.kmp.basic.Slider as MiuixOfficialSlider
import top.yukonga.miuix.kmp.basic.Switch as MiuixOfficialSwitch
import top.yukonga.miuix.kmp.utils.overScrollVertical
import kotlin.math.roundToInt

/**
 * 触感反馈工具（优先调用系统高精线性马达微轻击 TICK 反馈，双重兼容 Compose 触感）
 */
object HapticUtil {
    fun tick(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                val effect = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                        val supported = vibrator.areAllEffectsSupported(VibrationEffect.EFFECT_TICK)
                        if (supported == Vibrator.VIBRATION_EFFECT_SUPPORT_YES) {
                            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                        } else {
                            VibrationEffect.createOneShot(10L, 140)
                        }
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                        VibrationEffect.createOneShot(10L, 140)
                    else -> null
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && effect != null) {
                    val attrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_TOUCH)
                        .build()
                    vibrator.vibrate(effect, attrs)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && effect != null) {
                    vibrator.vibrate(effect)
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(10L)
                }
            }
        }
    }
}

/**
 * 经典与 MiuiX 风格自适应 Switch 开关
 * 当处于 MiuiX 主题时自动呈现 Xiaomi HyperOS / compose-miuix-ui 弹簧动效胶囊开关；
 * 当处于经典主题时呈现沉香墨 / 赭石原生开关。
 */
@Composable
fun AdaptiveSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalAppThemeStyle.current == AppThemeStyle.MiuiX) {
        MiuixOfficialSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled
        )
    } else {
        PrismSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
        )
    }
}

/**
 * 纯正小米 MIUI / HyperOS 弹簧动效胶囊开关（参考 compose-miuix-ui / CZeroX / ZeroUI）
 */
@Composable
fun MiuixSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val currentOnCheckedChange by rememberUpdatedState(onCheckedChange)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isDragged by interactionSource.collectIsDraggedAsState()

    val hapticFeedback = LocalHapticFeedback.current
    var rawDragOffset by remember { mutableFloatStateOf(0f) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    val capsuleShape = RoundedCornerShape(14.dp)
    val thumbOffsetSpringSpec = remember { spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.72f, stiffness = 950f) }
    val thumbScaleSpringSpec = remember { spring<Float>(dampingRatio = 0.62f, stiffness = 980f) }

    // 48dp 宽度 - 22dp 滑块 - 3dp 边距 = 23dp 终点位移
    val thumbOffsetState = animateDpAsState(
        targetValue = (if (checked) 23.dp else 3.dp) + dragOffset.dp,
        animationSpec = thumbOffsetSpringSpec,
        label = "MiuixSwitchOffset"
    )

    val thumbScaleState = animateFloatAsState(
        targetValue = if (!enabled) 1f else if (isPressed || isDragged) 1.12f else 1f,
        animationSpec = thumbScaleSpringSpec,
        label = "MiuixSwitchScale"
    )

    val activeTrackColor = MaterialTheme.colorScheme.primary
    val inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)

    val backgroundColorState = animateColorAsState(
        targetValue = if (checked) activeTrackColor else inactiveTrackColor,
        animationSpec = spring(dampingRatio = 0.95f, stiffness = 450f),
        label = "MiuixSwitchBg"
    )

    val toggleableModifier = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            onValueChange = { v ->
                currentOnCheckedChange?.invoke(v)
            },
            enabled = enabled,
            role = Role.Switch,
            interactionSource = interactionSource,
            indication = null
        )
    } else {
        Modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
            if (!enabled) disabled()
        }
    }

    Box(
        modifier = modifier
            .wrapContentSize(Alignment.Center)
            .size(48.dp, 28.dp)
            .clip(capsuleShape)
            .drawBehind {
                drawRect(backgroundColorState.value)
            }
            .then(toggleableModifier)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .align(Alignment.CenterStart)
                .offset {
                    IntOffset(thumbOffsetState.value.roundToPx(), 0)
                }
                .graphicsLayer {
                    scaleX = thumbScaleState.value
                    scaleY = thumbScaleState.value
                }
                .shadow(2.dp, CircleShape)
                .background(Color.White, CircleShape)
                .then(
                    if (enabled && onCheckedChange != null) {
                        Modifier.draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta ->
                                rawDragOffset += delta / 2f
                                dragOffset = if (checked) {
                                    rawDragOffset.coerceIn(-20f, 0f)
                                } else {
                                    rawDragOffset.coerceIn(0f, 20f)
                                }
                            },
                            onDragStopped = {
                                if (checked && dragOffset < -10f) {
                                    currentOnCheckedChange?.invoke(false)
                                } else if (!checked && dragOffset > 10f) {
                                    currentOnCheckedChange?.invoke(true)
                                }
                                rawDragOffset = 0f
                                dragOffset = 0f
                            }
                        )
                    } else Modifier
                )
        )
    }
}

/**
 * MiuiX / CZeroX 标志性圆角分组卡片容器
 * 支持方案三 Shu Ding 物理透镜折射液态玻璃 (Liquid Glass) 全局响应
 */
@Composable
fun MiuixCardGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val isLiquidGlass = LocalLiquidGlassEnabled.current
    if (isLiquidGlass) {
        LiquidGlassCard(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content
            )
        }
    } else if (LocalAppThemeStyle.current == AppThemeStyle.MiuiX) {
        MiuixOfficialCard(
            modifier = modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            content = content
        )
    } else {
        PrismCardGroup(modifier = modifier, content = content)
    }
}

/**
 * MiuiX 分组卡片内嵌项
 */
@Composable
fun MiuixPreferenceItem(
    title: String,
    subtitle: String = "",
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    iconBg: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
    onClick: (() -> Unit)? = null,
    endAction: @Composable (() -> Unit)? = null,
) {
    if (LocalAppThemeStyle.current == AppThemeStyle.MiuiX) {
        BasicComponent(
            title = title,
            summary = subtitle.takeIf { it.isNotBlank() },
            leftAction = icon?.let { image ->
                @Composable {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(iconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(imageVector = image, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                    }
                }
            },
            onClick = onClick,
            rightActions = if (endAction != null || onClick != null) {
                @Composable {
                    if (endAction != null) {
                        endAction()
                    } else if (onClick != null) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else null
        )
    } else {
        PrismPreferenceItem(
            title = title,
            subtitle = subtitle,
            icon = icon,
            iconTint = iconTint,
            iconBg = iconBg,
            onClick = onClick,
            endAction = endAction,
        )
    }
}

/**
 * MiuiX 开关偏好设置项（整行可点）
 */
@Composable
fun MiuixSwitchPreference(
    title: String,
    subtitle: String = "",
    icon: ImageVector? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    MiuixPreferenceItem(
        title = title,
        subtitle = subtitle,
        icon = icon,
        onClick = if (enabled) { { onCheckedChange(!checked) } } else null,
        endAction = {
            AdaptiveSwitch(
                checked = checked,
                onCheckedChange = if (enabled) onCheckedChange else null,
                enabled = enabled
            )
        }
    )
}

/**
 * MiuiX 风格组内分割线（精准避让图标宽度，符合 HyperOS 规范）
 */
@Composable
fun MiuixDivider(hasIcon: Boolean = true) {
    if (LocalAppThemeStyle.current == AppThemeStyle.MiuiX) {
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            modifier = Modifier.padding(start = if (hasIcon) 66.dp else 16.dp, end = 16.dp)
        )
    } else {
        HorizontalDivider(
            color = prismDividerColor(),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp)
        )
    }
}

/**
 * 分组标题：MiuiX 用 HyperOS SmallTitle，Prism/FlClash 用中性小标题。
 */
@Composable
fun MiuixSectionHeader(title: String) {
    if (LocalAppThemeStyle.current == AppThemeStyle.MiuiX) {
        top.yukonga.miuix.kmp.basic.SmallTitle(
            text = title,
            modifier = Modifier.padding(top = 12.dp),
            insideMargin = PaddingValues(start = 16.dp, top = 8.dp, bottom = 8.dp),
        )
    } else {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp)
        )
    }
}

/**
 * 全局自适应滑块控件（依据当前主题动态切换小米 HyperOS 厚轨圆钮风格与经典风格）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    vibrateOnSteps: Boolean = false,
    onValueChangeFinished: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX

    // 追踪滑动经过的离散点位（实现每经过一个刻度/一张图片就清脆震动一次）
    var isDragging by remember { mutableStateOf(false) }
    var lastVibratedStep by remember { mutableIntStateOf(value.roundToInt()) }
    LaunchedEffect(value, isDragging) {
        if (!isDragging) {
            lastVibratedStep = value.roundToInt()
        }
    }

    val wrappedOnValueChange: (Float) -> Unit = { newVal ->
        isDragging = true
        if (vibrateOnSteps) {
            val currentStep = newVal.roundToInt()
            if (currentStep != lastVibratedStep) {
                lastVibratedStep = currentStep
                HapticUtil.tick(context)
                runCatching { hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
            }
        }
        onValueChange(newVal)
    }

    // Keep Material's completion semantics for controls that commit on release.
    if (isMiuix && onValueChangeFinished == null) {
        MiuixOfficialSlider(
            modifier = modifier,
            value = value,
            onValueChange = wrappedOnValueChange,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            height = 30.dp,
            onValueChangeFinished = {
                isDragging = false
                lastVibratedStep = value.roundToInt()
                onValueChangeFinished?.invoke()
            },
        )
    } else {
        PrismSlider(
            value = value,
            onValueChange = wrappedOnValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = {
                isDragging = false
                lastVibratedStep = value.roundToInt()
                onValueChangeFinished?.invoke()
            },
        )
    }
}

/**
 * MiuiX 风格厚轨圆钮滑块
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiuixSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    vibrateOnSteps: Boolean = false,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    AdaptiveSlider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        vibrateOnSteps = vibrateOnSteps,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier
    )
}

/**
 * 全局自适应线性进度条（支持 MiuiX 饱满圆角胶囊质感与平滑过渡）
 */
@Composable
fun AdaptiveLinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val animatedProgress by animateFloatAsState(
        targetValue = progress(),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 600f),
        label = "AdaptiveProgress"
    )

    if (isMiuix) {
        Box(
            modifier = modifier
                .clip(CircleShape)
                .background(trackColor)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animatedProgress.coerceIn(0f, 1f))
                    .clip(CircleShape)
                    .background(color)
            )
        }
    } else {
        LinearProgressIndicator(
            progress = { animatedProgress.coerceIn(0f, 1f) },
            modifier = modifier.clip(CircleShape),
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
        )
    }
}

/**
 * 分段选择器：MiuiX 是带阴影的 HyperOS 白药丸；Prism/FlClash 是 inset 轨道 + 弹性滑动主色胶囊指示器。
 */
@Composable
fun <T> MiuixSegmentedPicker(
    items: List<Pair<T, String>>,
    selectedItem: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val isEink = LocalEinkMode.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !isEink
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val outerShape = if (isMiuix) RoundedCornerShape(22.dp) else CircleShape
    val itemShape = if (isMiuix) RoundedCornerShape(18.dp) else CircleShape
    val selectedIndex = remember(items, selectedItem) {
        items.indexOfFirst { it.first == selectedItem }.coerceAtLeast(0)
    }
    val itemRects = remember(items.size) { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val targetRect = itemRects[selectedIndex]

    var isDragging by remember(items.size) { mutableStateOf(false) }
    var dragLeftPx by remember(items.size) { mutableFloatStateOf(targetRect?.first ?: 0f) }
    var dragWidthPx by remember(items.size) { mutableFloatStateOf(targetRect?.second ?: 0f) }
    var dragVelocityTarget by remember(items.size) { mutableFloatStateOf(0f) }
    var lastHapticIndex by remember(items.size) { mutableIntStateOf(selectedIndex) }

    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentItems by rememberUpdatedState(items)
    val currentOnSelect by rememberUpdatedState(onSelect)

    fun nearestIndexForCenter(centerX: Float): Int {
        var bestIdx = currentSelectedIndex
        var bestDist = Float.MAX_VALUE
        for (i in currentItems.indices) {
            val r = itemRects[i] ?: continue
            val c = r.first + r.second / 2f
            val d = kotlin.math.abs(centerX - c)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    val pillLeft by animateFloatAsState(
        targetValue = if (isDragging && isPrism) dragLeftPx else (targetRect?.first ?: 0f),
        animationSpec = when {
            isEink -> androidx.compose.animation.core.snap()
            isDragging && isPrism -> spring(dampingRatio = 0.88f, stiffness = 1600f)
            else -> spring(dampingRatio = 0.72f, stiffness = 400f)
        },
        label = "segmented-pill-x",
    )
    val pillWidth by animateFloatAsState(
        targetValue = if (isDragging && isPrism) dragWidthPx else (targetRect?.second ?: 0f),
        animationSpec = when {
            isEink -> androidx.compose.animation.core.snap()
            isDragging && isPrism -> spring(dampingRatio = 0.85f, stiffness = 1200f)
            else -> spring(dampingRatio = 0.74f, stiffness = 420f)
        },
        label = "segmented-pill-w",
    )
    val dragProgress by animateFloatAsState(
        targetValue = if (isDragging && isPrism) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 380f),
        label = "segmented-pill-drag",
    )
    val velocityStretch by animateFloatAsState(
        targetValue = if (isDragging && isPrism) dragVelocityTarget else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "segmented-pill-stretch",
    )
    val density = androidx.compose.ui.platform.LocalDensity.current
    val pillBg = if (isMiuix) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .clip(outerShape)
            .background(
                if (isMiuix) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
                else prismInsetColor()
            )
            .padding(if (isMiuix) 3.dp else 4.dp)
            .then(
                if (isPrism && items.size >= 2) {
                    Modifier.pointerInput(items.size) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val cur = itemRects[currentSelectedIndex] ?: return@detectHorizontalDragGestures
                                isDragging = true
                                dragVelocityTarget = 0f
                                dragWidthPx = cur.second
                                val minX = itemRects[0]?.first ?: 0f
                                val lastR = itemRects[currentItems.lastIndex]
                                val maxX = if (lastR != null) (lastR.first + lastR.second - dragWidthPx).coerceAtLeast(minX) else minX
                                dragLeftPx = if (offset.x < cur.first || offset.x > cur.first + cur.second) {
                                    (offset.x - dragWidthPx / 2f).coerceIn(minX, maxX)
                                } else {
                                    cur.first
                                }
                                lastHapticIndex = nearestIndexForCenter(dragLeftPx + dragWidthPx / 2f)
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val minX = itemRects[0]?.first ?: 0f
                                val lastR = itemRects[currentItems.lastIndex]
                                val maxX = if (lastR != null) (lastR.first + lastR.second - dragWidthPx).coerceAtLeast(minX) else minX
                                dragLeftPx = (dragLeftPx + dragAmount).coerceIn(minX, maxX)
                                dragVelocityTarget = (kotlin.math.abs(dragAmount) / 28f).coerceIn(0f, 1f)
                                val near = nearestIndexForCenter(dragLeftPx + dragWidthPx / 2f)
                                itemRects[near]?.let { dragWidthPx = it.second }
                                if (near != lastHapticIndex) {
                                    lastHapticIndex = near
                                    HapticUtil.tick(ctx)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                            onDragEnd = {
                                val targetIdx = nearestIndexForCenter(dragLeftPx + dragWidthPx / 2f)
                                dragVelocityTarget = 0f
                                isDragging = false
                                if (targetIdx != currentSelectedIndex) {
                                    currentOnSelect(currentItems[targetIdx].first)
                                }
                            },
                            onDragCancel = {
                                dragVelocityTarget = 0f
                                isDragging = false
                            },
                        )
                    }
                } else Modifier
            ),
    ) {
        // 底层弹性滑动胶囊：支持点击滑移与手指左右拖动变形
        if (targetRect != null && pillWidth > 0f) {
            val baseScale = 1f + 0.045f * dragProgress
            val stretchX = baseScale + 0.038f * velocityStretch
            val squeezeY = baseScale - 0.018f * velocityStretch
            Box(
                modifier = Modifier.matchParentSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .offset { IntOffset(pillLeft.roundToInt(), 0) }
                        .width(with(density) { pillWidth.toDp() })
                        .graphicsLayer {
                            scaleX = stretchX
                            scaleY = squeezeY
                        }
                        .then(
                            if (isMiuix) Modifier.shadow(1.5.dp, itemShape) else Modifier
                        )
                        .clip(itemShape)
                        .background(pillBg),
                )
            }
        }

        val activeVisualIdx = if (isDragging && isPrism) lastHapticIndex else selectedIndex
        Row(verticalAlignment = Alignment.CenterVertically) {
            items.forEachIndexed { idx, (key, label) ->
                val isSelected = idx == activeVisualIdx
                val textColor by animateColorAsState(
                    targetValue = when {
                        isSelected && isMiuix -> MaterialTheme.colorScheme.primary
                        isSelected -> MaterialTheme.colorScheme.onPrimary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animationSpec = if (isEink) androidx.compose.animation.core.snap()
                    else androidx.compose.animation.core.tween(160),
                    label = "segmented-text-color",
                )
                val fallbackBg = if (targetRect == null && isSelected) pillBg else Color.Transparent

                Box(
                    modifier = Modifier
                        .clip(itemShape)
                        .background(fallbackBg)
                        .onGloballyPositioned { coords ->
                            val x = coords.parentLayoutCoordinates?.localPositionOf(coords, androidx.compose.ui.geometry.Offset.Zero)?.x ?: 0f
                            val w = coords.size.width.toFloat()
                            if (itemRects[idx]?.first != x || itemRects[idx]?.second != w) {
                                itemRects[idx] = x to w
                            }
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!isSelected && !isEink) HapticUtil.tick(ctx)
                            onSelect(key)
                        }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = textColor,
                    )
                }
            }
        }
    }
}

/**
 * MiuiX 物理弹簧越界回弹修饰符（仅在 MiuiX 主题下启用，对标原生 HyperOS / LSPosed / CZeroX 丝滑阻尼手感）
 */
@Composable
fun Modifier.adaptiveOverScroll(): Modifier =
    if (!LocalEinkMode.current && LocalAppThemeStyle.current == AppThemeStyle.MiuiX) {
        this.overScrollVertical()
    } else {
        this
    }

private object ScrollPositionStore {
    val scrollOffsets = HashMap<String, Int>()
    val lazyPositions = HashMap<String, Pair<Int, Int>>()
}

@Composable
fun rememberPersistedScrollState(key: String): androidx.compose.foundation.ScrollState {
    val initial = remember(key) { ScrollPositionStore.scrollOffsets[key] ?: 0 }
    val state = androidx.compose.foundation.rememberScrollState(initial)
    DisposableEffect(key, state) {
        onDispose {
            ScrollPositionStore.scrollOffsets[key] = state.value
        }
    }
    return state
}

@Composable
fun rememberPersistedLazyListState(key: String): androidx.compose.foundation.lazy.LazyListState {
    val initial = remember(key) { ScrollPositionStore.lazyPositions[key] ?: (0 to 0) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState(
        initialFirstVisibleItemIndex = initial.first,
        initialFirstVisibleItemScrollOffset = initial.second,
    )
    DisposableEffect(key, state) {
        onDispose {
            ScrollPositionStore.lazyPositions[key] =
                state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
        }
    }
    return state
}
