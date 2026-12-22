package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderFontManagerTest {

    @Test
    fun validatesFontMagicHeaders() {
        assertTrue(ReaderFontManager.isValidFontHeader(byteArrayOf(0x00, 0x01, 0x00, 0x00)))
        assertTrue(ReaderFontManager.isValidFontHeader("OTTO".toByteArray()))
        assertTrue(ReaderFontManager.isValidFontHeader("ttcf".toByteArray()))
        assertTrue(ReaderFontManager.isValidFontHeader("true".toByteArray()))
        assertFalse(ReaderFontManager.isValidFontHeader("PK\u0003\u0004".toByteArray()))
        assertFalse(ReaderFontManager.isValidFontHeader(byteArrayOf(0x00, 0x01)))
    }

    @Test
    fun sanitizesFileNamesAndDisplayNames() {
        assertEquals("方正楷体.ttf", ReaderFontManager.sanitizeFileName("方正楷体.TTF"))
        assertEquals("Noto_Serif.otf", ReaderFontManager.sanitizeFileName("Noto/Serif:*.otf"))
        assertEquals("myfont.ttf", ReaderFontManager.sanitizeFileName("myfont.unknown"))
        assertEquals("霞鹜文楷", ReaderFontManager.cleanDisplayName("霞鹜文楷.ttf"))
        assertTrue(ReaderFontManager.hasAllowedExtension("LXGWWenKai.ttf"))
        assertTrue(ReaderFontManager.hasAllowedExtension("SourceHanSerif.OTF"))
        assertFalse(ReaderFontManager.hasAllowedExtension("readme.txt"))
    }
}
