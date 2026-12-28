package com.storm.shijuan.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.ui.components.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExperimentalSettingsScreen(
    store: Store,
    onBack: () -> Unit,
) {
    var showLogDialog by remember { mutableStateOf(false) }
    val devLogCtx = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("实验性功能", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberPersistedScrollState("settings_exp"))
                .padding(bottom = 32.dp),
        ) {
            MiuixSectionHeader("网络与渲染")
            MiuixCardGroup {
                MiuixSwitchPreference(
                    title = "公告通知铃铛",
                    subtitle = "在书架右上角显示公告铃铛",
                    icon = Icons.Rounded.Notifications,
                    checked = store.isNoticeEnabled,
                    onCheckedChange = { store.saveNoticeEnabled(it) },
                )
                MiuixDivider(hasIcon = true)
                MiuixSwitchPreference(
                    title = "电子书模式 (Kindle 墨水屏)",
                    subtitle = "极简黑白墨水屏，关闭动画省电",
                    icon = Icons.AutoMirrored.Rounded.MenuBook,
                    checked = store.isEinkModeEnabled,
                    onCheckedChange = { store.saveEinkModeEnabled(it) },
                )
                if (store.isEinkModeEnabled) {
                    MiuixDivider(hasIcon = true)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 52.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "屏幕类型",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            if (store.einkScreenType == "oled") "OLED 纯黑背景，极致省电"
                            else "LCD 墨水屏高对比配色",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MiuixSegmentedPicker(
                            items = listOf("oled" to "OLED", "lcd" to "LCD"),
                            selectedItem = store.einkScreenType,
                            onSelect = { store.saveEinkScreenType(it) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (store.einkScreenType == "lcd") {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "LCD 背景颜色",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            MiuixSegmentedPicker(
                                items = listOf(false to "白色背景", true to "黑色背景"),
                                selectedItem = store.einkLcdDark,
                                onSelect = { store.saveEinkLcdDark(it) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            MiuixSectionHeader("开发者诊断")
            MiuixCardGroup {
                MiuixSwitchPreference(
                    title = "匿名书源健康度上报",
                    subtitle = "仅上报书源耗时与状态，不含书架",
                    icon = Icons.Rounded.Info,
                    checked = store.isHealthReportEnabled,
                    onCheckedChange = { store.saveHealthReportEnabled(it) },
                )
                MiuixDivider(hasIcon = true)
                MiuixSwitchPreference(
                    title = "开发者模式（完整日志）",
                    subtitle = "搜索页下方展示耗时与运行日志",
                    icon = Icons.Rounded.Build,
                    checked = store.isDevModeEnabled,
                    onCheckedChange = { store.saveDevModeEnabled(it) },
                )
                if (store.isDevModeEnabled) {
                    MiuixDivider(hasIcon = true)
                    MiuixPreferenceItem(
                        title = "查看完整运行日志",
                        subtitle = "已记录 ${com.storm.shijuan.data.core.DevLog.entries().size} 条日志",
                        icon = Icons.Rounded.Info,
                        onClick = { showLogDialog = true },
                    )
                }
            }
        }
    }

    if (showLogDialog) {
        val rev = com.storm.shijuan.data.core.DevLog.revision
        val logLines = remember(rev) { com.storm.shijuan.data.core.DevLog.entries() }
        AdaptiveDialog(
            onDismissRequest = { showLogDialog = false },
            title = { Text("完整运行日志 (${logLines.size} 条)", fontSize = 16.sp) },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        if (logLines.isEmpty()) "暂无日志，请先搜索、看书、看漫画或体检书源"
                        else logLines.joinToString("\n"),
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLogDialog = false }) { Text("关闭") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { com.storm.shijuan.data.core.DevLog.clear() }) { Text("清空") }
                    TextButton(onClick = {
                        copyTextToClipboard(devLogCtx, com.storm.shijuan.data.core.DevLog.dumpText(), "拾卷日志")
                    }) { Text("复制") }
                }
            },
        )
    }
}

