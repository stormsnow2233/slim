package com.storm.shijuan

import com.storm.shijuan.data.JmComicSource
import com.storm.shijuan.data.JmImageDescrambler
import org.junit.Assert.*
import org.junit.Test

class JmComicTest {

    @Test
    fun testParseSrcAndSegNum() {
        val src = "https://cdn-msp3.jmdanjonproxy.vip/media/photos/1488712/00001.webp"
        val parsed = JmImageDescrambler.parseSrc(src)
        assertNotNull(parsed)
        assertEquals(1488712, parsed!!.first)
        assertEquals("00001", parsed.second)

        val num = JmImageDescrambler.segNum(parsed.first, parsed.second)
        assertEquals(4, num)

        // Below SCRAMBLE_ID should not be scrambled
        val numLow = JmImageDescrambler.segNum(100000, "00001")
        assertEquals(0, numLow)

        // Issue #1: chapter 421926 image 00002.webp
        val numIssue1 = JmImageDescrambler.segNum(421926, "00002")
        assertEquals(12, numIssue1)
    }

    @Test
    fun onlyScrambledPageUrlsUseStripDecoding() {
        val page = "https://example.org/media/photos/421926/00002"
        assertEquals(12, JmImageDescrambler.stripCount("$page.webp?v=2#page"))
        assertEquals(0, JmImageDescrambler.stripCount("$page.GIF?v=2"))
        assertEquals(0, JmImageDescrambler.stripCount("file:///comics/jm_123/ch0/2.webp"))
        assertEquals(0, JmImageDescrambler.stripCount("https://example.org/media/albums/421926_3x4.jpg"))
    }

    @Test
    fun testJmSourceInstantiationAndHeaders() {
        val source = JmComicSource()
        assertEquals("jm", source.id)
        assertEquals("JMcomic", source.name)
        val headers = source.headers()
        assertFalse(headers.containsKey("token"))
        assertTrue(headers.containsKey("User-Agent"))
    }
}
