package com.storm.shijuan.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 移动端网关联网实测（默认跳过）。
 *
 * 运行方式：
 *   FANQIE_LIVE=1 ./gradlew :app:testDebugUnitTest --tests "com.storm.shijuan.data.FanqieMobileLiveTest"
 */
class FanqieMobileLiveTest {

    @Test
    fun fetchLateChapterFromMobileGateway() {
        assumeTrue("未设置 FANQIE_LIVE=1，跳过联网实测", System.getenv("FANQIE_LIVE") == "1")
        // 实测强制直连：不留代理配置，并清掉 JVM 代理系统属性
        System.clearProperty("http.proxyHost")
        System.clearProperty("http.proxyPort")
        System.clearProperty("https.proxyHost")
        System.clearProperty("https.proxyPort")
        System.clearProperty("java.net.useSystemProxies")
        Net.setProxy(Net.ProxyCfg())
        Net.setOfficialProxyActive(false)
        assertFalse("实测要求直连，不走代理", Net.proxy().usable || Net.isOfficialProxyActive())
        FanqieMobile.resetForTest()
        // 《十日终焉》第 300 章（网页版此章起只给门页/截断试读）
        val c = FanqieMobile.fetchChapter("7230042687586435636", "第300章 孤独的参与者们")
        println("FANQIE_LIVE title=${c.title} chars=${c.text.length}")
        println("FANQIE_LIVE head=${c.text.take(60).replace("\n", " / ")}")
        assertTrue("正文长度异常: ${c.text.length}", c.text.length > 800)
        assertTrue("正文未包含预期片段", c.text.contains("宋七") && c.text.contains("李警官"))
    }

    @Test
    fun searchBooksFromMobileGateway() {
        assumeTrue("未设置 FANQIE_LIVE=1，跳过联网实测", System.getenv("FANQIE_LIVE") == "1")
        System.clearProperty("http.proxyHost")
        System.clearProperty("http.proxyPort")
        System.clearProperty("https.proxyHost")
        System.clearProperty("https.proxyPort")
        System.clearProperty("java.net.useSystemProxies")
        Net.setProxy(Net.ProxyCfg())
        Net.setOfficialProxyActive(false)
        FanqieMobile.resetForTest()

        val shiri = FanqieMobile.search("十日终焉", limit = 15)
        println("FANQIE_SEARCH[十日终焉] count=${shiri.size} top=${shiri.take(3).map { "${it.name}|${it.author}|${it.url}|cover=${it.cover.isNotBlank()}|intro=${it.intro.length}" }}")
        assertTrue("搜索十日终焉应返回结果", shiri.isNotEmpty())
        assertTrue("应命中《十日终焉》", shiri.any { it.name.contains("十日终焉") && it.url.startsWith("https://fanqienovel.com/page/") })

        val mowang = FanqieMobile.search("魔王", limit = 15)
        println("FANQIE_SEARCH[魔王] count=${mowang.size} top=${mowang.take(3).map { "${it.name}|${it.author}|${it.url}|cover=${it.cover.isNotBlank()}|intro=${it.intro.length}" }}")
        assertTrue("搜索魔王应返回结果", mowang.isNotEmpty())
        assertTrue("应包含有效书名与作者", mowang.all { it.name.isNotBlank() && it.url.startsWith("https://fanqienovel.com/page/") })
    }
}
