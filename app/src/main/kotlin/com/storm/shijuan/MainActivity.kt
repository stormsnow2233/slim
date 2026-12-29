package com.storm.shijuan

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.storm.shijuan.data.core.ShijuanDeepLink
import com.storm.shijuan.data.core.ShijuanDeepLinkTarget
import com.storm.shijuan.data.storage.Store
import com.storm.shijuan.data.sync.CloudSyncManager
import com.storm.shijuan.ui.components.SlimSplashOverlay
import com.storm.shijuan.ui.theme.ShijuanTheme

class MainActivity : ComponentActivity() {
    private var appStore: Store? = null
    private var pendingDeepLink by mutableStateOf<ShijuanDeepLinkTarget?>(null)
    private var clipboardLinkPrompt by mutableStateOf<ShijuanDeepLinkTarget?>(null)
    private var lastHandledClipboardLink: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
        pendingDeepLink = parseIntentTarget(intent)
        val store = Store(this)
        appStore = store
        val launchCount = if (savedInstanceState == null) {
            store.incrementAndGetAppLaunchCount()
        } else {
            store.getAppLaunchCount()
        }
        val isEasterEggSplash = com.storm.shijuan.ui.components.SlimMascotTips.isEasterEggLaunch(launchCount)
        com.storm.shijuan.data.core.DevLog.init(this, store.isDevModeEnabled)
        setContent {
            val style = store.currentThemeStyle
            val mode = store.currentThemeMode
            val customSeedColor = store.customThemeSeedColor
            val dark = when (mode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            val isEinkMode = store.isEinkModeEnabled
            val isEinkDark = store.isEinkDarkBackground
            val isMascotEnabled = store.isMascotEnabled
            val globalFontId = store.globalFontId
            var showMascotSplash by remember {
                mutableStateOf(savedInstanceState == null && isMascotEnabled && !isEinkMode && pendingDeepLink == null)
            }
            ShijuanTheme(
                style = style,
                dark = dark,
                customSeedColor = customSeedColor,
                isEinkMode = isEinkMode,
                isEinkDark = isEinkDark,
                isMascotEnabled = isMascotEnabled,
                globalFontId = globalFontId,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ShijuanApp(
                        store = store,
                        pendingDeepLink = pendingDeepLink,
                        onDeepLinkConsumed = { pendingDeepLink = null },
                        clipboardLinkPrompt = clipboardLinkPrompt,
                        onDismissClipboardPrompt = { clipboardLinkPrompt = null },
                        splashVisible = showMascotSplash,
                    )
                    SlimSplashOverlay(
                        visible = showMascotSplash,
                        onDismiss = { showMascotSplash = false },
                        easterEgg = isEasterEggSplash,
                        launchCount = launchCount,
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        appStore?.let { CloudSyncManager.autoSyncOnPause(this, it, forceAfterReader = false) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseIntentTarget(intent)?.let { target ->
            pendingDeepLink = target
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // Android 10+ 仅在窗口获得焦点后允许读取系统剪贴板
        window.decorView.postDelayed({
            checkClipboardForShijuanLink()
        }, 180L)
    }

    private fun parseIntentTarget(intent: android.content.Intent?): ShijuanDeepLinkTarget? {
        if (intent == null) return null
        return ShijuanDeepLink.parse(intent.dataString)
            ?: ShijuanDeepLink.extractFromText(intent.getStringExtra(android.content.Intent.EXTRA_TEXT))
    }

    private fun checkClipboardForShijuanLink() {
        runCatching {
            val cm = getSystemService(android.content.ClipboardManager::class.java) ?: return
            if (!cm.hasPrimaryClip()) return
            val clip = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
            val target = ShijuanDeepLink.extractFromText(text) ?: return
            val key = target.rawLink.trim()
            if (key.isEmpty() || key == lastHandledClipboardLink) return
            lastHandledClipboardLink = key
            clipboardLinkPrompt = target
        }
    }
}

