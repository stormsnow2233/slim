package com.storm.shijuan.data

import android.content.SharedPreferences
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TocAndCfHardeningTest {

    @Test
    fun tocLooksRealAndStoreTocSaneRejectWenku8PoisonedButtons() {
        val bookUrl = "https://www.wenku8.cc/book/2883.htm"
        val poisoned = listOf(
            Chapter("推一下!", "https://www.wenku8.cc/modules/article/uservote.php?id=2883", 0),
            Chapter("加入书架", "https://www.wenku8.cc/modules/article/addbookcase.php?bid=2883", 1),
            Chapter("查看书评", "https://www.wenku8.cc/modules/article/reviews.php?aid=2883", 2),
        )
        assertFalse("BookRepo.tocLooksReal 必须拒绝 wenku8 按钮假目录", BookRepo.tocLooksReal(bookUrl, poisoned))

        val dir = Files.createTempDirectory("toc_sane_test").toFile()
        try {
            val sp = SimplePrefs()
            val store = Store(sp, dir)
            assertFalse("Store.tocSane 必须拒绝 wenku8 按钮假目录", store.tocSane(bookUrl, poisoned))

            val labelOnlyPoisoned = listOf(
                Chapter("推一下!", "https://example.com/a/1.html", 0),
                Chapter("加入书架", "https://example.com/a/2.html", 1),
            )
            assertFalse("纯动作标签假目录也必须被拒绝", BookRepo.tocLooksReal(bookUrl, labelOnlyPoisoned))
            assertFalse("Store.tocSane 必须拒绝纯动作标签假目录", store.tocSane(bookUrl, labelOnlyPoisoned))

            val realChapters = (1..20).map { i ->
                val title = if (i == 5) "第5章 投票表决" else "第${i}章 正文章节"
                Chapter(title, "https://www.wenku8.cc/novel/2/2883/${115000 + i}.htm", i - 1)
            }
            assertTrue("正常目录（含『第5章 投票表决』）不应误杀", BookRepo.tocLooksReal(bookUrl, realChapters))
            assertTrue("Store.tocSane 不应误杀正常目录", store.tocSane(bookUrl, realChapters))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeLoadTocSelfHealsPoisonedV2Entry() {
        val bookUrl = "https://www.wenku8.cc/book/2883.htm"
        val dir = Files.createTempDirectory("toc_heal_test").toFile()
        try {
            val sp = SimplePrefs()
            val v2Key = "toc_v2_${bookUrl.hashCode()}"
            val poisonedJson = JSONArray().apply {
                put(JSONArray().put("推一下!").put("https://www.wenku8.cc/modules/article/uservote.php?id=2883"))
                put(JSONArray().put("加入书架").put("https://www.wenku8.cc/modules/article/addbookcase.php?bid=2883"))
            }.toString()
            sp.edit().putString(v2Key, poisonedJson).apply()

            val store = Store(sp, dir)
            val loaded = store.loadToc(bookUrl)
            assertTrue("污染目录缓存应返回空列表", loaded.isEmpty())
            assertNull("loadToc 发现污染缓存后应自动删除 toc_v2_* 键完成自愈", sp.getString(v2Key, null))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun explicitTocParseDefersToTocLinkBeforeGuessToc() {
        val pageUrl = "https://www.wenku8.cc/book/2883.htm"
        val detailHtml = """
            <html><body>
              <div id="content">
                <table>
                  <tr>
                    <td><a href="/modules/article/uservote.php?id=2883">推一下!</a></td>
                    <td><a href="/modules/article/addbookcase.php?bid=2883">加入书架</a></td>
                    <td><a href="/modules/article/reviews.php?aid=2883">查看书评</a></td>
                  </tr>
                </table>
                <div class="nav"><a href="/novel/2/2883/index.htm">小说目录</a></div>
              </div>
            </body></html>
        """.trimIndent()
        val doc = Rules.parse(detailHtml)
        val rule = TocRule(
            link = "a:contains(小说目录)@href",
            list = "td.ccss a",
            name = "@text",
            url = "@href",
        )

        val explicitOnly = BookRepo.parseTocList(doc, pageUrl, rule, allowFallback = false)
        assertTrue(
            "显式规则在详情页未命中时不得触发 guessToc 误抓 #content table td a 按钮，实际: $explicitOnly",
            explicitOnly.isEmpty(),
        )

        val resolvedLink = BookRepo.resolveTocLink(doc, pageUrl, rule)
        assertEquals("https://www.wenku8.cc/novel/2/2883/index.htm", resolvedLink)
    }

    @Test
    fun cloudflarePreferredDefaultsOffAndExcludesPoisonedIps() {
        assertFalse("Net.isCloudflarePreferredEnabled 默认应为 false", Net.isCloudflarePreferredEnabled())
        assertFalse("104.16.132.229 不应在 cfCandidateIps 中", "104.16.132.229" in Net.cfCandidateIps)
        assertFalse("104.16.133.229 不应在 cfCandidateIps 中", "104.16.133.229" in Net.cfCandidateIps)

        val dir = Files.createTempDirectory("cf_default_test").toFile()
        try {
            val store = Store(SimplePrefs(), dir)
            assertFalse("Store.cfPreferredIpEnabled 默认应为 false", store.cfPreferredIpEnabled())
        } finally {
            dir.deleteRecursively()
        }
    }

    private class SimplePrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) { pending[key] = value; removals.remove(key) }
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                if (key != null) { pending[key] = values?.toSet(); removals.remove(key) }
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) { pending[key] = value; removals.remove(key) }
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) { pending[key] = value; removals.remove(key) }
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) { pending[key] = value; removals.remove(key) }
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) { pending[key] = value; removals.remove(key) }
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) { removals.add(key); pending.remove(key) }
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true; pending.clear(); removals.clear()
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                for (k in removals) map.remove(k)
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }
}
