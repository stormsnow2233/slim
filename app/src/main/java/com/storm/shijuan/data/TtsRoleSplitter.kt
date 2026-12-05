package com.storm.shijuan.data

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class TtsSegment(
    val gender: String, // "N" 旁白, "M" 男声, "F" 女声
    val text: String,
)

/**
 * 小说文本分角拆句器：
 * 1. 本地规则引擎（纯离线，按中文引号拆分旁白/对话，并结合上下文人称/称谓判断男女）
 * 2. 可选 AI 全文分角（OpenAI 兼容接口，支持硅基流动 Qwen2.5-7B / 智谱 GLM-4-Flash 等免费小模型，并按章缓存）
 */
object TtsRoleSplitter {

    private val quoteRegex = Regex("""[“「"]([^”」"\n]+)[”」"]""")
    private val maleHints = listOf(
        "他", "少年", "男子", "男人", "大汉", "老者", "老人", "青年", "公子",
        "师兄", "师弟", "师父", "师尊", "哥哥", "弟弟", "父亲", "爸爸", "爷爷",
        "伯父", "叔叔", "将军", "皇上", "陛下", "王爷", "少爷", "小子", "壮汉",
    )
    private val femaleHints = listOf(
        "她", "少女", "女子", "女人", "姑娘", "女孩", "小姐", "仙子", "美人",
        "师姐", "师妹", "姐姐", "妹妹", "母亲", "妈妈", "奶奶", "阿姨", "姑姑",
        "夫人", "皇后", "公主", "王妃", "丫鬟", "闺蜜", "女帝", "师娘",
    )

    private val aiClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    fun splitByRules(paragraphs: List<String>): List<TtsSegment> {
        val out = ArrayList<TtsSegment>()
        var lastDialogueGender = "N"
        for (rawPara in paragraphs) {
            val para = rawPara.trim()
            if (para.isBlank()) continue
            val matches = quoteRegex.findAll(para).toList()
            if (matches.isEmpty()) {
                out.add(TtsSegment("N", para))
                continue
            }
            var cursor = 0
            for (m in matches) {
                if (m.range.first > cursor) {
                    val narr = para.substring(cursor, m.range.first).trim()
                    if (narr.isNotBlank() && narr.any { it.isLetterOrDigit() }) {
                        out.add(TtsSegment("N", narr))
                    }
                }
                val quoteText = m.groupValues[1].trim()
                if (quoteText.isNotBlank()) {
                    val beforeCtx = para.substring(maxOf(0, m.range.first - 16), m.range.first)
                    val afterCtx = para.substring(
                        minOf(para.length, m.range.last + 1),
                        minOf(para.length, m.range.last + 18)
                    )
                    val ctx = beforeCtx + " " + afterCtx
                    val gender = inferGenderFromContext(ctx)
                        ?: if (lastDialogueGender != "N") lastDialogueGender else "N"
                    lastDialogueGender = gender
                    out.add(TtsSegment(gender, quoteText))
                }
                cursor = m.range.last + 1
            }
            if (cursor < para.length) {
                val tail = para.substring(cursor).trim()
                if (tail.isNotBlank() && tail.any { it.isLetterOrDigit() }) {
                    out.add(TtsSegment("N", tail))
                }
            }
        }
        return mergeShortSegments(out)
    }

    private fun inferGenderFromContext(ctx: String): String? {
        val hasMale = maleHints.any { ctx.contains(it) }
        val hasFemale = femaleHints.any { ctx.contains(it) }
        return when {
            hasFemale && !hasMale -> "F"
            hasMale && !hasFemale -> "M"
            else -> null
        }
    }

    private fun mergeShortSegments(input: List<TtsSegment>): List<TtsSegment> {
        if (input.isEmpty()) return emptyList()
        val out = ArrayList<TtsSegment>(input.size)
        for (seg in input) {
            val prev = out.lastOrNull()
            if (prev != null && prev.gender == seg.gender && prev.text.length + seg.text.length <= 160) {
                out[out.lastIndex] = prev.copy(text = "${prev.text}。${seg.text}")
            } else {
                out.add(seg)
            }
        }
        return out
    }

    fun splitChapter(
        context: Context,
        chapterKey: String,
        paragraphs: List<String>,
        store: Store,
    ): List<TtsSegment> {
        val cleanParagraphs = paragraphs.map { it.trim() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) return emptyList()

        if (!store.ttsAiRoleEnabled() || store.ttsAiApiKey().isBlank()) {
            return splitByRules(cleanParagraphs)
        }

        val cacheFile = cacheFileFor(context, chapterKey)
        readCache(cacheFile)?.let { if (it.isNotEmpty()) return it }

        if (!Offline.isOnline(context)) {
            return splitByRules(cleanParagraphs)
        }

        val aiResult = runCatching {
            requestAiSplit(
                baseUrl = store.ttsAiBaseUrl(),
                model = store.ttsAiModel(),
                apiKey = store.ttsAiApiKey(),
                paragraphs = cleanParagraphs,
            )
        }.getOrNull()

        return if (!aiResult.isNullOrEmpty()) {
            writeCache(cacheFile, aiResult)
            aiResult
        } else {
            splitByRules(cleanParagraphs)
        }
    }

    private fun requestAiSplit(
        baseUrl: String,
        model: String,
        apiKey: String,
        paragraphs: List<String>,
    ): List<TtsSegment> {
        val endpoint = baseUrl.trim().trimEnd('/') + "/chat/completions"
        val out = ArrayList<TtsSegment>()
        // 按约 2200 字分块，避免单次请求过长超时
        val chunks = ArrayList<String>()
        val buf = StringBuilder()
        for (p in paragraphs) {
            if (buf.length + p.length > 2200 && buf.isNotEmpty()) {
                chunks.add(buf.toString())
                buf.clear()
            }
            if (buf.isNotEmpty()) buf.append('\n')
            buf.append(p)
        }
        if (buf.isNotEmpty()) chunks.add(buf.toString())

        for (chunk in chunks) {
            val sysPrompt = "你是小说配音分角助手。请按顺序将小说正文拆分为旁白与角色对话，仅输出合法 JSON 数组，不要输出任何额外解释。" +
                "每个元素格式为 {\"g\":\"N\"或\"M\"或\"F\",\"t\":\"文本\"}：N代表旁白，M代表男性角色对话，F代表女性角色对话，保持原文完整不删减。"
            val payload = JSONObject().apply {
                put("model", model.ifBlank { "Qwen/Qwen2.5-7B-Instruct" })
                put("temperature", 0.1)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", sysPrompt))
                    put(JSONObject().put("role", "user").put("content", chunk))
                })
            }
            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            aiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                val content = JSONObject(body)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                val parsed = parseAiJsonArray(content)
                if (parsed.isEmpty()) error("Empty AI segments")
                out.addAll(parsed)
            }
        }
        return mergeShortSegments(out)
    }

    fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> = runCatching {
        val cleanBase = baseUrl.trim().trimEnd('/')
        require(cleanBase.startsWith("http://") || cleanBase.startsWith("https://")) {
            "请输入有效的 HTTP/HTTPS Base URL"
        }
        val reqBuilder = Request.Builder()
            .url("$cleanBase/models")
            .get()
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        aiClient.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(120)}")
            parseModelsJson(body)
        }
    }

    internal fun parseModelsJson(raw: String): List<String> {
        val root = JSONObject(raw)
        val out = LinkedHashSet<String>()
        val dataArr = root.optJSONArray("data")
        if (dataArr != null) {
            for (i in 0 until dataArr.length()) {
                val id = dataArr.optJSONObject(i)?.optString("id")?.trim().orEmpty()
                if (id.isNotBlank()) out.add(id)
            }
        }
        val modelsArr = root.optJSONArray("models")
        if (modelsArr != null) {
            for (i in 0 until modelsArr.length()) {
                val obj = modelsArr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank {
                    obj.optString("name").removePrefix("models/")
                }.trim()
                if (id.isNotBlank()) out.add(id)
            }
        }
        return out.sorted()
    }

    internal fun parseAiJsonArray(raw: String): List<TtsSegment> {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val arr = JSONArray(trimmed.substring(start, end + 1))
        val out = ArrayList<TtsSegment>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val g = obj.optString("g", "N").uppercase().let {
                if (it == "M" || it == "F") it else "N"
            }
            val t = obj.optString("t").trim()
            if (t.isNotBlank()) out.add(TtsSegment(g, t))
        }
        return out
    }

    private fun cacheFileFor(context: Context, key: String): File {
        val dir = File(context.cacheDir, "tts_roles").apply { mkdirs() }
        val md = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = md.joinToString("") { "%02x".format(it) }
        return File(dir, "$hex.json")
    }

    private fun readCache(file: File): List<TtsSegment>? {
        if (!file.isFile) return null
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<TtsSegment>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val g = o.optString("g", "N")
                val t = o.optString("t").trim()
                if (t.isNotBlank()) out.add(TtsSegment(g, t))
            }
            out
        }.getOrNull()
    }

    private fun writeCache(file: File, segments: List<TtsSegment>) {
        runCatching {
            val arr = JSONArray()
            for (seg in segments) {
                arr.put(JSONObject().put("g", seg.gender).put("t", seg.text))
            }
            file.writeText(arr.toString(), Charsets.UTF_8)
        }
    }
}
