package com.storm.shijuan.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 拾卷私有二进制书架备份格式 (.shijuan)
 *
 * 文件结构（大端序）：
 * - [0..7]   Magic: "SHIJUAN\x01" (8 bytes)
 * - [8..9]   Format Version: uint16 (当前为 1)
 * - [10..11] Flags: uint16 (bit 0 = GZIP + 密钥流掩码)
 * - [12..19] ExportedAt: int64 (导出时间戳 ms)
 * - [20..23] PayloadCRC32: int32 (解压后二进制载荷的 CRC-32 校验码)
 * - [24..]   Masked Compressed Payload: GZIP 压缩后的二进制 TLV/记录流经 SHA-256 密钥流异或掩码
 */
object ShijuanBackup {
    private val MAGIC = byteArrayOf(
        'S'.code.toByte(),
        'H'.code.toByte(),
        'I'.code.toByte(),
        'J'.code.toByte(),
        'U'.code.toByte(),
        'A'.code.toByte(),
        'N'.code.toByte(),
        0x01,
    )
    private const val FORMAT_VERSION = 1
    private const val FLAG_GZIP_MASKED = 0x0001
    private const val HEADER_SIZE = 24
    private const val MAX_STR_BYTES = 2 * 1024 * 1024 // 2 MB 防畸形文件保护

    data class BackupData(
        val exportedAt: Long,
        val novels: List<ShelfItem>,
        val comics: List<Comic>,
        val progresses: Map<String, Store.BookProgress>,
    )

    data class ImportResult(
        val addedNovels: Int,
        val addedComics: Int,
        val totalNovels: Int,
        val totalComics: Int,
    )

    fun exportToBytes(store: Store): ByteArray {
        val novels = store.shelf()
        val comics = store.comicShelf()
        val progresses = LinkedHashMap<String, Store.BookProgress>()
        for (item in novels) {
            val url = item.book.url
            if (url.isNotBlank()) {
                progresses[url] = store.loadBookProgress(url)
            }
        }
        return encode(
            BackupData(
                exportedAt = System.currentTimeMillis(),
                novels = novels,
                comics = comics,
                progresses = progresses,
            )
        )
    }

    fun encode(data: BackupData): ByteArray {
        val rawPayload = buildBinaryPayload(data)
        val crc = CRC32().apply { update(rawPayload) }.value.toInt()

        val gzBos = ByteArrayOutputStream()
        GZIPOutputStream(gzBos).use { it.write(rawPayload) }
        val compressed = gzBos.toByteArray()
        val masked = applyKeyStreamMask(compressed, FORMAT_VERSION, data.exportedAt)

        val out = ByteBuffer.allocate(HEADER_SIZE + masked.size)
        out.put(MAGIC)
        out.putShort(FORMAT_VERSION.toShort())
        out.putShort(FLAG_GZIP_MASKED.toShort())
        out.putLong(data.exportedAt)
        out.putInt(crc)
        out.put(masked)
        return out.array()
    }

    fun parseFromBytes(bytes: ByteArray): BackupData {
        if (bytes.size < HEADER_SIZE) {
            throw IllegalArgumentException("无效的 .shijuan 文件：文件过短")
        }
        val buf = ByteBuffer.wrap(bytes)
        val magic = ByteArray(MAGIC.size)
        buf.get(magic)
        if (!magic.contentEquals(MAGIC)) {
            throw IllegalArgumentException("不是有效的 .shijuan 书架备份文件")
        }
        val version = buf.short.toInt() and 0xFFFF
        if (version !in 1..FORMAT_VERSION) {
            throw IllegalArgumentException("不支持的备份格式版本：v$version")
        }
        val flags = buf.short.toInt() and 0xFFFF
        val exportedAt = buf.long
        val expectedCrc = buf.int

        val body = ByteArray(buf.remaining())
        buf.get(body)

        val rawPayload = if ((flags and FLAG_GZIP_MASKED) != 0) {
            val compressed = applyKeyStreamMask(body, version, exportedAt)
            GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        } else {
            body
        }

        val actualCrc = CRC32().apply { update(rawPayload) }.value.toInt()
        if (actualCrc != expectedCrc) {
            throw IllegalArgumentException("备份文件校验失败，文件可能已损坏")
        }

        return readBinaryPayload(exportedAt, rawPayload)
    }

    fun applyBackup(store: Store, data: BackupData, overwrite: Boolean): ImportResult {
        val finalNovels: List<ShelfItem>
        val addedNovels: Int
        if (overwrite) {
            finalNovels = data.novels
            addedNovels = data.novels.size
        } else {
            val existing = store.shelf().toMutableList()
            val seen = existing.mapTo(HashSet()) { it.book.url to it.book.sourceId }
            var added = 0
            for (item in data.novels) {
                if (seen.add(item.book.url to item.book.sourceId)) {
                    existing.add(item)
                    added++
                }
            }
            finalNovels = existing
            addedNovels = added
        }

        val finalComics: List<Comic>
        val addedComics: Int
        if (overwrite) {
            finalComics = data.comics
            addedComics = data.comics.size
        } else {
            val existing = store.comicShelf().toMutableList()
            val seen = existing.mapTo(HashSet()) { it.url to it.sourceId }
            var added = 0
            for (comic in data.comics) {
                if (comic.sourceId != "jm" && seen.add(comic.url to comic.sourceId)) {
                    existing.add(comic)
                    added++
                }
            }
            finalComics = existing
            addedComics = added
        }

        for ((bookUrl, progress) in data.progresses) {
            if (overwrite || store.loadBookProgress(bookUrl).let { it.chapterIndex == 0 && it.page == 0 && it.scrollY == 0 }) {
                store.saveBookProgress(bookUrl, progress)
            }
        }

        store.saveShelf(finalNovels)
        store.saveComicShelf(finalComics)
        return ImportResult(
            addedNovels = addedNovels,
            addedComics = addedComics,
            totalNovels = finalNovels.size,
            totalComics = finalComics.size,
        )
    }

    private fun buildBinaryPayload(data: BackupData): ByteArray {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { out ->
            out.writeInt(data.novels.size)
            for (item in data.novels) {
                val b = item.book
                writeStr(out, b.name)
                writeStr(out, b.author)
                writeStr(out, b.cover)
                writeStr(out, b.intro)
                writeStr(out, b.latest)
                writeStr(out, b.url)
                writeStr(out, b.sourceId)
                writeStr(out, b.sourceName)
                writeStr(out, b.kind)
                writeStr(out, b.wordCount)
                out.writeBoolean(b.external)
                writeStr(out, b.downloadUrl)
                writeStr(out, b.year)
                writeStr(out, b.language)
                out.writeBoolean(b.isImported)

                out.writeInt(item.chapterIndex)
                writeStr(out, item.chapterName)
                out.writeFloat(item.progress)
                out.writeInt(item.pageIndex)
                out.writeLong(item.addedAt)
                out.writeLong(item.lastReadAt)
                out.writeInt(item.totalChapters)
            }

            out.writeInt(data.comics.size)
            for (c in data.comics) {
                writeStr(out, c.name)
                writeStr(out, c.cover)
                writeStr(out, c.author)
                writeStr(out, c.intro)
                writeStr(out, c.latest)
                writeStr(out, c.url)
                writeStr(out, c.sourceId)
                writeStr(out, c.sourceName)
                writeStr(out, c.status)
                writeStr(out, c.pathWord)
                out.writeBoolean(c.detailed)
            }

            out.writeInt(data.progresses.size)
            for ((url, p) in data.progresses) {
                writeStr(out, url)
                out.writeInt(p.chapterIndex)
                out.writeInt(p.page)
                out.writeInt(p.scrollY)
            }
        }
        return bos.toByteArray()
    }

    private fun readBinaryPayload(exportedAt: Long, rawPayload: ByteArray): BackupData {
        DataInputStream(ByteArrayInputStream(rawPayload)).use { inp ->
            val novelCount = inp.readInt().coerceAtLeast(0)
            val novels = ArrayList<ShelfItem>(novelCount.coerceAtMost(10000))
            repeat(novelCount) {
                val book = Book(
                    name = readStr(inp),
                    author = readStr(inp),
                    cover = readStr(inp),
                    intro = readStr(inp),
                    latest = readStr(inp),
                    url = readStr(inp),
                    sourceId = readStr(inp),
                    sourceName = readStr(inp),
                    kind = readStr(inp),
                    wordCount = readStr(inp),
                    external = inp.readBoolean(),
                    downloadUrl = readStr(inp),
                    year = readStr(inp),
                    language = readStr(inp),
                    isImported = inp.readBoolean(),
                )
                val chapterIndex = inp.readInt()
                val chapterName = readStr(inp)
                val progress = inp.readFloat()
                val pageIndex = inp.readInt()
                val addedAt = inp.readLong()
                val lastReadAt = inp.readLong()
                val totalChapters = inp.readInt()
                novels.add(
                    ShelfItem(
                        book = book,
                        chapterIndex = chapterIndex,
                        chapterName = chapterName,
                        progress = progress,
                        pageIndex = pageIndex,
                        addedAt = addedAt,
                        lastReadAt = lastReadAt,
                        totalChapters = totalChapters,
                    )
                )
            }

            val comicCount = inp.readInt().coerceAtLeast(0)
            val comics = ArrayList<Comic>(comicCount.coerceAtMost(10000))
            repeat(comicCount) {
                comics.add(
                    Comic(
                        name = readStr(inp),
                        cover = readStr(inp),
                        author = readStr(inp),
                        intro = readStr(inp),
                        latest = readStr(inp),
                        url = readStr(inp),
                        sourceId = readStr(inp),
                        sourceName = readStr(inp),
                        status = readStr(inp),
                        pathWord = readStr(inp),
                        detailed = inp.readBoolean(),
                    )
                )
            }

            val progressCount = inp.readInt().coerceAtLeast(0)
            val progresses = LinkedHashMap<String, Store.BookProgress>(progressCount.coerceAtMost(10000))
            repeat(progressCount) {
                val url = readStr(inp)
                val chapterIndex = inp.readInt()
                val page = inp.readInt()
                val scrollY = inp.readInt()
                if (url.isNotBlank()) {
                    progresses[url] = Store.BookProgress(chapterIndex, page, scrollY)
                }
            }

            return BackupData(
                exportedAt = exportedAt,
                novels = novels,
                comics = comics,
                progresses = progresses,
            )
        }
    }

    private fun writeStr(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        if (bytes.isNotEmpty()) out.write(bytes)
    }

    private fun readStr(inp: DataInputStream): String {
        val len = inp.readInt()
        if (len < 0 || len > MAX_STR_BYTES) {
            throw IllegalArgumentException("备份文件数据异常")
        }
        if (len == 0) return ""
        val bytes = ByteArray(len)
        inp.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun applyKeyStreamMask(input: ByteArray, version: Int, exportedAt: Long): ByteArray {
        val out = ByteArray(input.size)
        val md = MessageDigest.getInstance("SHA-256")
        val seedBuf = ByteBuffer.allocate(32)
        seedBuf.put("SHIJUAN-BIN".toByteArray(Charsets.US_ASCII))
        seedBuf.putInt(version)
        seedBuf.putLong(exportedAt)
        var block = md.digest(seedBuf.array())
        var offset = 0
        while (offset < input.size) {
            val chunk = minOf(block.size, input.size - offset)
            for (i in 0 until chunk) {
                out[offset + i] = (input[offset + i].toInt() xor block[i].toInt()).toByte()
            }
            offset += chunk
            if (offset < input.size) {
                block = md.digest(block)
            }
        }
        return out
    }
}
