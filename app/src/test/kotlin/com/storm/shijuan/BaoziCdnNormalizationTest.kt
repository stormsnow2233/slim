package com.storm.shijuan

import com.storm.shijuan.data.source.comic.BaoziComicSource
import com.storm.shijuan.data.source.comic.ComicDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaoziCdnNormalizationTest {

    private val source = BaoziComicSource()

    @Test
    fun normalizeImageUrlRewritesDeadBaoziCdnHostsToStaticTw() {
        assertEquals(
            "https://static-tw.baozimh.com/scomic/yirenzhixia/0/1.jpg",
            source.normalizeImageUrl("https://s1.baozicdn.com/scomic/yirenzhixia/0/1.jpg"),
        )
        assertEquals(
            "https://static-tw.baozimh.com/scomic/yirenzhixia/0/2.jpg",
            source.normalizeImageUrl("https://s2.baozicdn.com/scomic/yirenzhixia/0/2.jpg"),
        )
        assertEquals(
            "https://static-tw.baozimh.com/scomic/yirenzhixia/0/3.jpg",
            source.normalizeImageUrl("https://s1.bzcdn.net/scomic/yirenzhixia/0/3.jpg"),
        )
        assertEquals(
            "https://static-tw.baozimh.com/scomic/yirenzhixia/0/4.jpg",
            source.normalizeImageUrl("https://s2.bzcdn.net/scomic/yirenzhixia/0/4.jpg"),
        )
        assertEquals(
            "https://static-tw.baozimh.com/cover/demo.jpg?w=285&h=375",
            source.normalizeImageUrl("//s.baozicdn.com/cover/demo.jpg?w=285&amp;h=375"),
        )
        assertEquals(
            "https://static-tw.baozimh.com/scomic/yirenzhixia/0/5.jpg",
            source.normalizeImageUrl("https://static-tw.baozimh.com/scomic/yirenzhixia/0/5.jpg"),
        )
        assertEquals(
            "https://i.hamreus.com/ps1/foo/1.jpg",
            source.normalizeImageUrl("https://i.hamreus.com/ps1/foo/1.jpg"),
        )
    }

    @Test
    fun isValidComicImageRecognizesStaticTwAndRejectsCoversAndDecoys() {
        assertTrue(
            source.isValidComicImage(
                "https://static-tw.baozimh.com/scomic/yirenzhixia/0/1.jpg",
                "yirenzhixia",
            ),
        )
        assertTrue(
            source.isValidComicImage(
                "https://static-tw.baozimh.com/p/1.jpg",
                "yirenzhixia",
            ),
        )
        assertFalse(
            source.isValidComicImage(
                "https://static-tw.baozimh.com/cover/yirenzhixia.jpg",
                "yirenzhixia",
            ),
        )
        assertFalse(
            source.isValidComicImage(
                "https://static-tw.baozimh.com/scomic/meishaonianbangjiashijian/0/1.jpg",
                "yirenzhixia",
            ),
        )
        assertTrue(
            source.isValidComicImage(
                "https://static-tw.baozimh.com/scomic/meishaonianbangjiashijian/0/1.jpg",
                "meishaonianbangjiashijian",
            ),
        )
    }

    @Test
    fun comicDownloaderCandidateUrlsPrioritizeStaticTwWithFallbacks() {
        assertEquals(
            listOf(
                "https://static-tw.baozimh.com/scomic/foo/1.jpg",
                "https://s1.baozicdn.com/scomic/foo/1.jpg",
                "https://s1.bzcdn.net/scomic/foo/1.jpg",
            ),
            ComicDownloader.candidateImageUrls("https://static-tw.baozimh.com/scomic/foo/1.jpg"),
        )
        assertEquals(
            listOf(
                "https://static-tw.baozimh.com/scomic/foo/1.jpg",
                "https://s1.baozicdn.com/scomic/foo/1.jpg",
                "https://s1.bzcdn.net/scomic/foo/1.jpg",
            ),
            ComicDownloader.candidateImageUrls("https://s1.baozicdn.com/scomic/foo/1.jpg"),
        )
        assertEquals(
            listOf(
                "https://static-tw.baozimh.com/scomic/foo/1.jpg",
                "https://s1.baozicdn.com/scomic/foo/1.jpg",
                "https://s1.bzcdn.net/scomic/foo/1.jpg",
                "https://s2.bzcdn.net/scomic/foo/1.jpg",
            ),
            ComicDownloader.candidateImageUrls("https://s2.bzcdn.net/scomic/foo/1.jpg"),
        )
        assertEquals(
            listOf("https://i.hamreus.com/ps1/foo/1.jpg"),
            ComicDownloader.candidateImageUrls("https://i.hamreus.com/ps1/foo/1.jpg"),
        )
    }
}
