package com.storm.shijuan.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.MobeiLocalOnnxEngine
import com.storm.shijuan.data.MobeiModelManager
import com.storm.shijuan.data.Store
import com.storm.shijuan.data.TtsPlayer

/**
 * 二级设置菜单：漠北本地 ONNX 离线语音包管理与下载进度页。
 * 所有下载/解压均运行在全局后台协程，离开此页不会中断下载。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalTtsModelsScreen(
    store: Store,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val isMiuix = LocalAppThemeStyle.current == AppThemeStyle.MiuiX
    val miuixScrollBehavior = top.yukonga.miuix.kmp.basic.MiuixScrollBehavior()

    val revision = MobeiModelManager.modelRevision
    val isDownloading = MobeiModelManager.isDownloading
    val activeKind = MobeiModelManager.activeDownloadKind
    val progress = MobeiModelManager.downloadProgress
    val statusText = MobeiModelManager.statusText

    val localReady = remember(revision) { MobeiModelManager.isModelReady(ctx) }
    val hasSuxin = remember(revision) { MobeiModelManager.hasSuxinVoice(ctx) }
    val hasXiaoYa = remember(revision) { MobeiModelManager.hasXiaoYaVoice(ctx) }
    val hasMale = remember(revision) { MobeiModelManager.hasMaleVoice(ctx) }
    val isKokoro = remember(revision) {
        MobeiModelManager.isKokoroDir(MobeiModelManager.modelDir(ctx))
    }
    val summary = remember(revision) { MobeiModelManager.installedSummary(ctx) }

    var engineMode by remember { mutableStateOf(store.ttsEngineMode()) }
    var localSid by remember { mutableIntStateOf(store.ttsLocalSpeakerSid()) }
    var toneStyle by remember { mutableStateOf(store.ttsToneStyle()) }
    var isPreviewing by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(revision, TtsPlayer.engineMode, TtsPlayer.localSpeakerSid) {
        engineMode = store.ttsEngineMode()
        localSid = store.ttsLocalSpeakerSid()
        toneStyle = store.ttsToneStyle()
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            MobeiModelManager.startImportLocalArchive(ctx, uri, store) { r ->
                if (r.isSuccess) {
                    engineMode = store.ttsEngineMode()
                    localSid = store.ttsLocalSpeakerSid()
                    Toast.makeText(ctx, "离线 ONNX 语音包导入成功", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, r.exceptionOrNull()?.message ?: "导入失败", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Scaffold(
        modifier = if (isMiuix) Modifier.nestedScroll(miuixScrollBehavior.nestedScrollConnection) else Modifier,
        containerColor = Color.Transparent,
        topBar = {
            if (isMiuix) {
                top.yukonga.miuix.kmp.basic.SmallTopAppBar(
                    title = "本地离线语音包",
                    color = Color.Transparent,
                    scrollBehavior = miuixScrollBehavior,
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text("本地离线语音包", fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .adaptiveOverScroll()
                .verticalScroll(rememberPersistedScrollState("settings_local_tts_models"))
                .padding(bottom = 32.dp),
        ) {
            // ── 1. 模型状态与后台下载进度 ──
            MiuixSectionHeader("引擎状态与下载进度")
            MiuixCardGroup {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = if (localReady && !isDownloading) Icons.Rounded.CheckCircle else Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = if (localReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = when {
                                        isDownloading -> "后台下载或处理中"
                                        localReady -> "本地 ONNX 引擎已就绪"
                                        else -> "尚未安装离线模型"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = when {
                                        localReady -> "$summary (${when { isKokoro -> "Kokoro"; hasSuxin -> "CosyVoice3蒸馏"; else -> "Piper FP32" }})"
                                        else -> "纯本地离线推理，断网可听书"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = isDownloading,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AdaptiveLinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = statusText.ifBlank { "准备中…" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${(progress * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "可返回继续看书，后台自动安装",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = { MobeiModelManager.cancelDownload() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text("取消下载", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }

                    if (!isDownloading && statusText.isNotBlank()) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (localReady && engineMode != "local_onnx") {
                        Button(
                            onClick = {
                                engineMode = "local_onnx"
                                store.setTtsEngineMode("local_onnx")
                                TtsPlayer.setEngineMode("local_onnx", store)
                                Toast.makeText(ctx, "已切换为漠北本地 ONNX 引擎", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("立即启用本地 ONNX 引擎")
                        }
                    }
                }
            }

            // ── 2. 语音包下载与导入 ──
            MiuixSectionHeader("语音包管理")
            MiuixCardGroup {
                MiuixPreferenceItem(
                    title = if (hasSuxin) "苏心极速女声（已安装）" else "下载苏心极速女声（推荐）",
                    subtitle = when {
                        isDownloading && activeKind == "suxin" -> "下载中 ${(progress * 100).toInt()}%"
                        hasSuxin -> "极速自然女声，点此重下"
                        else -> "约 66 MB，极致响应自然女声"
                    },
                    icon = Icons.Rounded.CloudDownload,
                    onClick = {
                        if (!isDownloading) {
                            MobeiModelManager.startDownloadSuxinModel(ctx, store) { res ->
                                if (res.isSuccess) {
                                    engineMode = store.ttsEngineMode()
                                    Toast.makeText(ctx, "苏心极速女声已安装并启用", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                )
                MiuixDivider(hasIcon = true)

                MiuixPreferenceItem(
                    title = if (hasXiaoYa) "小雅女声包（已安装）" else "下载小雅女声包（备用）",
                    subtitle = when {
                        isDownloading && activeKind == "female" -> "下载中 ${(progress * 100).toInt()}%"
                        hasXiaoYa -> "Piper FP32，点此重下"
                        else -> "约 57 MB，国内加速节点下载"
                    },
                    icon = Icons.Rounded.CloudDownload,
                    onClick = {
                        if (!isDownloading) {
                            MobeiModelManager.startDownloadDefaultModel(ctx, store) { res ->
                                if (res.isSuccess) {
                                    engineMode = store.ttsEngineMode()
                                    Toast.makeText(ctx, "小雅女声包已安装并启用", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                )
                MiuixDivider(hasIcon = true)

                if (!isKokoro) {
                    MiuixPreferenceItem(
                        title = if (hasMale) "超文男声包（已安装）" else "增补超文男声包（对白）",
                        subtitle = when {
                            isDownloading && activeKind == "male" -> "下载中 ${(progress * 100).toInt()}%"
                            hasMale -> "已与女声共存，支持男女对白"
                            else -> "叠加包约 57 MB，支持男声对白"
                        },
                        icon = Icons.Rounded.CloudDownload,
                        onClick = {
                            if (!isDownloading) {
                                MobeiModelManager.startDownloadMaleAddon(ctx) { res ->
                                    if (res.isSuccess) {
                                        Toast.makeText(ctx, "超文男声包安装完成", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                    )
                    MiuixDivider(hasIcon = true)
                }

                MiuixPreferenceItem(
                    title = "导入本地模型包 (.tar.bz2)",
                    subtitle = "导入 Piper 或 Kokoro 包",
                    icon = Icons.Rounded.FolderOpen,
                    onClick = {
                        if (!isDownloading) {
                            importLauncher.launch(arrayOf("*/*"))
                        }
                    },
                )

                if (localReady) {
                    MiuixDivider(hasIcon = true)
                    MiuixPreferenceItem(
                        title = "删除本地语音模型",
                        subtitle = "释放 ${MobeiModelManager.installedSizeMb(ctx)} MB 空间",
                        icon = Icons.Rounded.DeleteOutline,
                        onClick = { showDeleteConfirm = true },
                    )
                }
            }

            // ── 3. 本地默认旁白音色 ──
            AnimatedVisibility(
                visible = localReady,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    val speakers = remember(revision) {
                        MobeiModelManager.availableLocalSpeakers(ctx)
                    }
                    val effectiveSid = if (localSid >= 0 && speakers.any { it.sid == localSid }) {
                        localSid
                    } else {
                        speakers.firstOrNull()?.sid ?: 0
                    }
                    MiuixSectionHeader("默认旁白音色")
                    MiuixCardGroup {
                        speakers.forEachIndexed { idx, sp ->
                            if (idx > 0) MiuixDivider(hasIcon = false)
                            val selected = effectiveSid == sp.sid
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        localSid = sp.sid
                                        engineMode = "local_onnx"
                                        store.setTtsLocalSpeakerSid(sp.sid)
                                        store.setTtsEngineMode("local_onnx")
                                        TtsPlayer.setLocalSpeakerSid(sp.sid, store)
                                        TtsPlayer.setEngineMode("local_onnx", store)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = selected, onClick = null)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(sp.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                                    Text(sp.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }

                    // ── 4. 语气风格与即时试听 ──
                    MiuixSectionHeader("语气风格与试听")
                    MiuixCardGroup {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            MiuixSegmentedPicker(
                                items = listOf(
                                    "calm" to "平稳",
                                    "natural" to "自然",
                                    "expressive" to "生动",
                                ),
                                selectedItem = toneStyle,
                                onSelect = { picked ->
                                    toneStyle = picked
                                    TtsPlayer.setToneStyle(picked, store)
                                },
                            )
                            Text(
                                text = when (toneStyle) {
                                    "calm" -> "播音级平稳语调，起伏收敛，适合夜间舒缓听书"
                                    "expressive" -> "抑扬顿挫更鲜明，节奏略轻快，适合对白与剧情"
                                    else -> "默认均衡韵律，兼顾清晰度与自然呼吸感"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(
                                onClick = {
                                    if (!isPreviewing) {
                                        isPreviewing = true
                                        TtsPlayer.previewLocalVoice(ctx, effectiveSid, store) { res ->
                                            isPreviewing = false
                                            res.onFailure {
                                                Toast.makeText(ctx, "试听失败：${it.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                enabled = !isPreviewing && !isDownloading,
                                shape = prismShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (isPreviewing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在合成试听…")
                                } else {
                                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("试听当前音色与风格")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AdaptiveDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除本地语音模型？", fontWeight = FontWeight.Bold) },
            text = { Text("将移除已下载的离线 ONNX 模型文件（约 ${MobeiModelManager.installedSizeMb(ctx)} MB），若正在使用本地模式将自动切回系统 TTS。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        MobeiModelManager.deleteModel(ctx)
                        if (store.ttsEngineMode() == "local_onnx") {
                            engineMode = "system"
                            store.setTtsEngineMode("system")
                            TtsPlayer.setEngineMode("system", store)
                        }
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            },
        )
    }
}
