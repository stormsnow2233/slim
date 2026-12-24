package com.storm.shijuan

import com.storm.shijuan.data.NovelContentCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NovelContentCacheRemoveSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun removeSourcePurgesMemoryAndDiskOnlyForThatSource() {
        val cacheDir = tempFolder.newFolder("cache_remove_source")
        NovelContentCache.setCacheDirForTest(cacheDir)
        val text = "这是用于测试的完整正文内容，字数足够多，排版整洁，符合缓存规范要求。"
        val fanqieUrl = "https://fanqienovel.com/reader/1"
        val otherUrl = "https://example.com/reader/1"
        NovelContentCache.put("fanqie", fanqieUrl, text)
        NovelContentCache.put("other", otherUrl, text)

        val fanqieFile = File(cacheDir, "${NovelContentCache.buildKey("fanqie", fanqieUrl)}.txt")
        val otherFile = File(cacheDir, "${NovelContentCache.buildKey("other", otherUrl)}.txt")
        assertTrue(fanqieFile.exists())
        assertTrue(otherFile.exists())

        NovelContentCache.removeSource("fanqie")

        assertNull(NovelContentCache.get("fanqie", fanqieUrl))
        assertFalse(fanqieFile.exists())
        assertEquals(text, NovelContentCache.get("other", otherUrl))
        assertTrue(otherFile.exists())
    }
}
