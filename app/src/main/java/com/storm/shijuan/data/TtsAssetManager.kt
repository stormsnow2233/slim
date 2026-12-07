package com.storm.shijuan.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class TtsAssetItem(
    val id: String,
    val name: String,
    val desc: String,
    val badge: String,
    val size: String,
    val downloadUrl: String,
    val fileName: String,
)

data class TtsCatalog(
    val voices: List<TtsAssetItem>,
    val libs: List<TtsAssetItem>,
)

object TtsAssetManager {

    const val DEFAULT_PAGES_URL = "https://shijuan-tts.pages.dev"

    private val client by lazy {
        OkHttpClient.Builder()
            .dns(Net.cloudflareDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun assetsDir(context: Context): File =
        File(context.filesDir, "tts_assets").apply { mkdirs() }

    fun listAssets(context: Context): List<File> =
        assetsDir(context).listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }.orEmpty()

    fun fetchCatalog(baseUrl: String): Result<TtsCatalog> = runCatching {
        val cleanBase = baseUrl.trim().trimEnd('/').ifBlank { DEFAULT_PAGES_URL }
        val req = Request.Builder()
            .url("$cleanBase/voices.json")
            .header("User-Agent", Net.UA)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            parseCatalogJson(body, cleanBase)
        }
    }

    internal fun parseCatalogJson(raw: String, baseUrl: String): TtsCatalog {
        val root = JSONObject(raw)
        fun parseArray(key: String, badgeKey: String): List<TtsAssetItem> {
            val arr = root.optJSONArray(key) ?: return emptyList()
            val out = ArrayList<TtsAssetItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name")
                if (name.isBlank()) continue
                val direct = o.optString("url")
                val proxyPath = o.optString("proxyPath")
                val dlUrl = when {
                    proxyPath.startsWith("http") -> proxyPath
                    proxyPath.startsWith("/") -> baseUrl.trimEnd('/') + proxyPath
                    else -> direct
                }
                val ext = o.optString("format").ifBlank { "bin" }.substringBefore(' ')
                val fallbackFile = "${id.ifBlank { "asset_$i" }}.$ext"
                val fileName = direct.substringAfterLast('/').substringBefore('?').ifBlank { fallbackFile }
                out.add(
                    TtsAssetItem(
                        id = id,
                        name = name,
                        desc = o.optString("desc"),
                        badge = o.optString(badgeKey).ifBlank { ext.uppercase() },
                        size = o.optString("size"),
                        downloadUrl = dlUrl,
                        fileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_"),
                    )
                )
            }
            return out
        }
        return TtsCatalog(
            voices = parseArray("voices", "format"),
            libs = parseArray("libs", "arch"),
        )
    }

    fun downloadAsset(
        context: Context,
        item: TtsAssetItem,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = runCatching {
        val target = File(assetsDir(context), item.fileName)
        val tmp = File(assetsDir(context), "${item.fileName}.tmp")
        val req = Request.Builder()
            .url(item.downloadUrl)
            .header("User-Agent", Net.UA)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("空响应")
            val total = body.contentLength()
            var downloaded = 0L
            var lastEmit = 0L
            onProgress(0L, total)
            body.byteStream().use { input ->
                tmp.outputStream().buffered().use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L) {
                            lastEmit = now
                            onProgress(downloaded, total)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(downloaded, if (total > 0) total else downloaded)
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) error("保存文件失败")
        target
    }

    fun importFromUri(context: Context, uri: Uri): Result<File> = runCatching {
        val cr = context.contentResolver
        var displayName = "imported_tts_asset"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    c.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
        }
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        val target = File(assetsDir(context), safeName)
        cr.openInputStream(uri)?.use { input ->
            target.outputStream().buffered().use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
            }
        } ?: error("无法读取所选文件")
        target
    }

    /** 导出到系统 Download/ShijuanTTS 目录，方便在 SherpaTTS / MultiTTS 中导入 */
    fun exportToDownloads(context: Context, file: File): Result<String> = runCatching {
        if (!file.exists()) error("文件不存在")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ShijuanTTS")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建下载目录文件")
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out, 32 * 1024) }
            } ?: error("写入失败")
            "Download/ShijuanTTS/${file.name}"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ShijuanTTS")
            dir.mkdirs()
            val dst = File(dir, file.name)
            file.copyTo(dst, overwrite = true)
            dst.absolutePath
        }
    }

    /** 通过系统分享面板把音色包发送给 SherpaTTS / MultiTTS / 文件管理器 */
    fun shareAsset(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享音色包给 TTS 引擎"))
    }

    /** 打开 Android 系统文字转语音设置页 */
    fun openSystemTtsSettings(context: Context): Boolean {
        val intents = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
        )
        for (i in intents) {
            val ok = runCatching {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
