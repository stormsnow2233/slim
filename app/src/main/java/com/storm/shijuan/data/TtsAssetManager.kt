package com.storm.shijuan.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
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
            .callTimeout(300, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun assetsDir(context: Context): File =
        File(context.filesDir, "tts_assets").apply { mkdirs() }

    fun listAssets(context: Context): List<File> =
        assetsDir(context).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()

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

    fun downloadAsset(context: Context, item: TtsAssetItem): Result<File> = runCatching {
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
            body.byteStream().use { input ->
                tmp.outputStream().buffered().use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            }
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
}
