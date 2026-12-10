package com.storm.shijuan.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 内置官方书源加密保险箱。
 * 对精心适配逆向挖掘出的源站规则、防屏蔽头与直通路径进行 AES-128-CBC 强力混淆加密，
 * 防止被反编译逆向工具提取明文规则与域名。
 */
object BuiltinSourceVault {

    private val K_PARTS = byteArrayOf(
        0x53, 0x68, 0x69, 0x6a, 0x75, 0x61, 0x6e, 0x53,
        0x65, 0x63, 0x72, 0x65, 0x74, 0x32, 0x30, 0x32,
    )
    private val IV_PARTS = byteArrayOf(
        0x53, 0x74, 0x6f, 0x72, 0x6d, 0x53, 0x6e, 0x6f,
        0x77, 0x49, 0x56, 0x5f, 0x32, 0x30, 0x32, 0x36,
    )

    private const val PAYLOAD = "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"

    fun load(): List<Source> {
        return runCatching {
            val encryptedBytes = runCatching {
                java.util.Base64.getDecoder().decode(PAYLOAD)
            }.getOrElse {
                android.util.Base64.decode(PAYLOAD, android.util.Base64.DEFAULT)
            }
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val keySpec = SecretKeySpec(K_PARTS, "AES")
            val ivSpec = IvParameterSpec(IV_PARTS)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            val compressed = cipher.doFinal(encryptedBytes)

            val jsonStr = GZIPInputStream(ByteArrayInputStream(compressed)).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(jsonStr)
            val list = ArrayList<Source>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(parseSource(o))
            }
            list
        }.getOrElse {
            it.printStackTrace()
            emptyList()
        }
    }

    private fun parseSource(o: JSONObject): Source {
        val searchObj = o.optJSONObject("search")
        val searchRule = if (searchObj != null) {
            val fieldsMap = mutableMapOf<String, String>()
            searchObj.optJSONObject("fields")?.let { fo ->
                fo.keys().forEach { k -> fieldsMap[k] = fo.optString(k) }
            }
            val extraUrlsList = mutableListOf<String>()
            searchObj.optJSONArray("extraUrls")?.let { eu ->
                for (j in 0 until eu.length()) extraUrlsList.add(eu.optString(j))
            }
            SearchRule(
                url = searchObj.optString("url"),
                method = searchObj.optString("method", "GET"),
                body = searchObj.optString("body"),
                list = searchObj.optString("list"),
                fields = fieldsMap,
                auto = searchObj.optBoolean("auto", false),
                extraUrls = extraUrlsList,
                keyCharset = searchObj.optString("keyCharset", "utf-8"),
            )
        } else null

        val detailObj = o.optJSONObject("detail")
        val detailRule = if (detailObj != null) {
            DetailRule(
                name = detailObj.optString("name"),
                author = detailObj.optString("author"),
                cover = detailObj.optString("cover"),
                intro = detailObj.optString("intro"),
            )
        } else null

        val tocObj = o.optJSONObject("toc")
        val tocRule = if (tocObj != null) {
            TocRule(
                list = tocObj.optString("list"),
                name = tocObj.optString("name", "@text"),
                url = tocObj.optString("url", "@href"),
                page = tocObj.optString("page"),
                link = tocObj.optString("link"),
                skip = tocObj.optString("skip"),
                volume = tocObj.optString("volume"),
                skipVolume = tocObj.optString("skipVolume"),
                nextPage = tocObj.optString("nextPage"),
                maxPages = tocObj.optInt("maxPages", 50),
            )
        } else null

        val contentObj = o.optJSONObject("content")
        val contentRule = if (contentObj != null) {
            ContentRule(
                body = contentObj.optString("body"),
                next = contentObj.optString("next"),
            )
        } else null

        val reqObj = o.optJSONObject("requestProfile")
        val reqProfile = if (reqObj != null) {
            val ehMap = mutableMapOf<String, String>()
            reqObj.optJSONObject("extraHeaders")?.let { eho ->
                eho.keys().forEach { k -> ehMap[k] = eho.optString(k) }
            }
            SourceRequestProfile(
                userAgent = reqObj.optString("userAgent"),
                accept = reqObj.optString("accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"),
                referer = reqObj.optString("referer"),
                cookie = reqObj.optString("cookie"),
                deviceType = reqObj.optString("deviceType", "AUTO"),
                extraHeaders = ehMap,
            )
        } else null

        val mirrorsList = mutableListOf<String>()
        o.optJSONArray("mirrors")?.let { ma ->
            for (j in 0 until ma.length()) mirrorsList.add(ma.optString(j))
        }

        return Source(
            id = o.optString("id"),
            name = o.optString("name"),
            group = o.optString("group"),
            base = o.optString("base"),
            mirrors = mirrorsList,
            charset = o.optString("charset", "utf-8"),
            status = o.optString("status", "local"),
            note = o.optString("note"),
            search = searchRule,
            detail = detailRule,
            toc = tocRule,
            content = contentRule,
            apiKind = o.optString("apiKind"),
            enabledByDefault = if (o.optString("id") == "esjzone") false else o.optBoolean("enabledByDefault", false),
            probeKeyword = o.optString("probeKeyword"),
            probeUrl = o.optString("probeUrl"),
            probeMode = o.optString("probeMode", "SEARCH"),
            userAgent = o.optString("userAgent"),
            renderMode = o.optString("renderMode", "HTTP"),
            requestProfile = reqProfile,
        )
    }
}
