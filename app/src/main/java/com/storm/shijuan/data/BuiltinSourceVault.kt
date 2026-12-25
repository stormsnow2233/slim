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
