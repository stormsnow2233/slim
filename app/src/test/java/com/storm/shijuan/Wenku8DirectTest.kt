package com.storm.shijuan

import com.storm.shijuan.data.Wenku8Direct
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Wenku8DirectTest {

    private fun buildSampleWenku8Utf8Bytes(): ByteArray {
        val bodyParagraph = "这是一段用于测试轻小说文库直连并发竞速与正文字数校验的示例正文内容。".repeat(30)
        val txt = """
★☆★☆★☆轻小说文库(Www.WenKu8.Com)☆★☆★☆★

<测试轻小说>

第一卷 序曲

    $bodyParagraph

第一卷 第一章 初遇

    $bodyParagraph

第一卷 第二章 重逢

    $bodyParagraph
        """.trimIndent()
        return txt.toByteArray(Charsets.UTF_8)
    }

    @Test
    fun testExtractAid() {
        assertEquals(3001, Wenku8Direct.extractAid("https://www.wenku8.cc/book/3001.htm"))
        assertEquals(3001, Wenku8Direct.extractAid("https://www.wenku8.net/novel/3/3001/index.htm"))
        assertEquals(2580, Wenku8Direct.extractAid("https://dl.wenku8.com/down.php?type=utf8&node=1&id=2580"))
        assertEquals(2580, Wenku8Direct.extractAid("wenku8://2580/chapter_0"))
        assertEquals(1234, Wenku8Direct.extractAid("wenku8://1234"))
    }

    @Test
    fun testParseTxt() {
        val sampleText = """
★☆★☆★☆轻小说文库(Www.WenKu8.Com)☆★☆★☆★

<测试轻小说>

第一卷 序曲

    这是序曲内容。

第一卷 第一章 初遇

    这是第一章内容。
    今天天气很好。

第一卷 第二章 重逢

    这是第二章内容。

第一卷 尾声

    全书完。

第一卷 后记

    感谢读者支持！
        """.trimIndent()

        val chapters = Wenku8Direct.parseTxt(9999, sampleText)
        assertEquals(5, chapters.size)

        assertEquals("第一卷 序曲", chapters[0].first.name)
        assertEquals("第一卷", chapters[0].first.volume)
        assertEquals("这是序曲内容。", chapters[0].second)

        assertEquals("第一卷 第一章 初遇", chapters[1].first.name)
        assertEquals("第一卷", chapters[1].first.volume)
        assertTrue(chapters[1].second.contains("今天天气很好。"))

        assertEquals("第一卷 后记", chapters[4].first.name)
        assertEquals("第一卷", chapters[4].first.volume)
        assertEquals("感谢读者支持！", chapters[4].second)
    }

    @Test
    fun testBuildPrimaryUrlsOrderAndDedup() {
        val aid = 2580
        val withoutCustom = Wenku8Direct.buildPrimaryUrls(aid, customProxy = "")
        assertEquals(
            listOf(
                "https://dl.wenku8.com/down.php?type=utf8&node=1&id=2580",
                "https://wenku8-proxy.us.ci/down.php?type=utf8&node=1&id=2580",
            ),
            withoutCustom
        )

        val withCustom = Wenku8Direct.buildPrimaryUrls(aid, customProxy = "https://my-worker.example.com/")
        assertEquals(
            listOf(
                "https://my-worker.example.com/down.php?type=utf8&node=1&id=2580",
                "https://dl.wenku8.com/down.php?type=utf8&node=1&id=2580",
                "https://wenku8-proxy.us.ci/down.php?type=utf8&node=1&id=2580",
            ),
            withCustom
        )

        val deduped = Wenku8Direct.buildPrimaryUrls(aid, customProxy = "https://wenku8-proxy.us.ci")
        assertEquals(2, deduped.size)
    }

    @Test
    fun testRaceCandidatesReturnsFastWinnerAndCancelsStalledLoser() {
        val validBytes = buildSampleWenku8Utf8Bytes()
        assertTrue(validBytes.size >= 1000)

        val slowUrl = "https://wenku8-proxy.us.ci/down.php?type=utf8&node=1&id=2580"
        val fastUrl = "https://dl.wenku8.com/down.php?type=utf8&node=1&id=2580"
        val cancelCalled = AtomicInteger(0)
        val slowReleased = CountDownLatch(1)

        val t0 = System.currentTimeMillis()
        val outcome = Wenku8Direct.raceCandidates(
            aid = 2580,
            urls = listOf(slowUrl, fastUrl),
            raceTimeoutMs = 10_000L,
            onCancelLosers = {
                cancelCalled.incrementAndGet()
                slowReleased.countDown()
            },
            fetcher = { url ->
                if (url == slowUrl) {
                    // Simulate an unreachable/stalled .us.ci proxy that would otherwise hang for 10s
                    try {
                        slowReleased.await(10_000L, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    null
                } else {
                    validBytes
                }
            }
        )
        val elapsed = System.currentTimeMillis() - t0

        assertNotNull("Fast candidate should win the race", outcome.winner)
        assertEquals(fastUrl, outcome.winner!!.url)
        assertEquals(3, outcome.winner!!.pairs.size)
        assertEquals("onCancelLosers should be invoked exactly once", 1, cancelCalled.get())
        assertTrue("Race should complete quickly without waiting for stalled node (elapsed=${elapsed}ms)", elapsed < 2_000L)
    }

    @Test
    fun testRaceCandidatesRejectsChallengeHtmlAndAcceptsValidCandidate() {
        val validBytes = buildSampleWenku8Utf8Bytes()
        val cfHtmlBytes = ("<html><head><title>Just a moment...</title></head><body>" + "x".repeat(1500) + "</body></html>")
            .toByteArray(Charsets.UTF_8)

        val badUrl = "https://wenku8-proxy.us.ci/down.php?type=utf8&node=1&id=2580"
        val goodUrl = "https://dl.wenku8.com/down.php?type=utf8&node=1&id=2580"
        val goodStarted = AtomicBoolean(false)

        val outcome = Wenku8Direct.raceCandidates(
            aid = 2580,
            urls = listOf(badUrl, goodUrl),
            raceTimeoutMs = 5_000L,
            fetcher = { url ->
                if (url == badUrl) {
                    cfHtmlBytes
                } else {
                    goodStarted.set(true)
                    Thread.sleep(60)
                    validBytes
                }
            }
        )

        assertTrue(goodStarted.get())
        assertNotNull(outcome.winner)
        assertEquals(goodUrl, outcome.winner!!.url)
        assertEquals(3, outcome.winner!!.pairs.size)
    }

    @Test
    fun testRaceCandidatesExitsImmediatelyWhenAllFail() {
        val t0 = System.currentTimeMillis()
        val outcome = Wenku8Direct.raceCandidates(
            aid = 2580,
            urls = listOf(
                "https://dl.wenku8.com/down.php?type=utf8&node=1&id=2580",
                "https://wenku8-proxy.us.ci/down.php?type=utf8&node=1&id=2580",
            ),
            raceTimeoutMs = 10_000L,
            fetcher = { null }
        )
        val elapsed = System.currentTimeMillis() - t0

        assertNull(outcome.winner)
        assertNotNull(outcome.lastError)
        assertTrue("All-fail race should exit quickly without waiting for timeout (elapsed=${elapsed}ms)", elapsed < 2_000L)
    }

    @Test
    fun testPrimaryTimeoutAndProgressState() {
        assertEquals(45L, Wenku8Direct.PRIMARY_TIMEOUT_SEC)
        assertNull(Wenku8Direct.downloadProgress.value)
        val sample = Wenku8Direct.DownloadProgress(aid = 2580, downloadedBytes = 1_572_864L, totalBytes = 5_242_880L)
        assertEquals(2580, sample.aid)
        assertEquals(1_572_864L, sample.downloadedBytes)
        assertEquals(5_242_880L, sample.totalBytes)
    }

    @Test
    fun testNetGetBytesStreamsWithOnProgress() {
        val payload = ByteArray(300 * 1024) { (it % 251).toByte() }
        val serverSocket = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val serverThread = Thread {
            try {
                serverSocket.accept().use { client ->
                    val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = client.getOutputStream()
                    val headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(headers.toByteArray(Charsets.ISO_8859_1))
                    var offset = 0
                    val chunk = 32 * 1024
                    while (offset < payload.size) {
                        val len = minOf(chunk, payload.size - offset)
                        out.write(payload, offset, len)
                        out.flush()
                        offset += len
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        try {
            val port = serverSocket.localPort
            val reports = mutableListOf<Pair<Long, Long>>()
            val tag = "test_get_bytes_progress"
            val result = com.storm.shijuan.data.Net.getBytes(
                url = "http://127.0.0.1:$port/book.txt",
                timeoutSec = 10L,
                tag = tag,
                onProgress = { downloaded, total ->
                    reports.add(downloaded to total)
                },
            )
            assertNotNull(result)
            assertArrayEquals(payload, result)
            assertTrue("Expected at least one progress callback", reports.isNotEmpty())
            assertEquals(payload.size.toLong(), reports.last().first)
            assertEquals(payload.size.toLong(), reports.last().second)
            for (i in 1 until reports.size) {
                assertTrue("Progress should be monotonic", reports[i].first >= reports[i - 1].first)
            }
        } finally {
            runCatching { serverSocket.close() }
            runCatching { serverThread.join(1000) }
        }
    }
}
