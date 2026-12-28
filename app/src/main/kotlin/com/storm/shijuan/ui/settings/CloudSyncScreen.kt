package com.storm.shijuan.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.data.sync.CloudSyncConfig
import com.storm.shijuan.data.sync.CloudSyncCrypto
import com.storm.shijuan.data.sync.CloudSyncManager
import com.storm.shijuan.data.sync.CloudSyncProvider
import com.storm.shijuan.data.sync.CloudSyncStrategy
import com.storm.shijuan.data.sync.D1SyncClient
import com.storm.shijuan.data.sync.ShijuanBackup
import com.storm.shijuan.data.sync.WebDavSnapshot
import com.storm.shijuan.ui.components.AdaptiveDialog
import com.storm.shijuan.ui.components.SurfaceCard
import com.storm.shijuan.ui.components.MiuixCardGroup
import com.storm.shijuan.ui.components.MiuixDivider
import com.storm.shijuan.ui.components.MiuixPreferenceItem
import com.storm.shijuan.ui.components.MiuixSectionHeader
import com.storm.shijuan.ui.components.MiuixSwitchPreference
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.prismShape

private val SYNC_OK_GREEN = Color(0xFF3E8E5A)

/**
 * 云同步设置页（参考静读天下专业版配置逻辑）：
 * - 通道切换：关闭 / 官方云同步（Cloudflare D1 同步码，端到端加密）/ WebDAV 网盘（用户自填）
 * - 自动同步时机：退阅读/切后台防抖上传、启动自动拉取、仅 Wi-Fi、书签划线开关、冲突合并策略
 * - 快捷操作：测试连接、立即同步、强制上传/覆盖、WebDAV 云端历史快照恢复
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudSyncScreen(
    store: Store,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current

    var cfg by remember { mutableStateOf(store.cloudSyncConfig()) }

    // 表单草稿状态
    var syncCode by remember { mutableStateOf(cfg.syncCode) }
    var d1Endpoint by remember { mutableStateOf(cfg.d1Endpoint) }
    var showAdvancedD1 by remember { mutableStateOf(cfg.d1Endpoint != CloudSyncManager.DEFAULT_D1_ENDPOINT) }
    var webdavUrl by remember { mutableStateOf(cfg.webdavUrl) }
    var webdavUser by remember { mutableStateOf(cfg.webdavUser) }
    var webdavPass by remember { mutableStateOf(cfg.webdavPassword) }
    var webdavDir by remember { mutableStateOf(cfg.webdavDir) }
    var showWebdavPass by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }

    // 操作状态
    var syncing by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // 弹窗状态
    var showStrategyDialog by remember { mutableStateOf(false) }
    var confirmOverwriteMode by remember { mutableStateOf<CloudSyncStrategy?>(null) }
    var showSnapshotsDialog by remember { mutableStateOf(false) }
    var loadingSnapshots by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf<List<WebDavSnapshot>>(emptyList()) }
    var snapshotErr by remember { mutableStateOf("") }
    var pendingRestoreSnapshot by remember { mutableStateOf<WebDavSnapshot?>(null) }

    // 官方 D1 512 KB 容量估算（含 AES-GCM 28 字节头尾开销）
    var snapshotPayloadBytes by remember { mutableIntStateOf(-1) }
    LaunchedEffect(cfg.provider, cfg.syncHighlights, store.shelfTick, store.notesTick) {
        if (cfg.provider == CloudSyncProvider.OFFICIAL_D1) {
            snapshotPayloadBytes = withContext(Dispatchers.IO) {
                runCatching {
                    ShijuanBackup.exportToBytes(store, includeHighlights = cfg.syncHighlights).size + 28
                }.getOrDefault(-1)
            }
        }
    }

    fun buildCurrentConfig(base: CloudSyncConfig = cfg): CloudSyncConfig {
        val formattedCode = if (syncCode.isBlank()) "" else CloudSyncCrypto.formatSyncCode(syncCode)
        return base.copy(
            syncCode = formattedCode,
            d1Endpoint = d1Endpoint.trim().ifBlank { CloudSyncManager.DEFAULT_D1_ENDPOINT },
            webdavUrl = webdavUrl.trim(),
            webdavUser = webdavUser.trim(),
            webdavPassword = webdavPass,
            webdavDir = webdavDir.trim().ifBlank { "Shijuan" },
        )
    }

    fun persistForm(showToast: Boolean = false): CloudSyncConfig? {
        val prev = cfg
        val updated = buildCurrentConfig(cfg).let { next ->
            // 切换账号/地址/同步码后清掉旧 ETag 与指纹，避免误判 304
            val targetChanged = next.provider != prev.provider ||
                next.syncCode != prev.syncCode ||
                next.d1Endpoint != prev.d1Endpoint ||
                next.webdavUrl != prev.webdavUrl ||
                next.webdavUser != prev.webdavUser ||
                next.webdavDir != prev.webdavDir
            if (targetChanged) next.copy(lastPayloadHash = "", lastRemoteEtag = "") else next
        }
        val saved = store.saveCloudSyncConfig(updated)
        if (!saved) {
            Toast.makeText(ctx, "系统密钥库不可用，凭据未保存", Toast.LENGTH_LONG).show()
            return null
        }
        cfg = updated
        syncCode = updated.syncCode
        d1Endpoint = updated.d1Endpoint
        webdavDir = updated.webdavDir
        dirty = false
        if (showToast) Toast.makeText(ctx, "云同步配置已保存", Toast.LENGTH_SHORT).show()
        return updated
    }

    fun updateToggle(transform: (CloudSyncConfig) -> CloudSyncConfig) {
        val next = transform(buildCurrentConfig(cfg))
        if (!store.saveCloudSyncConfig(next)) {
            Toast.makeText(ctx, "系统密钥库不可用，凭据未保存", Toast.LENGTH_LONG).show()
            return
        }
        cfg = next
        dirty = false
    }

    fun runSync(overrideStrategy: CloudSyncStrategy? = null) {
        if (syncing) return
        val active = persistForm(showToast = false) ?: return
        if (!active.isConfigured) {
            val tip = if (active.provider == CloudSyncProvider.OFFICIAL_D1) "请先生成或填写 16 位同步码" else "请先填写 WebDAV 服务器地址"
            Toast.makeText(ctx, tip, Toast.LENGTH_SHORT).show()
            return
        }
        syncing = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                CloudSyncManager.syncNow(ctx, store, overrideStrategy = overrideStrategy, skipIfUnchanged = false)
            }
            cfg = store.cloudSyncConfig()
            syncing = false
            Toast.makeText(ctx, res.summary, Toast.LENGTH_SHORT).show()
        }
    }

    fun runTestConnection() {
        if (testing) return
        val active = persistForm(showToast = false) ?: return
        testing = true
        testMessage = null
        scope.launch {
            val res = withContext(Dispatchers.IO) { CloudSyncManager.testConnection(active) }
            testing = false
            testMessage = res.fold(
                onSuccess = { true to it },
                onFailure = { false to (it.message ?: "连接失败") },
            )
        }
    }

    fun loadSnapshots() {
        val active = persistForm(showToast = false) ?: return
        showSnapshotsDialog = true
        loadingSnapshots = true
        snapshotErr = ""
        snapshots = emptyList()
        scope.launch {
            val res = withContext(Dispatchers.IO) { CloudSyncManager.listWebDavSnapshots(active) }
            loadingSnapshots = false
            res.onSuccess { snapshots = it }
                .onFailure { snapshotErr = it.message ?: "获取快照失败" }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = {
                if (dirty) persistForm(showToast = false)
                onBack()
            }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
            }
            Text(
                "云同步",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (dirty) {
                TextButton(onClick = { persistForm(showToast = true) }) {
                    Text("保存", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))

            // ── 顶部同步状态卡片 ──
            SurfaceCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val statusColor = when {
                            cfg.provider == CloudSyncProvider.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                            cfg.lastSyncAt == 0L -> MaterialTheme.colorScheme.primary
                            cfg.lastSyncOk -> SYNC_OK_GREEN
                            else -> MaterialTheme.colorScheme.error
                        }
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(statusColor.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = when {
                                    cfg.provider == CloudSyncProvider.NONE -> Icons.Rounded.CloudOff
                                    cfg.lastSyncAt > 0L && cfg.lastSyncOk -> Icons.Rounded.CloudDone
                                    cfg.lastSyncAt > 0L && !cfg.lastSyncOk -> Icons.Rounded.CloudOff
                                    else -> Icons.Rounded.CloudSync
                                },
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                cfg.provider.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val timeLine = if (cfg.lastSyncAt > 0L) {
                                val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(cfg.lastSyncAt))
                                val dev = if (cfg.lastRemoteDevice.isNotBlank()) " · ${cfg.lastRemoteDevice}" else ""
                                "上次同步 $fmt$dev"
                            } else if (cfg.provider == CloudSyncProvider.NONE) {
                                "支持官方同步码或自填 WebDAV"
                            } else {
                                "尚未同步，配置完成后点击立即同步"
                            }
                            Text(
                                timeLine,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (cfg.lastSyncSummary.isNotBlank() && cfg.provider != CloudSyncProvider.NONE) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            cfg.lastSyncSummary,
                            fontSize = 12.sp,
                            color = if (cfg.lastSyncOk) SYNC_OK_GREEN else MaterialTheme.colorScheme.error,
                        )
                    }

                    if (cfg.provider == CloudSyncProvider.OFFICIAL_D1 && snapshotPayloadBytes >= 0) {
                        val isEinkCap = LocalEinkMode.current
                        val maxBytes = D1SyncClient.MAX_PAYLOAD_BYTES
                        val ratio = snapshotPayloadBytes.toFloat() / maxBytes.toFloat()
                        val kbUsed = snapshotPayloadBytes / 1024f
                        val pct = (ratio * 100f).toInt()
                        val overLimit = snapshotPayloadBytes > maxBytes
                        val nearLimit = !overLimit && ratio >= 0.80f
                        val barColor = when {
                            isEinkCap -> MaterialTheme.colorScheme.onSurface
                            overLimit -> MaterialTheme.colorScheme.error
                            nearLimit -> Color(0xFFD97706)
                            else -> MaterialTheme.colorScheme.primary
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "官方同步容量",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f KB / 512 KB (%d%%)", kbUsed, pct),
                                fontSize = 12.sp,
                                fontWeight = if (overLimit || nearLimit) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (overLimit || nearLimit) barColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { ratio.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = barColor,
                            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                        )
                        if (overLimit) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "已超出 512 KB 单库上限，可关闭「同步书签与划线」后点「强制上传覆盖云端」，或改用 WebDAV 网盘。",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.error,
                                lineHeight = 16.sp,
                            )
                        } else if (nearLimit) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "已使用超过 80% 容量，重度书摘与批注建议后续切换 WebDAV。",
                                fontSize = 11.5.sp,
                                color = barColor,
                                lineHeight = 16.sp,
                            )
                        }
                    }

                    if (cfg.provider != CloudSyncProvider.NONE) {
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = { runSync() },
                                enabled = !syncing && !testing,
                                modifier = Modifier.weight(1f),
                                shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                            ) {
                                if (syncing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("同步中…")
                                } else {
                                    Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("立即同步")
                                }
                            }
                            OutlinedButton(
                                onClick = { runTestConnection() },
                                enabled = !testing && !syncing,
                                shape = if (isPrism) prismShape(14.dp) else RoundedCornerShape(12.dp),
                            ) {
                                if (testing) {
                                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("测试连接")
                                }
                            }
                        }
                    }

                    testMessage?.let { (ok, msg) ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            msg,
                            fontSize = 12.sp,
                            color = if (ok) SYNC_OK_GREEN else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // ── 同步方式（类似静读天下专业版通道选择） ──
            MiuixSectionHeader("同步方式")
            MiuixCardGroup {
                ProviderOptionRow(
                    title = "关闭云同步",
                    subtitle = "仅本地存储和手动导入导出",
                    icon = Icons.Rounded.CloudOff,
                    selected = cfg.provider == CloudSyncProvider.NONE,
                    onClick = {
                        testMessage = null
                        updateToggle { it.copy(provider = CloudSyncProvider.NONE) }
                    },
                )
                MiuixDivider(hasIcon = true)
                ProviderOptionRow(
                    title = "官方云同步",
                    subtitle = "免注册同步码，本地加密存储",
                    icon = Icons.Rounded.CloudSync,
                    selected = cfg.provider == CloudSyncProvider.OFFICIAL_D1,
                    onClick = {
                        testMessage = null
                        if (syncCode.isBlank()) {
                            syncCode = CloudSyncCrypto.generateSyncCode()
                        }
                        updateToggle { it.copy(provider = CloudSyncProvider.OFFICIAL_D1) }
                    },
                )
                MiuixDivider(hasIcon = true)
                ProviderOptionRow(
                    title = "WebDAV 网盘",
                    subtitle = "自填坚果云、Alist 或个人 NAS",
                    icon = Icons.Rounded.Dns,
                    selected = cfg.provider == CloudSyncProvider.WEBDAV,
                    onClick = {
                        testMessage = null
                        updateToggle { it.copy(provider = CloudSyncProvider.WEBDAV) }
                    },
                )
            }

            // ── 官方 D1 同步码配置卡片 ──
            AnimatedVisibility(visible = cfg.provider == CloudSyncProvider.OFFICIAL_D1) {
                Column {
                    MiuixSectionHeader("同步码配置")
                    SurfaceCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            OutlinedTextField(
                                value = syncCode,
                                onValueChange = {
                                    syncCode = it.uppercase(Locale.US)
                                    dirty = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("16 位同步码", fontSize = 12.sp) },
                                placeholder = { Text("XXXX-XXXX-XXXX-XXXX", fontSize = 13.sp) },
                                textStyle = LocalTextStyle.current.copy(
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 0.8.sp,
                                ),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                trailingIcon = {
                                    if (syncCode.isNotBlank()) {
                                        IconButton(onClick = {
                                            val formatted = CloudSyncCrypto.formatSyncCode(syncCode)
                                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                                            cm?.setPrimaryClip(ClipData.newPlainText("shijuan_sync_code", formatted))
                                            Toast.makeText(ctx, "已复制同步码", Toast.LENGTH_SHORT).show()
                                        }) {
                                            Icon(Icons.Rounded.ContentCopy, "复制", Modifier.size(18.dp))
                                        }
                                    }
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AssistChip(
                                    onClick = {
                                        syncCode = CloudSyncCrypto.generateSyncCode()
                                        dirty = true
                                    },
                                    leadingIcon = { Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp)) },
                                    label = { Text("生成新同步码", fontSize = 12.sp) },
                                )
                                AssistChip(
                                    onClick = { persistForm(showToast = true) },
                                    leadingIcon = { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) },
                                    label = { Text("保存配置", fontSize = 12.sp) },
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "在另一台设备填入同一同步码即可同步书架与进度。数据上传前在本机使用 AES-256-GCM 加密，云端仅保存密文。",
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showAdvancedD1 = !showAdvancedD1 }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "自定义同步服务地址（高级）",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = if (showAdvancedD1) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            AnimatedVisibility(visible = showAdvancedD1) {
                                Column {
                                    Spacer(Modifier.height(6.dp))
                                    OutlinedTextField(
                                        value = d1Endpoint,
                                        onValueChange = { d1Endpoint = it; dirty = true },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Worker 接口地址", fontSize = 12.sp) },
                                        placeholder = { Text(CloudSyncManager.DEFAULT_D1_ENDPOINT, fontSize = 13.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(12.dp),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                    )
                                    if (d1Endpoint.trim() != CloudSyncManager.DEFAULT_D1_ENDPOINT) {
                                        TextButton(
                                            onClick = {
                                                d1Endpoint = CloudSyncManager.DEFAULT_D1_ENDPOINT
                                                dirty = true
                                            },
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                        ) {
                                            Text("恢复默认地址", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── WebDAV 用户自填配置卡片 ──
            AnimatedVisibility(visible = cfg.provider == CloudSyncProvider.WEBDAV) {
                Column {
                    MiuixSectionHeader("WebDAV 服务器")
                    SurfaceCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            OutlinedTextField(
                                value = webdavUrl,
                                onValueChange = { webdavUrl = it; dirty = true },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("服务器地址", fontSize = 12.sp) },
                                placeholder = { Text("https://dav.jianguoyun.com/dav/", fontSize = 13.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = webdavUser,
                                onValueChange = { webdavUser = it; dirty = true },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("账号 / 邮箱", fontSize = 12.sp) },
                                placeholder = { Text("留空表示无需认证", fontSize = 13.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = webdavPass,
                                onValueChange = { webdavPass = it; dirty = true },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("密码 / 应用密码", fontSize = 12.sp) },
                                placeholder = { Text("坚果云请填应用密码", fontSize = 13.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                visualTransformation = if (showWebdavPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showWebdavPass = !showWebdavPass }) {
                                        Icon(
                                            imageVector = if (showWebdavPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = "显隐密码",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = webdavDir,
                                onValueChange = { webdavDir = it; dirty = true },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("远程同步目录", fontSize = 12.sp) },
                                placeholder = { Text("Shijuan", fontSize = 13.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AssistChip(
                                    onClick = { persistForm(showToast = true) },
                                    leadingIcon = { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) },
                                    label = { Text("保存配置", fontSize = 12.sp) },
                                )
                                AssistChip(
                                    onClick = { loadSnapshots() },
                                    leadingIcon = { Icon(Icons.Rounded.History, null, Modifier.size(16.dp)) },
                                    label = { Text("云端历史快照", fontSize = 12.sp) },
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "兼容坚果云、Alist / OpenList、群晖与飞牛 NAS 等标准 WebDAV 服务，自动保留最近 ${cfg.webdavKeepSnapshots} 份历史快照。",
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // ── 同步内容与自动同步行为（参考静读天下专业版设置项与逻辑，保持拾卷原生风格） ──
            AnimatedVisibility(visible = cfg.provider != CloudSyncProvider.NONE) {
                Column {
                    MiuixSectionHeader("同步内容")
                    MiuixCardGroup {
                        MiuixSwitchPreference(
                            title = "同步书架书籍",
                            subtitle = "合并其他设备新增的小说与漫画",
                            icon = Icons.Rounded.CollectionsBookmark,
                            checked = cfg.syncShelfBooks,
                            onCheckedChange = { on -> updateToggle { it.copy(syncShelfBooks = on, lastPayloadHash = "") } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixSwitchPreference(
                            title = "同步书签与划线",
                            subtitle = "包含正文划线和已读完标记",
                            icon = Icons.Rounded.Bookmark,
                            checked = cfg.syncHighlights,
                            onCheckedChange = { on -> updateToggle { it.copy(syncHighlights = on, lastPayloadHash = "") } },
                        )
                    }

                    MiuixSectionHeader("自动同步与行为")
                    MiuixCardGroup {
                        MiuixSwitchPreference(
                            title = "自动同步",
                            subtitle = "开启后按时机后台静默同步",
                            icon = Icons.Rounded.Autorenew,
                            checked = cfg.autoSync,
                            onCheckedChange = { on -> updateToggle { it.copy(autoSync = on) } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixSwitchPreference(
                            title = "打开书籍时检查进度",
                            subtitle = "开书时自动对比云端最新位置",
                            icon = Icons.Rounded.AutoStories,
                            checked = cfg.syncOnOpenBook,
                            enabled = cfg.autoSync,
                            onCheckedChange = { on -> updateToggle { it.copy(syncOnOpenBook = on) } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixSwitchPreference(
                            title = "发现新进度时弹窗询问",
                            subtitle = "关闭后自动跳转至云端位置",
                            icon = Icons.Rounded.NotificationsActive,
                            checked = cfg.promptBeforeJump,
                            enabled = cfg.autoSync && cfg.syncOnOpenBook,
                            onCheckedChange = { on -> updateToggle { it.copy(promptBeforeJump = on) } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixSwitchPreference(
                            title = "退出阅读或切后台上传",
                            subtitle = "仅数据变化时防抖自动上传",
                            icon = Icons.Rounded.CloudUpload,
                            checked = cfg.syncOnExitReader,
                            enabled = cfg.autoSync,
                            onCheckedChange = { on -> updateToggle { it.copy(syncOnExitReader = on) } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixSwitchPreference(
                            title = "启动应用时自动拉取",
                            subtitle = "打开应用时检查云端更新",
                            icon = Icons.Rounded.CloudDownload,
                            checked = cfg.syncOnLaunch,
                            enabled = cfg.autoSync,
                            onCheckedChange = { on -> updateToggle { it.copy(syncOnLaunch = on) } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixSwitchPreference(
                            title = "仅 Wi-Fi 自动同步",
                            subtitle = "移动网络下不触发自动同步",
                            icon = Icons.Rounded.Wifi,
                            checked = cfg.wifiOnly,
                            enabled = cfg.autoSync,
                            onCheckedChange = { on -> updateToggle { it.copy(wifiOnly = on) } },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixPreferenceItem(
                            title = "冲突合并策略",
                            subtitle = cfg.strategy.label,
                            icon = Icons.AutoMirrored.Rounded.MergeType,
                            onClick = { showStrategyDialog = true },
                        )
                    }

                    MiuixSectionHeader("手动操作")
                    MiuixCardGroup {
                        MiuixPreferenceItem(
                            title = "强制上传覆盖云端",
                            subtitle = "用本机数据替换云端备份",
                            icon = Icons.Rounded.Upload,
                            onClick = { confirmOverwriteMode = CloudSyncStrategy.LOCAL_FIRST },
                        )
                        MiuixDivider(hasIcon = true)
                        MiuixPreferenceItem(
                            title = "从云端覆盖本机",
                            subtitle = "用云端最新备份替换本机",
                            icon = Icons.Rounded.Download,
                            onClick = { confirmOverwriteMode = CloudSyncStrategy.REMOTE_FIRST },
                        )
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
        }
    }

    // ── 冲突合并策略弹窗 ──
    if (showStrategyDialog) {
        AdaptiveDialog(
            onDismissRequest = { showStrategyDialog = false },
            title = { Text("冲突合并策略") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CloudSyncStrategy.entries.forEach { st ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    updateToggle { it.copy(strategy = st) }
                                    showStrategyDialog = false
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = cfg.strategy == st,
                                onClick = {
                                    updateToggle { it.copy(strategy = st) }
                                    showStrategyDialog = false
                                },
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(st.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(st.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showStrategyDialog = false }) { Text("关闭") }
            },
        )
    }

    // ── 强制覆盖确认弹窗 ──
    confirmOverwriteMode?.let { mode ->
        val isPush = mode == CloudSyncStrategy.LOCAL_FIRST
        AdaptiveDialog(
            onDismissRequest = { confirmOverwriteMode = null },
            title = { Text(if (isPush) "确认覆盖云端" else "确认覆盖本机") },
            text = {
                Text(
                    if (isPush) "将直接上传本机书架与进度并覆盖云端当前备份，继续吗？"
                    else "将用云端最新备份覆盖本机当前书架与阅读进度，继续吗？"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmOverwriteMode = null
                    runSync(overrideStrategy = mode)
                }) {
                    Text(
                        if (isPush) "覆盖云端" else "覆盖本机",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmOverwriteMode = null }) { Text("取消") }
            },
        )
    }

    // ── WebDAV 历史快照弹窗 ──
    if (showSnapshotsDialog) {
        AdaptiveDialog(
            onDismissRequest = { showSnapshotsDialog = false },
            title = { Text("WebDAV 历史快照") },
            text = {
                when {
                    loadingSnapshots -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在读取云端快照…", fontSize = 13.sp)
                    }
                    snapshotErr.isNotBlank() -> Text(snapshotErr, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                    snapshots.isEmpty() -> Text("云端暂无历史快照，执行同步后会自动保存。", fontSize = 13.sp)
                    else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        snapshots.forEach { snap ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        showSnapshotsDialog = false
                                        pendingRestoreSnapshot = snap
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.History, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(snap.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val meta = buildString {
                                        if (snap.sizeBytes > 0) append("${(snap.sizeBytes / 1024.0).let { "%.1f KB".format(it) }}")
                                        if (snap.lastModified.isNotBlank()) {
                                            if (isNotEmpty()) append("  ")
                                            append(snap.lastModified)
                                        }
                                    }
                                    if (meta.isNotBlank()) {
                                        Text(meta, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSnapshotsDialog = false }) { Text("关闭") }
            },
        )
    }

    // ── 恢复快照确认弹窗 ──
    pendingRestoreSnapshot?.let { snap ->
        AdaptiveDialog(
            onDismissRequest = { pendingRestoreSnapshot = null },
            title = { Text("恢复历史快照") },
            text = { Text("选中快照：${snap.name}\n\n请选择恢复方式：") },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        pendingRestoreSnapshot = null
                        val active = cfg
                        syncing = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                CloudSyncManager.restoreWebDavSnapshot(store, active, snap, overwrite = true)
                            }
                            syncing = false
                            Toast.makeText(ctx, res.getOrElse { "恢复失败：${it.message}" }, Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Text("覆盖恢复", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = {
                        pendingRestoreSnapshot = null
                        val active = cfg
                        syncing = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                CloudSyncManager.restoreWebDavSnapshot(store, active, snap, overwrite = false)
                            }
                            syncing = false
                            Toast.makeText(ctx, res.getOrElse { "合并失败：${it.message}" }, Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Text("智能合并")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreSnapshot = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ProviderOptionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    MiuixPreferenceItem(
        title = title,
        subtitle = subtitle,
        icon = icon,
        iconTint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        iconBg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.08f),
        onClick = onClick,
        endAction = {
            RadioButton(selected = selected, onClick = onClick)
        },
    )
}
