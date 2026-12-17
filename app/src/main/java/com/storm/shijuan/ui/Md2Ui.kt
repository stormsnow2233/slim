package com.storm.shijuan.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Md2CardShape = RoundedCornerShape(4.dp)
val Md2ButtonShape = RoundedCornerShape(2.dp)
val Md2DialogShape = RoundedCornerShape(4.dp)
val Md2SheetShape = RoundedCornerShape(0.dp)
val Md2ChipShape = RoundedCornerShape(4.dp)

@Composable
fun md2BarBackgroundColor(): Color {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return if (isDark) Color(0xFF212121) else MaterialTheme.colorScheme.primary
}

@Composable
fun md2BarContentColor(bg: Color = md2BarBackgroundColor()): Color {
    return if (ThemeColorGenerator.calculateLuminance(bg) > 0.55f) Color(0xFF212121) else Color.White
}

@Composable
fun adaptiveCorner(normal: Dp, md2: Dp = 4.dp): Dp =
    if (LocalMd2Mode.current) md2 else normal

@Composable
fun adaptiveShape(normal: Dp, md2: Dp = 4.dp): RoundedCornerShape =
    RoundedCornerShape(adaptiveCorner(normal, md2))

@Composable
fun adaptiveButtonShape(normal: Dp = 10.dp): Shape =
    if (LocalMd2Mode.current) Md2ButtonShape else RoundedCornerShape(normal)

@Composable
fun adaptiveDialogShape(normal: Dp = 24.dp): RoundedCornerShape =
    if (LocalMd2Mode.current) Md2DialogShape else RoundedCornerShape(normal)

@Composable
fun adaptiveDialogColor(): Color =
    if (LocalMd2Mode.current) MaterialTheme.colorScheme.surface else AlertDialogDefaults.containerColor

@Composable
fun adaptiveDialogTonalElevation(): Dp =
    if (LocalMd2Mode.current) 0.dp else AlertDialogDefaults.TonalElevation

@Composable
fun md2ButtonElevation(): ButtonElevation? =
    if (LocalMd2Mode.current) ButtonDefaults.buttonElevation(defaultElevation = 2.dp, pressedElevation = 6.dp)
    else ButtonDefaults.buttonElevation()

/**
 * 经典 Material Design 2 Toolbar（Android 6/7/9 实色顶栏，4dp 投影，白色 20sp Medium 标题与图标）
 */
@Composable
fun Md2TopAppBar(
    title: String? = null,
    subtitle: String? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    titleContent: (@Composable RowScope.() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomContent: (@Composable () -> Unit)? = null,
    elevation: Dp = 4.dp,
) {
    val bg = md2BarBackgroundColor()
    val fg = md2BarContentColor(bg)
    Surface(
        color = bg,
        contentColor = fg,
        shadowElevation = elevation,
        tonalElevation = 0.dp,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (navigationIcon != null) {
                        navigationIcon()
                    } else {
                        Spacer(Modifier.width(12.dp))
                    }
                    if (titleContent != null) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            content = titleContent,
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                        ) {
                            Text(
                                text = title.orEmpty(),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = fg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Text(
                                    text = subtitle,
                                    fontSize = 12.sp,
                                    color = fg.copy(alpha = 0.82f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    actions()
                }
                bottomContent?.invoke()
            }
        }
    }
}

/**
 * 经典 Material Design 2 Toolbar 内嵌白卡搜索栏（Play Store / Android 7 风格）
 */
@Composable
fun Md2ToolbarSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    onClear: (() -> Unit)? = null,
) {
    val bg = MaterialTheme.colorScheme.surface
    val fg = MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = modifier.height(40.dp),
        shape = Md2ButtonShape,
        color = bg,
        shadowElevation = 2.dp,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = fg.copy(alpha = 0.55f),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 14.sp,
                        color = fg.copy(alpha = 0.50f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = fg,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    modifier = inputModifier.fillMaxWidth(),
                )
            }
            if (value.isNotEmpty() && onClear != null) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清空",
                        tint = fg.copy(alpha = 0.65f),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}

/**
 * 适配 MD2 / MD3 的底部抽屉（MD2 下无顶部圆角与 M3 拖拽药丸）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val isMd2 = LocalMd2Mode.current
    if (isMd2) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            shape = Md2SheetShape,
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            dragHandle = null,
            content = content,
        )
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            content = content,
        )
    }
}

/**
 * 适配 MD2 / MD3 的筛选芯片（MD2 为 4dp 方角描边卡片）
 */
@Composable
fun AdaptiveFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    if (LocalMd2Mode.current) {
        Surface(
            modifier = modifier,
            onClick = onClick,
            shape = Md2ChipShape,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
            shadowElevation = if (selected) 2.dp else 0.dp,
            tonalElevation = 0.dp,
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            )
        }
    } else {
        FilterChip(
            selected = selected,
            onClick = onClick,
            modifier = modifier,
            label = { Text(label, fontSize = 12.sp) },
        )
    }
}

@Composable
fun Md2BackIconButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "返回",
        )
    }
}
