package com.storm.shijuan

import com.storm.shijuan.data.BookRepo
import com.storm.shijuan.data.ComicDownloader
import com.storm.shijuan.data.Fanqie
import com.storm.shijuan.data.Net
import com.storm.shijuan.data.NovelDownloader
import com.storm.shijuan.data.Rules
import com.storm.shijuan.data.TtsAssetManager
import com.storm.shijuan.data.TtsRoleSplitter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BugfixVerificationTest {

    @Test
    fun `autoList filters out category and navigation links`() {
        val html = """
            <html><body>
            <div class="nav">
                <a href="/sort/1/1.html">玄幻小说</a>
                <a href="/sort/2/1.html">仙侠小说</a>
                <a href="/sort/3/1.html">武侠小说</a>
                <a href="/sort/4/1.html">言情小说</a>
                <a href="/sort/5/1.html">都市小说</a>
                <a href="/sort/6/1.html">科幻小说</a>
            </div>
            <div class="results">
                <div class="item"><a href="/book/1001/">凡人修仙传</a></div>
                <div class="item"><a href="/book/1002/">遮天</a></div>
            </div>
            </body></html>
        """.trimIndent()
        val doc = Rules.parse(html)
        val books = Rules.autoList(doc, "https://www.example.com/")
        val names = books.map { it.name }
        assertFalse(names.contains("武侠小说"))
        assertFalse(names.contains("言情小说"))
        assertTrue(names.contains("凡人修仙传"))
        assertTrue(names.contains("遮天"))
    }

    @Test
    fun `isFakeBook rejects category names and urls`() {
        assertTrue(BookRepo.isFakeBook("武侠小说", "https://www.deqixs.org/sort/3/1.html"))
        assertTrue(BookRepo.isFakeBook("言情小说", "https://www.sudugu.cc/fenlei/7/1/"))
        assertFalse(BookRepo.isFakeBook("凡人修仙传", "https://www.biqugese.com/book/27/"))
    }

    @Test
    fun `isImageFile accepts valid small webp divider images`() {
        val tmp = File.createTempFile("small-webp-", ".jpg")
        try {
            // 232-byte valid RIFF...WEBP header
            val bytes = ByteArray(232)
            bytes[0] = 'R'.code.toByte()
            bytes[1] = 'I'.code.toByte()
            bytes[2] = 'F'.code.toByte()
            bytes[3] = 'F'.code.toByte()
            bytes[8] = 'W'.code.toByte()
            bytes[9] = 'E'.code.toByte()
            bytes[10] = 'B'.code.toByte()
            bytes[11] = 'P'.code.toByte()
            tmp.writeBytes(bytes)
            assertTrue(ComicDownloader.isImageFile(tmp))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `isCloudflareProxyHost matches proxy domains only`() {
        assertTrue(Net.isCloudflareProxyHost("wenku8-proxy.us.ci"))
        assertTrue(Net.isCloudflareProxyHost("esj-proxy.us.ci"))
        assertTrue(Net.isCloudflareProxyHost("zlib-proxy.us.ci"))
        assertTrue(Net.isCloudflareProxyHost("demo.pages.dev"))
        assertTrue(Net.isCloudflareProxyHost("jm-proxy.storm-snow.workers.dev"))
        assertFalse(Net.isCloudflareProxyHost("www.wenku8.net"))
        assertFalse(Net.isCloudflareProxyHost("api.github.com"))
    }

    @Test
    fun `tts role splitter detects narrator male and female dialogue`() {
        val segs = TtsRoleSplitter.splitByRules(
            listOf(
                "风声呼啸，少女轻声道：“这里好冷。”",
                "他冷笑一声：“别怕，有我在。”",
            )
        )
        assertTrue(segs.any { it.gender == "N" && it.text.contains("风声呼啸") })
        assertTrue(segs.any { it.gender == "F" && it.text.contains("这里好冷") })
        assertTrue(segs.any { it.gender == "M" && it.text.contains("别怕") })
    }

    @Test
    fun `tts ai json parser extracts roles safely`() {
        val raw = """
            ```json
            [{"g":"N","t":"夜幕降临。"},{"g":"M","t":"走吧。"},{"g":"F","t":"嗯。"}]
            ```
        """.trimIndent()
        val parsed = TtsRoleSplitter.parseAiJsonArray(raw)
        assertEquals(3, parsed.size)
        assertEquals("N", parsed[0].gender)
        assertEquals("M", parsed[1].gender)
        assertEquals("F", parsed[2].gender)
    }

    @Test
    fun `tts model parser extracts and sorts models without restriction`() {
        val raw = """
            {"data":[{"id":"Qwen/Qwen2.5-7B-Instruct"},{"id":"deepseek-ai/DeepSeek-V3"},{"id":"custom-model-1"}]}
        """.trimIndent()
        val models = TtsRoleSplitter.parseModelsJson(raw)
        assertEquals(listOf("Qwen/Qwen2.5-7B-Instruct", "custom-model-1", "deepseek-ai/DeepSeek-V3"), models)
    }

    @Test
    fun `tts catalog parser resolves proxy paths and libs`() {
        val raw = """
            {
              "voices": [{"id":"v1","name":"MeloTTS","format":"tar.bz2","url":"https://github.com/a/b.tar.bz2","proxyPath":"/api/dl?url=x"}],
              "libs": [{"id":"l1","name":"Sherpa JNI","arch":"arm64-v8a","url":"https://github.com/a/c.so","proxyPath":"/api/dl?url=y"}]
            }
        """.trimIndent()
        val cat = TtsAssetManager.parseCatalogJson(raw, "https://shijuan-tts.pages.dev")
        assertEquals(1, cat.voices.size)
        assertEquals("https://shijuan-tts.pages.dev/api/dl?url=x", cat.voices[0].downloadUrl)
        assertEquals(1, cat.libs.size)
        assertEquals("arm64-v8a", cat.libs[0].badge)
    }

    @Test
    fun `fanqie decodes obfuscated pua characters and parses toc and chapter`() {
        // 0xe3e9 -> '在', 0xe3ea -> '主', 0xe40c -> '世'
        assertEquals("在主世", Fanqie.decode("\uE3E9\uE3EA\uE40C"))
        assertEquals("普通文本", Fanqie.decode("普通文本"))

        val tocJson = """
            {
              "data": {
                "chapterListWithVolume": [
                  [
                    {"itemId": "101", "title": "第1章 \uE3E9\uE40C", "volume_name": "第一卷"},
                    {"itemId": "102", "title": "第2章", "volume_name": "第一卷"}
                  ]
                ]
              }
            }
        """.trimIndent()
        val toc = Fanqie.parseTocJson(tocJson)
        assertEquals(2, toc.chapters.size)
        assertEquals("第1章 在世", toc.chapters[0].name)
        assertEquals("第一卷", toc.chapters[0].volume)
        assertEquals("https://fanqienovel.com/reader/101", toc.chapters[0].url)

        val chapterHtml = """
            <html><script>
            window.__INITIAL_STATE__ = {"reader":{"chapterData":{"title":"第1章 \uE3E9\uE40C","content":"<p>你好\uE40C界</p><p>第二段</p>"}}};
            </script></html>
        """.trimIndent()
        val ch = Fanqie.parseChapterHtml(toc.chapters[0], chapterHtml).getOrThrow()
        assertEquals("第1章 在世", ch.title)
        assertEquals("你好世界\n\n第二段", ch.text)
    }

    @Test
    fun `novel downloader extracts unique illustration urls`() {
        val text = """
            第一段
            <!--image-->https://pic.777743.xyz/1.jpg<!--image-->
            第二段
            <!--image-->https://pic.777743.xyz/1.jpg<!--image-->
            <!--image-->https://img.wenku8.com/2.png<!--image-->
        """.trimIndent()
        val urls = NovelDownloader.extractIllustrationUrls(text)
        assertEquals(
            listOf("https://pic.777743.xyz/1.jpg", "https://img.wenku8.com/2.png"),
            urls,
        )
    }

    @Test
    fun `update manager builds proxy candidates and labels`() {
        val raw = "https://github.com/stormsnow2233/slim/releases/download/v4.02/Shijuan-v4.02.apk"
        val candidates = com.storm.shijuan.data.UpdateManager.buildDownloadCandidates(raw)
        assertTrue(candidates.size > 2)
        assertTrue(candidates.first().startsWith("https://"))
        assertTrue(candidates.first().endsWith(raw))
        assertEquals(raw, candidates.last())

        assertEquals(
            "edgeone.gh-proxy.org",
            com.storm.shijuan.data.UpdateManager.extractProxyLabel("https://edgeone.gh-proxy.org/$raw"),
        )
        assertEquals(
            "GitHub 直连",
            com.storm.shijuan.data.UpdateManager.extractProxyLabel(raw),
        )

        val nonGithub = "https://example.com/app.apk"
        assertEquals(listOf(nonGithub), com.storm.shijuan.data.UpdateManager.buildDownloadCandidates(nonGithub))
    }
}
