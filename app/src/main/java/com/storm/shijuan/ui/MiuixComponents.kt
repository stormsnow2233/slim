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
    } else if (LocalMd2Mode.current) {
        val trackColor by animateColorAsState(
            targetValue = if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.50f)
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
            label = "md2-switch-track",
        )
        val thumbColor by animateColorAsState(
            targetValue = if (checked) MaterialTheme.colorScheme.primary
            else Color(0xFFFAFAFA),
            label = "md2-switch-thumb",
        )
        val thumbOffset by animateDpAsState(
            targetValue = if (checked) 16.dp else 0.dp,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 580f),
            label = "md2-switch-offset",
        )
        Box(
            modifier = modifier
                .size(width = 36.dp, height = 24.dp)
                .then(
                    if (onCheckedChange != null && enabled) {
                        Modifier.toggleable(
                            value = checked,
                            role = Role.Switch,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onValueChange = onCheckedChange,
                        )
                    } else Modifier
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(CircleShape)
                    .background(trackColor),
            )
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(20.dp)
                    .shadow(2.dp, CircleShape)
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    } else {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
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
        val md2 = LocalMd2Mode.current
        val expressive = LocalM3ExpressiveEnabled.current
        val cardShape = when {
            md2 -> RoundedCornerShape(4.dp)
            expressive -> MaterialTheme.shapes.large
            else -> RoundedCornerShape(16.dp)
        }
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .clip(cardShape),
            shape = cardShape,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = if (expressive && !md2) 2.dp else 0.dp,
            shadowElevation = if (md2) 2.dp else 0.dp
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content
            )
        }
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
        val isMd2 = LocalMd2Mode.current
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = if (isMd2) 14.dp else 13.dp)
        ) {
            if (icon != null) {
                if (isMd2) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (iconTint == MaterialTheme.colorScheme.primary) MaterialTheme.colorScheme.onSurfaceVariant else iconTint,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(20.dp))
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(iconBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                }
            }

            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 16.sp
                    )
                }
            }

            if (endAction != null) {
                Spacer(Modifier.width(8.dp))
                endAction()
            } else if (onClick != null && !isMd2) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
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
    val isMd2 = LocalMd2Mode.current
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isMd2) 0.7f else 0.35f),
        modifier = if (isMd2) Modifier else Modifier.padding(start = if (hasIcon) 66.dp else 16.dp, end = 16.dp)
    )
}

/**
 * MiuiX 风格分组标题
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
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp)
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
        val isMd2 = LocalMd2Mode.current
        Slider(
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
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = if (isMd2) MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            ),
            thumb = {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    shadowElevation = 2.dp,
                    modifier = Modifier.size(if (isMd2) 14.dp else 20.dp)
                ) {}
            },
            track = { sliderState ->
                SliderDefaults.Track(
                    sliderState = sliderState,
                    modifier = Modifier.height(if (isMd2) 3.dp else 5.dp),
                    thumbTrackGapSize = 0.dp,
                    drawStopIndicator = null
                )
            }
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
    trackColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f),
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
    } else if (LocalMd2Mode.current) {
        LinearProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Butt,
        )
    } else {
        LinearProgressIndicator(
            progress = progress,
            modifier = modifier.clip(RoundedCornerShape(3.dp)),
            color = color,
            trackColor = trackColor
        )
    }
}

/**
 * MiuiX 悬浮药丸分段选择器（HyperOS 控制中心 / 设置风格）
 */
@Composable
fun <T> MiuixSegmentedPicker(
    items: List<Pair<T, String>>,
    selectedItem: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isMd2 = LocalMd2Mode.current
    val outerShape = if (isMd2) RoundedCornerShape(4.dp) else RoundedCornerShape(22.dp)
    val itemShape = if (isMd2) RoundedCornerShape(2.dp) else RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .clip(outerShape)
            .background(
                if (isMd2) MaterialTheme.colorScheme.surface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
            )
            .then(
                if (isMd2) Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f), outerShape)
                else Modifier
            )
            .padding(if (isMd2) 2.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { (key, label) ->
            val isSelected = selectedItem == key
            val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX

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
                    .clip(itemShape)
                    .then(
                        if (isSelected && isMiuix) {
                            Modifier.shadow(1.5.dp, itemShape)
                        } else Modifier
                    )
                    .background(pillBg)
                    .clickable { onSelect(key) }
                    .padding(horizontal = if (isMd2) 12.dp else 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = textColor
                )
            }
        }
    }
}

/**
 * MiuiX 物理弹簧越界回弹修饰符（仅在 MiuiX 主题下启用，对标原生 HyperOS / LSPosed / CZeroX 丝滑阻尼手感）
 */
@Composable
fun Modifier.adaptiveOverScroll(): Modifier =
    if (LocalAppThemeStyle.current == AppThemeStyle.MiuiX && !LocalEinkMode.current) {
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
