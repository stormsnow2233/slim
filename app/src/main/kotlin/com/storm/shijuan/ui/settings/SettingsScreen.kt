package com.storm.shijuan.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.BuildConfig
import com.storm.shijuan.data.core.ReleaseInfo
import com.storm.shijuan.data.core.UpdateManager
import com.storm.shijuan.data.model.PAGE_MODE_CURL
import com.storm.shijuan.data.model.PAGE_MODE_MANGA
import com.storm.shijuan.data.model.PAGE_MODE_SCROLL
import com.storm.shijuan.data.model.PAGE_MODE_SLIDE
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.data.sync.ShijuanBackup
import com.storm.shijuan.ui.components.*
import com.storm.shijuan.ui.reader.PageTurnModeGrid
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    store: Store,
    onBack: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenCache: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenTheme: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onOpenExperimentalSettings: () -> Unit = {},
    onOpenLocalTtsModels: () -> Unit = {},
    onOpenCloudSync: () -> Unit = {},
    jmEnabled: Boolean,
    onJmEnabledChanged: (Boolean) -> Unit,
    onShowUpdate: (ReleaseInfo) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var prefs by remember { mutableStateOf(store.readerPrefs()) }
    var autoCheck by remember { mutableStateOf(store.autoCheckUpdate()) }
    var comicMode by remember { mutableStateOf(store.comicMode()) }
    var comicZoom by remember { mutableStateOf(store.comicZoom()) }
    var checking by remember { mutableStateOf(false) }
    var checkStatusText by remember { mutableStateOf("") }
    var jmClickCount by remember { mutableIntStateOf(0) }
    var jmLastClickTime by remember { mutableLongStateOf(0L) }
    var jmUnlockMessage by remember { mutableStateOf<String?>(null) }

    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val miuixScrollBehavior = top.yukonga.miuix.kmp.basic.MiuixScrollBehavior()

    Scaffold(
            modifier = if (isMiuix) Modifier.nestedScroll(miuixScrollBehavior.nestedScrollConnection) else Modifier,
            containerColor = Color.Transparent,
            snackbarHost = {
                jmUnlockMessage?.let { message ->
                    LaunchedEffect(message) {
                        delay(2_000L)
                        if (jmUnlockMessage == message) jmUnlockMessage = null
                    }
                    Text(
                        text = message,
                        modifier = Modifier
                            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp)
                            .background(MaterialTheme.colorScheme.inverseSurface, CircleShape)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            topBar = {
                if (isMiuix) {
                    top.yukonga.miuix.kmp.basic.SmallTopAppBar(
                        title = "设置",
                        color = Color.Transparent,
                        scrollBehavior = miuixScrollBehavior,
                        navigationIcon = {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                            }
                        },
                    )
                } else {
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    Surface(
                        color = Color.Transparent,
                    ) {
                        TopAppBar(
                            title = {
                                Text(
                                    "设置",
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                titleContentColor = MaterialTheme.colorScheme.onSurface,
                                navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .adaptiveOverScroll()
                .verticalScroll(rememberPersistedScrollState("settings_main"))
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            // ── 外观与主题 ──
            MiuixSectionHeader("外观与主题")
            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = "主题与字体",
                    subtitle = "调色盘、显示模式与全局字体",
                    icon = Icons.Rounded.Palette,
                    onClick = onOpenTheme,
                )
                MiuixDivider(hasIcon = true)
                MiuixSwitchPreference(
                    title = "看板娘 SLIM酱",
                    subtitle = "迎宾动画、书架互动与阅读陪伴",
                    icon = Icons.Rounded.AutoAwesome,
                    checked = store.isMascotEnabled,
                    onCheckedChange = { store.saveMascotEnabled(it) },
                )
                MiuixDivider(hasIcon = true)
                Column(Modifier.padding(16.dp)) {
                    Text("主题风格", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ThemeStyleCard(
                            modifier = Modifier.weight(1f),
                            title = "Prism",
                            paletteColors = listOf(Color(0xFFF0F3FA), Color(0xFF4F6EF7), Color(0xFF0F172A)),
                            selected = store.currentThemeStyle == AppThemeStyle.Prism.id,
                            onClick = { store.setAppThemeStyle(AppThemeStyle.Prism.id) },
                        )
                        ThemeStyleCard(
                            modifier = Modifier.weight(1f),
                            title = "MiuiX 极简",
                            paletteColors = listOf(Color(0xFFF7F7F7), Color(0xFF3482FF), Color(0xFF00C4B4)),
                            selected = store.currentThemeStyle == AppThemeStyle.MiuiX.id,
                            onClick = { store.setAppThemeStyle(AppThemeStyle.MiuiX.id) },
                        )
                    }
                }
            }

            // ── 书源管理 ──
            MiuixSectionHeader("书源与内容")
            val enabledCount = remember { store.enabledSources().size }
            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = "书源管理",
                    subtitle = "已启用 $enabledCount 个书源",
                    icon = Icons.Rounded.Layers,
                    onClick = onOpenSources,
                )
                if (jmEnabled) {
                    MiuixDivider(hasIcon = true)
                    MiuixSwitchPreference(
                        title = "JM源",
                        subtitle = "关闭后隐藏侧边栏入口和此开关",
                        icon = Icons.Rounded.AutoAwesome,
                        checked = jmEnabled,
                        onCheckedChange = { enabled ->
                            jmUnlockMessage = null
                            onJmEnabledChanged(enabled)
                        },
                    )
                }
            }

            // ── 小说阅读偏好 ──
            MiuixSectionHeader("小说阅读偏好")
            MiuixCardGroup {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "正文字号",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "${prefs.fontSize.toInt()} sp",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    MiuixSlider(
                        value = prefs.fontSize,
                        onValueChange = {
                            val rounded = it.roundToInt().toFloat()
                            if (rounded != prefs.fontSize) {
                                prefs = prefs.copy(fontSize = rounded)
                                store.saveReaderPrefs(prefs)
                            }
                        },
                        valueRange = 14f..30f,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "正文行距",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "${String.format(java.util.Locale.US, "%.2f", prefs.lineHeight)} 倍",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    MiuixSlider(
                        value = prefs.lineHeight,
                        onValueChange = {
                            val rounded = ((it * 20).roundToInt() / 20f)
                            if (rounded != prefs.lineHeight) {
                                prefs = prefs.copy(lineHeight = rounded)
                                store.saveReaderPrefs(prefs)
                            }
                        },
                        valueRange = 1.2f..2.4f,
                    )
                }

                MiuixDivider(hasIcon = false)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        "翻页模式",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        when (prefs.pageMode) {
                            PAGE_MODE_SCROLL -> "上下连续平滑滚动"
                            PAGE_MODE_MANGA -> "日漫从右向左翻页"
                            PAGE_MODE_CURL -> "3D 仿真卷页翻书动画"
                            else -> "左右滑动/点击翻页"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    PageTurnModeGrid(
                        items = listOf(
                            PAGE_MODE_SCROLL to "上下滚动",
                            PAGE_MODE_SLIDE to "左右翻页",
                            PAGE_MODE_MANGA to "日漫翻书",
                            PAGE_MODE_CURL to "仿真翻书",
                        ),
                        selectedItem = prefs.pageMode,
                        onSelect = { mode ->
                            if (prefs.pageMode != mode) {
                                prefs = prefs.copy(pageMode = mode)
                                store.saveReaderPrefs(prefs)
                            }
                        }
                    )
                }
                MiuixDivider(hasIcon = false)
                var ttsEngineMode by remember { mutableStateOf(store.ttsEngineMode()) }
                var showTtsEngineDialog by remember { mutableStateOf(false) }

                val onnxRevision = com.storm.shijuan.data.tts.MobeiModelManager.modelRevision
                val isOnnxDownloading = com.storm.shijuan.data.tts.MobeiModelManager.isDownloading
                val onnxProgress = com.storm.shijuan.data.tts.MobeiModelManager.downloadProgress
                val localModelReady = remember(onnxRevision) {
                    com.storm.shijuan.data.tts.MobeiModelManager.isModelReady(ctx)
                }
                val localSummary = remember(onnxRevision) {
                    com.storm.shijuan.data.tts.MobeiModelManager.installedSummary(ctx)
                }

                MiuixPreferenceItem(
                    title = "转文字引擎",
                    subtitle = if (isOnnxDownloading) {
                        "正在后台下载 ${(onnxProgress * 100).toInt()}%"
                    } else {
                        "使用内置漠北引擎或是切换系统 TTS"
                    },
                    icon = Icons.Rounded.RecordVoiceOver,
                    onClick = {
                        ttsEngineMode = store.ttsEngineMode()
                        showTtsEngineDialog = true
                    },
                )
                if (showTtsEngineDialog) {
                    AdaptiveDialog(
                        onDismissRequest = { showTtsEngineDialog = false },
                        title = { Text("转文字引擎", fontWeight = FontWeight.Bold) },
                        text = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // 1. 漠北本地 ONNX 引擎（纯离线自研推理）
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            if (localModelReady) {
                                                ttsEngineMode = "local_onnx"
                                                store.setTtsEngineMode("local_onnx")
                                                com.storm.shijuan.data.tts.TtsPlayer.setEngineMode("local_onnx", store)
                                                showTtsEngineDialog = false
                                            } else {
                                                showTtsEngineDialog = false
                                                onOpenLocalTtsModels()
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = ttsEngineMode == "local_onnx", onClick = null)
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "漠北本地 ONNX 引擎（离线）",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            when {
                                                isOnnxDownloading -> "下载中 ${(onnxProgress * 100).toInt()}%，点下方查看"
                                                localModelReady -> "已就绪 $localSummary"
                                                else -> "纯本地推理，需下载语音包"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                // 二级菜单快捷入口：查看下载进度、增补男声包、导入/管理离线模型
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            showTtsEngineDialog = false
                                            onOpenLocalTtsModels()
                                        }
                                        .padding(start = 42.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (isOnnxDownloading) {
                                            "查看后台下载进度 (${(onnxProgress * 100).toInt()}%)"
                                        } else {
                                            "管理本地语音包与音色"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                // 2. 系统 TTS
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            ttsEngineMode = "system"
                                            store.setTtsEngineMode("system")
                                            com.storm.shijuan.data.tts.TtsPlayer.setEngineMode("system", store)
                                            showTtsEngineDialog = false
                                        }
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = ttsEngineMode == "system", onClick = null)
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("系统 TTS", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text("手机系统自带语音，纯离线可用", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showTtsEngineDialog = false }) { Text("确定") }
                        },
                    )
                }
            }

            // ── 漫画阅读偏好 ──
            MiuixSectionHeader("漫画阅读偏好")
            MiuixCardGroup {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        "漫画翻页方式",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        when (comicMode) {
                            "scroll" -> "当前为上下瀑布流连续滚动"
                            "manga" -> "当前为日漫从右向左翻页"
                            "curl" -> "当前为 3D 仿真翻书"
                            else -> "当前为左右章内翻页"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    PageTurnModeGrid(
                        items = listOf(
                            "scroll" to "上下滚动",
                            "page" to "左右翻页",
                            "manga" to "日漫翻书",
                            "curl" to "仿真翻书",
                        ),
                        selectedItem = comicMode,
                        onSelect = { newMode ->
                            if (comicMode != newMode) {
                                comicMode = newMode
                                store.setComicMode(newMode)
                            }
                        }
                    )
                }
                MiuixDivider(hasIcon = true)
                MiuixSwitchPreference(
                    title = "手势缩放支持",
                    subtitle = "允许放大缩小手势",
                    icon = Icons.Rounded.ZoomIn,
                    checked = comicZoom,
                    onCheckedChange = { zoom ->
                        comicZoom = zoom
                        store.setComicZoom(zoom)
                    }
                )
            }

            // ── 网络与存储 ──
            MiuixSectionHeader("网络与存储")
            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = "网络设置",
                    subtitle = "配置自定义代理",
                    icon = Icons.Rounded.Wifi,
                    onClick = onOpenNetwork
                )
                MiuixDivider(hasIcon = true)
                MiuixPreferenceItem(
                    title = "下载",
                    subtitle = "查看已离线内容与清理缓存",
                    icon = Icons.Rounded.CleaningServices,
                    onClick = onOpenCache
                )
                MiuixDivider(hasIcon = true)
                var showClearHistoryConfirm by remember { mutableStateOf(false) }
                MiuixPreferenceItem(
                    title = "清空搜索历史",
                    subtitle = "清除搜索框历史关键词",
                    icon = Icons.Rounded.History,
                    onClick = { showClearHistoryConfirm = true }
                )
                if (showClearHistoryConfirm) {
                    AdaptiveDialog(
                        onDismissRequest = { showClearHistoryConfirm = false },
                        title = { Text("清空搜索历史") },
                        text = { Text("确定要清空全部搜索历史记录吗？") },
                        confirmButton = {
                            TextButton(onClick = {
                                showClearHistoryConfirm = false
                                store.clearHistory()
                                Toast.makeText(ctx, "搜索历史已清空", Toast.LENGTH_SHORT).show()
                            }) {
                                Text("清空", color = MaterialTheme.colorScheme.error)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showClearHistoryConfirm = false }) {
                                Text("取消")
                            }
                        },
                    )
                }
            }

            // ── 备份与恢复 ──
            MiuixSectionHeader("备份与恢复")
            var pendingBackup by remember { mutableStateOf<ShijuanBackup.BackupData?>(null) }
            var transferState by remember { mutableStateOf<BackupTransferState?>(null) }
            val exportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/octet-stream")
            ) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                scope.launch {
                    transferState = BackupTransferState(BackupTransferMode.EXPORT, progress = 0.2f)
                    val res = runCatching {
                        val bytes = withContext(Dispatchers.IO) {
                            ShijuanBackup.exportToBytes(store)
                        }
                        transferState = BackupTransferState(BackupTransferMode.EXPORT, progress = 0.65f)
                        withContext(Dispatchers.IO) {
                            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(bytes)
                                out.flush()
                            } ?: error("无法写入目标文件")
                        }
                        store.shelf().size to store.comicShelf().size
                    }
                    res.onSuccess { (novels, comics) ->
                        transferState = BackupTransferState(BackupTransferMode.EXPORT, progress = 1f)
                        delay(260L)
                        transferState = BackupTransferState(
                            mode = BackupTransferMode.EXPORT,
                            progress = 1f,
                            done = true,
                            toastMessage = "已导出书架（$novels 本小说，$comics 部漫画）",
                        )
                    }.onFailure {
                        transferState = null
                        Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val importLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                scope.launch {
                    transferState = BackupTransferState(BackupTransferMode.IMPORT, progress = 0.35f)
                    val res = runCatching {
                        withContext(Dispatchers.IO) {
                            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                ?: error("无法读取文件")
                            ShijuanBackup.parseFromBytes(bytes)
                        }
                    }
                    res.onSuccess { parsed ->
                        transferState = null
                        pendingBackup = parsed
                    }.onFailure {
                        transferState = null
                        Toast.makeText(ctx, "导入失败：${it.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            MiuixCardGroup {
                val syncCfg = remember(store.shelfTick) { store.cloudSyncConfig() }
                val syncSubtitle = when (syncCfg.provider) {
                    com.storm.shijuan.data.sync.CloudSyncProvider.NONE -> "同步码与 WebDAV 跨端同步"
                    com.storm.shijuan.data.sync.CloudSyncProvider.OFFICIAL_D1 ->
                        if (syncCfg.autoSync) "官方云同步，自动同步已开启" else "官方云同步，仅手动同步"
                    com.storm.shijuan.data.sync.CloudSyncProvider.WEBDAV ->
                        if (syncCfg.autoSync) "WebDAV，自动同步已开启" else "WebDAV，仅手动同步"
                }
                MiuixPreferenceItem(
                    title = "云同步",
                    subtitle = syncSubtitle,
                    icon = Icons.Rounded.CloudSync,
                    onClick = onOpenCloudSync,
                )
                MiuixDivider(hasIcon = true)
                MiuixPreferenceItem(
                    title = "导出书架",
                    subtitle = "导出书架为 .shijuan 格式",
                    icon = Icons.Rounded.Upload,
                    onClick = {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                        exportLauncher.launch("shijuan_shelf_$stamp.shijuan")
                    },
                )
                MiuixDivider(hasIcon = true)
                MiuixPreferenceItem(
                    title = "导入书架",
                    subtitle = "从 .shijuan 备份恢复书架",
                    icon = Icons.Rounded.Download,
                    onClick = {
                        importLauncher.launch(arrayOf("*/*"))
                    },
                )
            }
            pendingBackup?.let { backup ->
                val dateText = remember(backup.exportedAt) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(backup.exportedAt))
                }
                AdaptiveDialog(
                    onDismissRequest = { pendingBackup = null },
                    title = { Text("恢复 .shijuan 书架备份") },
                    text = {
                        Text(
                            "备份时间：$dateText\n" +
                                "包含 ${backup.novels.size} 本小说、${backup.comics.size} 部漫画。\n\n" +
                                "请选择导入方式："
                        )
                    },
                    confirmButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                pendingBackup = null
                                scope.launch {
                                    transferState = BackupTransferState(BackupTransferMode.IMPORT, progress = 0.35f)
                                    delay(160L)
                                    val res = ShijuanBackup.applyBackup(store, backup, overwrite = true)
                                    transferState = BackupTransferState(BackupTransferMode.IMPORT, progress = 1f)
                                    delay(260L)
                                    transferState = BackupTransferState(
                                        mode = BackupTransferMode.IMPORT,
                                        progress = 1f,
                                        done = true,
                                        toastMessage = "已覆盖恢复：${res.totalNovels} 本小说，${res.totalComics} 部漫画",
                                    )
                                }
                            }) {
                                Text("覆盖恢复", color = MaterialTheme.colorScheme.error)
                            }
                            TextButton(onClick = {
                                pendingBackup = null
                                scope.launch {
                                    transferState = BackupTransferState(BackupTransferMode.IMPORT, progress = 0.35f)
                                    delay(160L)
                                    val res = ShijuanBackup.applyBackup(store, backup, overwrite = false)
                                    transferState = BackupTransferState(BackupTransferMode.IMPORT, progress = 1f)
                                    delay(260L)
                                    transferState = BackupTransferState(
                                        mode = BackupTransferMode.IMPORT,
                                        progress = 1f,
                                        done = true,
                                        toastMessage = "已合并导入：新增 ${res.addedNovels} 本小说、${res.addedComics} 部漫画",
                                    )
                                }
                            }) {
                                Text("合并导入")
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingBackup = null }) {
                            Text("取消")
                        }
                    },
                )
            }
            transferState?.let { state ->
                BackupProgressDialog(
                    state = state,
                    onFinished = {
                        val msg = state.toastMessage
                        transferState = null
                        if (!msg.isNullOrBlank()) {
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }

            // ── 软件更新 ──
            MiuixSectionHeader("版本与更新")
            MiuixCardGroup {
                MiuixSwitchPreference(
                    title = "自动获取更新",
                    subtitle = "在App启动时自动获取更新",
                    icon = Icons.Rounded.Sync,
                    checked = autoCheck,
                    onCheckedChange = { checked ->
                        autoCheck = checked
                        store.setAutoCheckUpdate(checked)
                    }
                )
                MiuixDivider(hasIcon = true)
                MiuixPreferenceItem(
                    title = "检查更新",
                    subtitle = when {
                        checking -> "正在连接 GitHub 最新 Release…"
                        checkStatusText.isNotBlank() -> checkStatusText
                        else -> "当前版本 v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"
                    },
                    icon = Icons.Rounded.Update,
                    onClick = {
                        if (!jmEnabled) {
                            val now = System.currentTimeMillis()
                            jmClickCount = if (now - jmLastClickTime <= 1800L) jmClickCount + 1 else 1
                            jmLastClickTime = now
                            if (jmClickCount >= 10) {
                                jmClickCount = 0
                                onJmEnabledChanged(true)
                                Toast.makeText(ctx, "JM 源已解锁", Toast.LENGTH_SHORT).show()
                                return@MiuixPreferenceItem
                            }
                        }
                        if (checking) return@MiuixPreferenceItem
                        checking = true
                        checkStatusText = "正在检查更新…"
                        scope.launch {
                            UpdateManager.checkUpdate().fold(
                                onSuccess = { info ->
                                    checking = false
                                    if (info.hasUpdate) {
                                        checkStatusText = "发现新版本 ${info.tagName}"
                                        onShowUpdate(info)
                                    } else {
                                        checkStatusText = "当前已是最新版本 (v${BuildConfig.VERSION_NAME})"
                                        Toast.makeText(ctx, "当前已是最新版本", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onFailure = {
                                    checking = false
                                    checkStatusText = "检查失败：${it.message}"
                                    Toast.makeText(ctx, "检查更新失败：${it.message}", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    },
                    endAction = if (checking) {
                        { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                    } else null
                )
            }

            // ── 实验性功能（独立二级页面，风格与网络设置一致） ──
            MiuixSectionHeader("实验室")
            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = "实验性功能",
                    subtitle = "墨水屏与开发模式",
                    icon = Icons.Rounded.AutoAwesome,
                    onClick = onOpenExperimentalSettings,
                )
            }

            // ── 关于 ──
            MiuixSectionHeader("关于")
            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = "查看 GitHub 开源仓库",
                    subtitle = "获取源码或提交 Issue 反馈",
                    icon = Icons.Rounded.Code,
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/stormsnow2233/slim"))
                        ctx.startActivity(intent)
                    }
                )
                MiuixDivider(hasIcon = true)
                MiuixPreferenceItem(
                    title = "关于",
                    subtitle = "版本信息与维护者",
                    icon = Icons.Rounded.Info,
                    onClick = onOpenAbout,
                )
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

