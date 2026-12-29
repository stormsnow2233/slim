package com.storm.shijuan.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.ui.components.*
import com.storm.shijuan.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeSettingsScreen(store: Store, onBack: () -> Unit) {
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val miuixScrollBehavior = top.yukonga.miuix.kmp.basic.MiuixScrollBehavior()
    Scaffold(
        modifier = if (isMiuix) Modifier.nestedScroll(miuixScrollBehavior.nestedScrollConnection) else Modifier,
        containerColor = Color.Transparent,
        topBar = {
            if (isMiuix) top.yukonga.miuix.kmp.basic.SmallTopAppBar(title = "主题与字体", color = Color.Transparent, scrollBehavior = miuixScrollBehavior, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } })
            else TopAppBar(title = { Text("主题与字体") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent))
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .adaptiveOverScroll()
                .verticalScroll(rememberPersistedScrollState("settings_theme"))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GlobalFontSettingsCard(store = store)
            NewYear2027WallpaperCard(store = store)
            ThemeSettingsCard(
                currentStyle = store.currentThemeStyle,
                onStyleChange = { store.setAppThemeStyle(it) },
                currentMode = store.currentThemeMode,
                onModeChange = { store.setAppThemeMode(it) },
                customSeedColor = store.customThemeSeedColor,
                onCustomSeedColorChange = { store.saveCustomThemeSeedColor(it) },
            )
        }
    }
}

@Composable
private fun NewYear2027WallpaperCard(store: Store) {
    val ctx = LocalContext.current
    val isVeteran = remember(ctx, store.shelfTick, store.comicTick, store.finishedTick) {
        com.storm.shijuan.data.core.NewYear2027Manager.isVeteranUser(ctx, store)
    }
    if (!isVeteran) return
    val enabled = remember(store.newYearBgTick) { store.newYear2027BgEnabled() }
    val isEink = LocalEinkMode.current

    MiuixCardGroup {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = com.storm.shijuan.R.drawable.bg_new_year_2027_landscape),
                contentDescription = "欢度 2027 背景预览",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier
                    .width(84.dp)
                    .height(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = 1.dp,
                        color = Color(0xFFE7C17A).copy(alpha = 0.65f),
                        shape = RoundedCornerShape(12.dp),
                    ),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "老用户限定 · 欢度 2027！",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (isEink) "墨水屏模式下暂不显示壁纸" else "开启新年限定全局主题壁纸",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = enabled,
                onCheckedChange = { store.setNewYear2027BgEnabled(it) },
            )
        }
    }
}

@Composable
private fun GlobalFontSettingsCard(store: Store) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var fontOptions by remember(ctx) { mutableStateOf(com.storm.shijuan.data.storage.ReaderFontManager.listOptions(ctx)) }
    var importingFont by remember { mutableStateOf(false) }
    val activeFontId = store.globalFontId
    val activeFontFamily = remember(ctx, activeFontId) {
        com.storm.shijuan.data.storage.ReaderFontManager.resolveComposeFontFamily(ctx, activeFontId)
    }

    val fontPicker = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !importingFont) {
            importingFont = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { com.storm.shijuan.data.storage.ReaderFontManager.importFont(ctx, uri) }
                }
                importingFont = false
                result.onSuccess { added ->
                    fontOptions = com.storm.shijuan.data.storage.ReaderFontManager.listOptions(ctx)
                    store.saveGlobalFontId(added.id)
                    Toast.makeText(ctx, "已切换全局字体「${added.displayName}」", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: "无法导入该字体文件", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    MiuixCardGroup {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "全局字体",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "应用于书架、界面与默认正文",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(
                    enabled = !importingFont,
                    onClick = { fontPicker.launch(arrayOf("*/*")) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (importingFont) "导入中…" else "导入字体", fontSize = 12.sp)
                }
            }

            Spacer(Modifier.height(12.dp))

            // 实时效果预览卡
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = "拾卷 · 看小说，也看漫画",
                        fontFamily = activeFontFamily,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "水光潋滟晴方好，山色空蒙雨亦奇。1234567890",
                        fontFamily = activeFontFamily,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 可选字体芯片列表（每个标签用自身字体渲染预览）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                fontOptions.forEach { opt ->
                    val selected = activeFontId == opt.id
                    val previewFamily = remember(ctx, opt.id) {
                        com.storm.shijuan.data.storage.ReaderFontManager.resolveComposeFontFamily(ctx, opt.id)
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = androidx.compose.foundation.BorderStroke(
                            width = if (selected) 1.2.dp else 0.8.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                            },
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                if (activeFontId != opt.id) {
                                    store.saveGlobalFontId(opt.id)
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                start = 12.dp,
                                end = if (opt.isCustom) 6.dp else 12.dp,
                                top = 8.dp,
                                bottom = 8.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = opt.displayName,
                                fontFamily = previewFamily,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                            if (opt.isCustom) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            if (com.storm.shijuan.data.storage.ReaderFontManager.deleteCustomFont(ctx, opt.id)) {
                                                fontOptions = com.storm.shijuan.data.storage.ReaderFontManager.listOptions(ctx)
                                                if (store.globalFontId == opt.id) {
                                                    store.saveGlobalFontId(com.storm.shijuan.data.storage.ReaderFontManager.FONT_DEFAULT)
                                                }
                                                val rp = store.readerPrefs()
                                                if (rp.fontId == opt.id) {
                                                    store.saveReaderPrefs(rp.copy(fontId = com.storm.shijuan.data.storage.ReaderFontManager.FONT_DEFAULT))
                                                }
                                                Toast.makeText(ctx, "已删除字体「${opt.displayName}」", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "删除字体",
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeSettingsCard(
    currentStyle: Int,
    onStyleChange: (Int) -> Unit,
    currentMode: Int,
    onModeChange: (Int) -> Unit,
    customSeedColor: Int?,
    onCustomSeedColorChange: (Int?) -> Unit,
) {
    val isClassic = currentStyle == AppThemeStyle.Prism.id
    val effectiveSeed = customSeedColor?.let { Color(it) }
        ?: if (isClassic) PrismDefaultSeed else Color(0xFF3482FF)
    val selectedPreset = ThemePresets.list.firstOrNull { it.color.toArgb() == effectiveSeed.toArgb() }
    val effectiveHex = remember(effectiveSeed) { ThemeColorGenerator.colorToHex(effectiveSeed) }

    var showCustomPicker by remember { mutableStateOf(false) }

    // 将当前有效种子颜色分解为 HSL
    val currentHsl = remember(effectiveSeed) { ThemeColorGenerator.colorToHsl(effectiveSeed) }
    var hue by remember(effectiveSeed) { mutableFloatStateOf(currentHsl[0]) }
    var saturation by remember(effectiveSeed) { mutableFloatStateOf(currentHsl[1]) }
    var lightness by remember(effectiveSeed) { mutableFloatStateOf(currentHsl[2]) }

    val currentRgb = remember(effectiveSeed) { ThemeColorGenerator.colorToRgbInts(effectiveSeed) }
    var rInput by remember(effectiveSeed) { mutableStateOf(currentRgb.first.toString()) }
    var gInput by remember(effectiveSeed) { mutableStateOf(currentRgb.second.toString()) }
    var bInput by remember(effectiveSeed) { mutableStateOf(currentRgb.third.toString()) }

    var hexInput by remember(effectiveSeed) { mutableStateOf(ThemeColorGenerator.colorToHex(effectiveSeed)) }

    MiuixCardGroup {
        Column(modifier = Modifier.padding(16.dp)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Spacer(Modifier.height(14.dp))

            // ── 调色盘与协议色彩衍生 ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "主题调色盘",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.padding(vertical = 2.dp)
                        ) {
                            Text(
                                text = when {
                                    isClassic -> "Prism 协议"
                                    else -> "MiuiX 协议"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (isClassic) {
                            "以当前选定色为基准，依照 Prism 纸感协议自动拓展全套色阶"
                        } else {
                            "以当前选定色为基准，依照小米 MiuiX 规范自动拓展点睛与通透色阶"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (customSeedColor != null) {
                    TextButton(
                        onClick = { onCustomSeedColorChange(null) },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("恢复默认", fontSize = 12.sp)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 预设种子色块列表
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ThemePresets.list.forEach { preset ->
                    val isSelected = effectiveSeed.toArgb() == preset.color.toArgb()
                    val scale by animateFloatAsState(if (isSelected) 1.12f else 1f, label = "presetScale")
                    val borderColor by animateColorAsState(
                        if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Black.copy(alpha = 0.12f),
                        label = "presetBorder"
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .graphicsLayer(scaleX = scale, scaleY = scale)
                            .clip(CircleShape)
                            .semantics { contentDescription = preset.name }
                            .background(preset.color)
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = borderColor,
                                shape = CircleShape
                            )
                            .clickable {
                                onCustomSeedColorChange(preset.color.toArgb())
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = if (ThemeColorGenerator.calculateLuminance(preset.color) > 0.5f) Color.Black else Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 调色盘展开控制开关
            OutlinedButton(
                onClick = { showCustomPicker = !showCustomPicker },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.Palette, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (showCustomPicker) "收起精准调色盘" else "展开精准调色盘 (Canva色轮/RGB/Hex)")
            }

            // 自定义调色盘面板
            AnimatedVisibility(
                visible = showCustomPicker,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column {
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = effectiveSeed.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, effectiveSeed.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(18.dp).clip(CircleShape).background(effectiveSeed))
                                Spacer(Modifier.width(8.dp))
                                Text(effectiveHex, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                selectedPreset?.let {
                                    Spacer(Modifier.width(8.dp))
                                    Text(it.name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        // 1. Canva 可画交互色轮
                        Text(
                            text = "Canva 交互色轮 (触控拖拽选择色相与饱和度)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        ColorWheel(
                            hue = hue,
                            saturation = saturation,
                            lightness = lightness,
                            onHslChange = { h, s ->
                                hue = h
                                saturation = s
                                val newC = ThemeColorGenerator.hslToColor(hue, saturation, lightness)
                                onCustomSeedColorChange(newC.toArgb())
                            },
                            wheelSize = 190.dp
                        )
                        Spacer(Modifier.height(12.dp))

                        // 2. 明度 (Lightness) 微调滑块
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                "明暗度 (Lightness): ${(lightness * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelMedium
                            )
                            AdaptiveSlider(
                                value = lightness,
                                onValueChange = {
                                    lightness = it
                                    val newC = ThemeColorGenerator.hslToColor(hue, saturation, lightness)
                                    onCustomSeedColorChange(newC.toArgb())
                                },
                                valueRange = 0.2f..0.85f,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Spacer(Modifier.height(6.dp))

                        // 3. 可填入的 RGB 分量数值 (0~255)
                        Column(Modifier.fillMaxWidth()) {
                            Text("RGB 颜色数值 (0~255)：", style = MaterialTheme.typography.labelMedium)
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = rInput,
                                    onValueChange = { if (it.length <= 3 && it.all { c -> c.isDigit() }) rInput = it },
                                    label = { Text("R", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                OutlinedTextField(
                                    value = gInput,
                                    onValueChange = { if (it.length <= 3 && it.all { c -> c.isDigit() }) gInput = it },
                                    label = { Text("G", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                OutlinedTextField(
                                    value = bInput,
                                    onValueChange = { if (it.length <= 3 && it.all { c -> c.isDigit() }) bInput = it },
                                    label = { Text("B", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                Button(
                                    onClick = {
                                        val r = rInput.toIntOrNull()?.coerceIn(0, 255) ?: 0
                                        val g = gInput.toIntOrNull()?.coerceIn(0, 255) ?: 0
                                        val b = bInput.toIntOrNull()?.coerceIn(0, 255) ?: 0
                                        val c = ThemeColorGenerator.rgbToColor(r, g, b)
                                        onCustomSeedColorChange(c.toArgb())
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("应用RGB")
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        // 4. Hex 输入框
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = hexInput,
                                onValueChange = { hexInput = it },
                                isError = hexInput.isNotBlank() && ThemeColorGenerator.parseHexColorOrNull(hexInput) == null,
                                supportingText = if (hexInput.isNotBlank() && ThemeColorGenerator.parseHexColorOrNull(hexInput) == null) {
                                    { Text("请输入有效的 Hex 颜色，例如 #3482FF") }
                                } else null,
                                label = { Text("颜色代码 (Hex)") },
                                placeholder = { Text("#3482FF") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Button(
                                enabled = ThemeColorGenerator.parseHexColorOrNull(hexInput) != null,
                                onClick = {
                                    val parsed = ThemeColorGenerator.parseHexColorOrNull(hexInput)
                                    if (parsed != null) {
                                        onCustomSeedColorChange(parsed.toArgb())
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("应用Hex")
                            }
                        }
                    }
                }
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── 当前协议衍生色彩阶梯动态预览条 ──
            val isDarkCurrent = when (currentMode) {
                1 -> false
                2 -> true
                else -> androidx.compose.foundation.isSystemInDarkTheme()
            }
            val previewScheme = remember(effectiveSeed, isClassic, isDarkCurrent) {
                when {
                    isClassic -> PrismColors.scheme(effectiveSeed, isDarkCurrent, PrismColorStyle.Vivid)
                    else -> ThemeColorGenerator.generateMiuixScheme(effectiveSeed, isDarkCurrent).first
                }
            }

            Text(
                text = "${when { isClassic -> "Prism 协议"; else -> "MiuiX 极简协议" }} 衍生色谱：",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))

            val stripShape = RoundedCornerShape(8.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .clip(stripShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, stripShape)
            ) {
                listOf(
                    "主色" to previewScheme.primary,
                    "容器" to previewScheme.primaryContainer,
                    "次级" to previewScheme.secondary,
                    "表面" to previewScheme.surface,
                    "线条" to previewScheme.outline
                ).forEach { (label, color) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(color),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (ThemeColorGenerator.calculateLuminance(color) > 0.5f) Color(0xFF1F1F1F) else Color.White
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Spacer(Modifier.height(14.dp))

            // 深色模式偏好
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "深色模式偏好",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = when (currentMode) {
                            1 -> "始终浅色视觉"
                            2 -> "始终暗夜视觉"
                            else -> "跟随系统自动切换"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MiuixSegmentedPicker(
                    items = listOf(
                        AppThemeMode.System.id to "系统",
                        AppThemeMode.Light.id to "浅色",
                        AppThemeMode.Dark.id to "深色"
                    ),
                    selectedItem = currentMode,
                    onSelect = onModeChange
                )
            }
        }
    }
}

@Composable
internal fun ThemeStyleCard(
    modifier: Modifier = Modifier,
    title: String,
    paletteColors: List<Color>,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism
    val cardShape = RoundedCornerShape(if (isPrism) 16.dp else 14.dp)
    val borderColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, label = "styleBorder")
    val containerBg by animateColorAsState(
        when {
            isPrism && selected -> prismCardColor()
            isPrism -> MaterialTheme.colorScheme.surfaceContainerHigh
            selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        label = "styleBackground",
    )

    Surface(
        modifier = modifier
            .clip(cardShape)
            .clickable(onClick = onClick),
        shape = cardShape,
        border = if (isPrism) null else BorderStroke(if (selected) 2.dp else 1.dp, borderColor),
        color = containerBg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 92.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 色彩展示
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    paletteColors.forEach { c ->
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(c)
                                .then(
                                    if (isPrism) Modifier
                                    else Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), CircleShape)
                                )
                        )
                    }
                }
                if (selected) {
                    if (isPrism) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = "已选中",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    } else {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = "已选中",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                fontSize = 20.sp,
                lineHeight = 24.sp,
                fontWeight = if (isPrism) FontWeight.Medium else FontWeight.Bold,
                color = if (selected && !isPrism) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

