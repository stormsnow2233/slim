package com.storm.shijuan.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.storm.shijuan.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val changelog: String,
    val downloadUrl: String,
    val hasUpdate: Boolean,
)

object UpdateManager {

    private const val GITHUB_API = "https://api.github.com/repos/stormsnow2233/slim/releases/latest"
    private const val GITHUB_RELEASES_PAGE = "https://github.com/stormsnow2233/slim/releases/latest"
    private val RELEASE_TAG_REGEX = Regex("""/stormsnow2233/slim/releases/tag/(v?[\d.]+)""")

    internal val GITHUB_PROXY_PREFIXES = listOf(
        "https://edgeone.gh-proxy.org/",
        "https://cdn.gh-proxy.org/",
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://hk.gh-proxy.org/",
        "https://ghproxy.net/",
    )

    /** 检查 GitHub 最新 Release */
    suspend fun checkUpdate(currentVersion: String = BuildConfig.VERSION_NAME): Result<ReleaseInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                // 优先尝试直连 GitHub API
                val resp = Net.get(
                    GITHUB_API,
                    headers = mapOf(
                        "Accept" to "application/vnd.github.v3+json",
                        "User-Agent" to "slim-android",
                    ),
                )
                if (!resp.ok) {
                    // 若 API 无法访问（如国内网络阻断或触发 GitHub API 60次/小时频控），依次尝试直连与代理的 Releases 页面
                    val pageCandidates = listOf(GITHUB_RELEASES_PAGE) +
                        GITHUB_PROXY_PREFIXES.take(4).map { "$it$GITHUB_RELEASES_PAGE" }
                    for (pageUrl in pageCandidates) {
                        val pageResp = Net.get(pageUrl)
                        if (!pageResp.ok) continue
                        val finalUrl = pageResp.via
                        val tag = when {
                            finalUrl.contains("/tag/") -> finalUrl.substringAfterLast('/').substringBefore('?').substringBefore('#')
                            else -> RELEASE_TAG_REGEX.find(pageResp.body)?.groupValues?.getOrNull(1).orEmpty()
                        }
                        if (tag.isNotBlank()) {
                            val cleanVer = tag.removePrefix("v").removePrefix("V").trim()
                            val normalizedTag = if (tag.startsWith("v", ignoreCase = true)) tag else "v$cleanVer"
                            val apkUrl = "https://github.com/stormsnow2233/slim/releases/download/$normalizedTag/Shijuan-v$cleanVer.apk"
                            val hasUp = isNewer(cleanVer, currentVersion.removePrefix("v").removePrefix("V").trim())
                            return@runCatching ReleaseInfo(
                                tagName = normalizedTag,
                                versionName = cleanVer,
                                title = normalizedTag,
                                changelog = "拾卷最新发布版本 $normalizedTag",
                                downloadUrl = apkUrl,
                                hasUpdate = hasUp,
                            )
                        }
                    }
                    throw IllegalStateException(resp.error.ifBlank { "检查更新失败 (HTTP ${resp.code})" })
                }
                val json = JSONObject(resp.body)
                val tagName = json.optString("tag_name").trim()
                val title = json.optString("name").ifBlank { tagName }
                val body = json.optString("body")
                val cleanVersion = tagName.removePrefix("v").removePrefix("V").trim()

                // 寻找 .apk 下载链接
                var apkUrl = ""
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url")
                            break
                        }
                    }
                }
                if (apkUrl.isBlank()) {
                    apkUrl = json.optString("html_url")
                }

                val hasUpdate = isNewer(cleanVersion, currentVersion.removePrefix("v").removePrefix("V").trim())
                ReleaseInfo(
                    tagName = tagName,
                    versionName = cleanVersion,
                    title = title,
                    changelog = body,
                    downloadUrl = apkUrl,
                    hasUpdate = hasUpdate,
                )
            }
        }

    /** 比较语义化版本号：v1 > v2 返回 true */
    fun isNewer(v1: String, v2: String): Boolean {
        if (v1.isBlank() || v2.isBlank()) return false
        val p1 = v1.split('.').mapNotNull { it.takeWhile { ch -> ch.isDigit() }.toIntOrNull() }
        val p2 = v2.split('.').mapNotNull { it.takeWhile { ch -> ch.isDigit() }.toIntOrNull() }
        val maxLen = maxOf(p1.size, p2.size)
        for (i in 0 until maxLen) {
            val num1 = p1.getOrElse(i) { 0 }
            val num2 = p2.getOrElse(i) { 0 }
            if (num1 > num2) return true
            if (num1 < num2) return false
        }
        return false
    }

    /** 为 GitHub 直链生成代理候选列表（代理优先，直连兜底） */
    internal fun buildDownloadCandidates(rawUrl: String): List<String> {
        val isGitHubUrl = rawUrl.startsWith("https://github.com/") ||
            rawUrl.startsWith("https://release-assets.githubusercontent.com/")
        if (!isGitHubUrl) return listOf(rawUrl)
        return GITHUB_PROXY_PREFIXES.map { "$it$rawUrl" } + rawUrl
    }

    internal fun extractProxyLabel(candidateUrl: String): String {
        val host = runCatching { URI(candidateUrl).host }.getOrNull().orEmpty()
        return when {
            host.isBlank() -> "镜像节点"
            host == "github.com" || host.endsWith(".githubusercontent.com") -> "GitHub 直连"
            else -> host
        }
    }

    /** 并发探测所有代理节点可用性与延迟，按实测速度从快到慢排序，并保留兜底节点 */
    suspend fun resolveFastDownloadCandidates(rawUrl: String): List<String> = coroutineScope {
        val candidates = buildDownloadCandidates(rawUrl)
        if (candidates.size <= 1) return@coroutineScope candidates

        val probeClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .apply { Net.applyProxy(this) }
            .build()

        val results = candidates.mapIndexed { idx, candidate ->
            async(Dispatchers.IO) {
                val start = System.nanoTime()
                val ok = probeUrl(probeClient, candidate)
                val elapsedMs = (System.nanoTime() - start) / 1_000_000L
                Triple(candidate, ok, if (ok) elapsedMs else Long.MAX_VALUE - idx)
            }
        }.awaitAll()

        val fast = results.filter { it.second }.sortedBy { it.third }.map { it.first }
        val rest = results.filterNot { it.second }.map { it.first }
        (fast + rest).distinct()
    }

    private fun probeUrl(client: OkHttpClient, url: String): Boolean = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", Net.UA)
            .header("Range", "bytes=0-0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code != 200 && resp.code != 206) return false
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            if (ct.startsWith("text/")) return false
            true
        }
    }.getOrDefault(false)

    /** 下载更新 APK 到应用私有缓存目录，自动测速选择最快的 GitHub 代理节点 */
    suspend fun downloadApk(
        ctx: Context,
        url: String,
        onStatus: ((String) -> Unit)? = null,
        onProgress: (bytes: Long, total: Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            onStatus?.invoke("正在测速选择加速节点…")
            val candidates = resolveFastDownloadCandidates(url)
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val dest = File(dir, "update.apk")

            var ok = false
            for (candidate in candidates) {
                if (dest.exists()) dest.delete()
                onProgress(0L, -1L)
                val label = extractProxyLabel(candidate)
                onStatus?.invoke("安装包下载中（$label）…")
                if (downloadFile(candidate, dest, onProgress) && dest.exists() && dest.length() >= 1024) {
                    ok = true
                    break
                }
            }
            if (!ok || !dest.exists() || dest.length() < 1024) {
                dest.delete()
                throw IllegalStateException("APK 下载失败或安装包损坏")
            }
            dest
        }
    }

    private fun downloadFile(
        url: String,
        dest: File,
        onProgress: (bytes: Long, total: Long) -> Unit,
    ): Boolean = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", Net.UA)
            .build()
        val clientBuilder = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
        Net.applyProxy(clientBuilder)
        val client = clientBuilder.build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return false
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (contentType.startsWith("text/")) return false
            val body = resp.body ?: return false
            val total = body.contentLength()
            var downloaded = 0L
            val buf = ByteArray(32 * 1024)
            body.byteStream().use { input ->
                dest.outputStream().use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        onProgress(downloaded, total)
                    }
                }
            }
            true
        }
    }.getOrElse {
        dest.delete()
        false
    }

    /** 唤起系统 PackageInstaller 安装更新 */
    fun installApk(ctx: Context, apkFile: File) {
        val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
        } else {
            Uri.fromFile(apkFile)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        runCatching {
            ctx.startActivity(intent)
        }
    }
}
