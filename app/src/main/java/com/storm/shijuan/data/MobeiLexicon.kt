package com.storm.shijuan.data

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/**
 * 漠北本地 TTS 词典与音素分词器：
 * - 解析 Kokoro `tokens.txt`（严格保留空格 Token ` 16` 等单字符符号）
 * - 解析 `lexicon-zh.txt`（含多字连读变调词库）与 `lexicon-us-en.txt` 直接存为紧凑 `IntArray`
 * - 支持中文最长词前向匹配（MaxPhraseLen）+ 英文分词与连字符拆分 + 长超限按停顿符安全分段
 */
class MobeiLexicon private constructor(
    private val tokenStr2Id: Map<String, Int>,
    private val lexicon: Map<String, IntArray>,
    private val maxPhraseLen: Int,
    private val breakTokenIds: Set<Int>,
    private val isPiper: Boolean,
    private val bosId: Long,
    private val eosId: Long,
    private val emitSpaceToken: Boolean,
    private val groupPadZero: Boolean,
) {
    private val hasEnglishIpa: Boolean =
        isPiper && tokenStr2Id.containsKey("ˈ") && tokenStr2Id.containsKey("ɪ")

    fun withGroupPadZero(enabled: Boolean): MobeiLexicon =
        if (enabled == groupPadZero) {
            this
        } else {
            MobeiLexicon(
                tokenStr2Id = tokenStr2Id,
                lexicon = lexicon,
                maxPhraseLen = maxPhraseLen,
                breakTokenIds = breakTokenIds,
                isPiper = isPiper,
                bosId = bosId,
                eosId = eosId,
                emitSpaceToken = emitSpaceToken,
                groupPadZero = enabled,
            )
        }

    fun tokenizeToChunks(
        rawText: String,
        maxInnerTokens: Int = MAX_INNER_TOKENS,
        firstClauseMinWords: Int = if (isPiper) 6 else 5,
    ): List<LongArray> {
        var normalized = MobeiTextNormalizer.normalizeForKokoro(
            Normalizer.normalize(rawText, Normalizer.Form.NFC)
        )
        if (isPiper) {
            // Piper 词表中 `…` 与 `,` 同为停顿符(72)，将三连句号转为逗号避免连读三次句号停顿
            normalized = normalized.replace("...", ",")
        }
        if (normalized.isBlank()) return emptyList()

        val defaultMin = if (isPiper) 6 else 5
        val sentences = MobeiTextNormalizer.splitIntoSentences(
            normalized = normalized,
            minWords = defaultMin,
            maxWords = if (isPiper) 45 else 20,
            firstClauseMinWords = firstClauseMinWords.coerceIn(1, defaultMin),
        ).ifEmpty { listOf(normalized) }

        val allChunks = ArrayList<LongArray>()
        for (sentence in sentences) {
            val ids = tokenizeSentence(sentence)
            if (ids.size > 2) {
                allChunks.addAll(splitChunkIfNeeded(ids, maxInnerTokens))
            }
        }
        return allChunks
    }

    internal fun tokenizeSentence(sentence: String): LongArray {
        val words = splitIntoWords(sentence)
        if (words.isEmpty()) return LongArray(0)

        val ids = ArrayList<Long>(words.size * 3 + 2)
        ids.add(bosId)

        fun appendId(tid: Long) {
            if (tid == 0L && groupPadZero && ids.lastOrNull() == 0L) {
                return
            }
            ids.add(tid)
            if (groupPadZero && tid in 64L..72L) {
                ids.add(0L)
            }
        }

        fun emitIpaString(ipa: String) {
            for (ch in ipa) {
                tokenStr2Id[ch.toString()]?.let { appendId(it.toLong()) }
            }
        }

        val n = words.size
        fun peekNextToneId(startIdx: Int): Int? {
            if (startIdx >= n) return null
            val nw = words[startIdx]
            if (nw == " " || isPunctuation(nw)) return null
            val entry = lexicon[nw.lowercase()] ?: return null
            return entry.firstOrNull { it in 64..68 }
        }

        var i = 0
        val spaceId = tokenStr2Id[" "]
        while (i < n) {
            val w = words[i]
            if (w == " ") {
                val shouldEmit = emitSpaceToken || (
                    groupPadZero &&
                        words.getOrNull(i - 1)?.let { prev -> prev.isNotEmpty() && !MobeiTextNormalizer.isCjk(prev[0]) && !isPunctuation(prev) } == true &&
                        words.getOrNull(i + 1)?.let { next -> next.isNotEmpty() && !MobeiTextNormalizer.isCjk(next[0]) && !isPunctuation(next) } == true
                    )
                if (shouldEmit && spaceId != null) appendId(spaceId.toLong())
                i++
                continue
            }
            if (isPunctuation(w)) {
                tokenStr2Id[w]?.let { appendId(it.toLong()) }
                i++
                continue
            }

            // 最长词前向匹配（中文多字变调词库 + 英文词组）
            var matched = false
            val maxTry = minOf(maxPhraseLen, n - i)
            val sb = StringBuilder()
            for (len in maxTry downTo 1) {
                sb.setLength(0)
                var valid = true
                for (j in i until i + len) {
                    val part = words[j]
                    if (part == " " || isPunctuation(part)) {
                        valid = false
                        break
                    }
                    val prevCjk = sb.isNotEmpty() && MobeiTextNormalizer.isCjk(sb.last())
                    val currCjk = part.isNotEmpty() && MobeiTextNormalizer.isCjk(part[0])
                    if (j > i && !(prevCjk && currCjk)) {
                        sb.append(' ')
                    }
                    sb.append(part.lowercase())
                }
                if (!valid) continue
                val found = lexicon[sb.toString()]
                if (found != null) {
                    if (isPiper && len == 1 && (w == "一" || w == "不")) {
                        val prevCh = words.getOrNull(i - 1)?.singleOrNull()
                        val nextTone = peekNextToneId(i + 1)
                        val overrideTone = when {
                            w == "不" && nextTone == 67 -> 65 // bú + 4声
                            w == "一" && prevCh != null && prevCh in "第初十零一二三四五六七八九" -> 64 // 序数/基数读 yī
                            w == "一" && nextTone == 67 -> 65 // yí + 4声
                            w == "一" && nextTone != null && nextTone in 64..66 -> 67 // yì + 1/2/3声
                            w == "一" && nextTone == null -> 64 // 孤立/句末读 yī
                            else -> null
                        }
                        var replaced = false
                        for (tid in found) {
                            if (!replaced && overrideTone != null && tid in 64..68) {
                                appendId(overrideTone.toLong())
                                replaced = true
                            } else {
                                appendId(tid.toLong())
                            }
                        }
                    } else {
                        for (tid in found) appendId(tid.toLong())
                    }
                    i += len
                    matched = true
                    break
                }
            }

            if (!matched) {
                if (w.any { MobeiTextNormalizer.isCjk(it) }) {
                    for (ch in w) {
                        val hit = lexicon[ch.toString()]
                        if (hit != null) {
                            for (tid in hit) appendId(tid.toLong())
                        }
                    }
                } else {
                    val subParts = w.split('-').filter { it.isNotBlank() }
                    if (w.contains('-') && subParts.isNotEmpty()) {
                        for (part in subParts) {
                            val lowerPart = part.lowercase()
                            val hit = lexicon[lowerPart]
                            if (hit != null) {
                                for (tid in hit) appendId(tid.toLong())
                            } else if (hasEnglishIpa) {
                                val ipaWord = PIPER_EN_IPA_WORDS[lowerPart]
                                if (ipaWord != null) {
                                    emitIpaString(ipaWord)
                                } else if (lowerPart.length in 1..8 && lowerPart.all { it in 'a'..'z' }) {
                                    for (ch in lowerPart) {
                                        PIPER_EN_LETTER_IPA[ch]?.let { emitIpaString(it) }
                                    }
                                }
                            }
                        }
                    } else {
                        val lower = w.lowercase()
                        val hit = lexicon[lower]
                        if (hit != null) {
                            for (tid in hit) appendId(tid.toLong())
                        } else if (hasEnglishIpa) {
                            val ipaWord = PIPER_EN_IPA_WORDS[lower]
                            if (ipaWord != null) {
                                emitIpaString(ipaWord)
                            } else if (lower.length in 1..8 && lower.all { it in 'a'..'z' }) {
                                for (ch in lower) {
                                    PIPER_EN_LETTER_IPA[ch]?.let { emitIpaString(it) }
                                }
                            }
                        } else if (lower.length in 1..6 && lower.all { it in 'a'..'z' }) {
                            // 未知缩写按字母回退（如 AI / VIP /App）
                            for (ch in lower) {
                                val letterPhones = lexicon[ch.toString()]
                                if (letterPhones != null) {
                                    for (tid in letterPhones) appendId(tid.toLong())
                                }
                            }
                        }
                    }
                }
                i++
            }
        }

        // 确保句末保留停顿标点以稳定语音收尾
        val trimmed = sentence.trimEnd()
        if (trimmed.isNotEmpty()) {
            val lastCharStr = trimmed.last().toString()
            if (isPunctuation(lastCharStr)) {
                val pId = tokenStr2Id[lastCharStr]?.toLong()
                val alreadyHasTail = pId != null && (
                    (ids.size >= 2 && ids[ids.lastIndex] == pId) ||
                        (groupPadZero && ids.size >= 3 && ids[ids.lastIndex] == 0L && ids[ids.lastIndex - 1] == pId)
                    )
                if (pId != null && !alreadyHasTail) {
                    appendId(pId)
                }
            }
        }

        ids.add(eosId)
        return ids.toLongArray()
    }

    private fun splitIntoWords(text: String): List<String> {
        val words = ArrayList<String>(text.length)
        var start = -1
        for (idx in text.indices) {
            val c = text[idx]
            when {
                c == ' ' || c == '\t' || c == '\n' || c == '\r' -> {
                    if (start >= 0) {
                        words.add(text.substring(start, idx))
                        start = -1
                    }
                    words.add(" ")
                }
                c == ',' || c == '.' || c == '!' || c == '?' || c == ';' || c == ':' ||
                    MobeiTextNormalizer.isCjk(c) -> {
                    if (start >= 0) {
                        words.add(text.substring(start, idx))
                        start = -1
                    }
                    words.add(c.toString())
                }
                else -> {
                    if (start < 0) start = idx
                }
            }
        }
        if (start >= 0) {
            words.add(text.substring(start))
        }
        return words
    }

    private fun splitChunkIfNeeded(ids: LongArray, maxInnerTokens: Int): List<LongArray> {
        val innerLen = ids.size - 2
        if (innerLen <= maxInnerTokens) return listOf(ids)

        val chunks = ArrayList<LongArray>()
        var pos = 1
        val end = ids.size - 1
        val frontPad = ids[0]
        val backPad = ids[ids.lastIndex]
        while (pos < end) {
            var chunkEnd = minOf(pos + maxInnerTokens, end)
            if (chunkEnd < end && breakTokenIds.isNotEmpty()) {
                for (k in chunkEnd downTo pos + 1) {
                    if (ids[k - 1].toInt() in breakTokenIds) {
                        chunkEnd = k
                        break
                    }
                }
            }
            val chunk = LongArray((chunkEnd - pos) + 2)
            chunk[0] = frontPad
            var outIdx = 1
            for (k in pos until chunkEnd) {
                chunk[outIdx++] = ids[k]
            }
            chunk[outIdx] = backPad
            chunks.add(chunk)
            pos = chunkEnd
        }
        return chunks
    }

    private fun isPunctuation(s: String): Boolean =
        s.length == 1 && s[0] in charArrayOf(',', '.', ';', ':', '!', '?')

    companion object {
        const val MAX_INNER_TOKENS = 480
        private const val BIN_MAGIC = 0x4D424C58 // "MBLX"
        private const val BIN_VERSION = 1

        fun load(
            tokensFile: File,
            zhLexiconFile: File,
            enLexiconFile: File? = null,
            isPiper: Boolean = false,
            groupPadZero: Boolean = false,
        ): MobeiLexicon {
            val tokenStr2Id = HashMap<String, Int>(256)
            tokensFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (rawLine in lines) {
                    if (rawLine.isBlank()) continue
                    val lastSpace = rawLine.lastIndexOf(' ')
                    if (lastSpace < 0) continue
                    val id = rawLine.substring(lastSpace + 1).trim().toIntOrNull() ?: continue
                    val rawSym = rawLine.substring(0, lastSpace)
                    val sym = if (rawSym.all { it == ' ' }) " " else rawSym.trim()
                    if (sym.isNotEmpty()) {
                        tokenStr2Id[sym] = id
                    }
                }
            }

            val cacheFile = File(
                zhLexiconFile.parentFile,
                if (isPiper) ".mobei_piper_lex_v1.bin" else ".mobei_kokoro_lex_v1.bin"
            )
            val cached = runCatching {
                tryLoadBinaryCache(cacheFile, tokensFile, zhLexiconFile, enLexiconFile, isPiper)
            }.getOrNull()

            val lexicon: HashMap<String, IntArray>
            var maxPhraseLen = 1
            if (cached != null) {
                lexicon = cached.first
                maxPhraseLen = cached.second
            } else {
                lexicon = HashMap(128_000)

                fun parseLexiconFile(file: File, allowEnglishPhraseLen: Boolean) {
                    if (!file.exists()) return
                    file.bufferedReader(Charsets.UTF_8, 65536).useLines { lines ->
                        for (line in lines) {
                            if (line.isBlank()) continue
                            val trimmed = line.trim()
                            val firstWs = trimmed.indexOfFirst { it == ' ' || it == '\t' }
                            if (firstWs <= 0) continue
                            val word = trimmed.substring(0, firstWs).lowercase()
                            val phonePart = trimmed.substring(firstWs + 1).trim()
                            if (phonePart.isEmpty()) continue

                            val tokens = phonePart.split(' ', '\t')
                            val idList = ArrayList<Int>(tokens.size)
                            for (tok in tokens) {
                                if (tok.isEmpty()) continue
                                val id = tokenStr2Id[tok]
                                if (id != null) {
                                    idList.add(id)
                                } else if (!isPiper) {
                                    for (c in tok) {
                                        tokenStr2Id[c.toString()]?.let { subId ->
                                            idList.add(subId)
                                        }
                                    }
                                }
                            }
                            if (idList.isNotEmpty()) {
                                val finalIds = idList.toIntArray()
                                if (!lexicon.containsKey(word)) {
                                    lexicon[word] = finalIds
                                }
                                if (allowEnglishPhraseLen || word.any { MobeiTextNormalizer.isCjk(it) }) {
                                    val wordLen = if (word.any { MobeiTextNormalizer.isCjk(it) }) word.length else 1
                                    if (wordLen > maxPhraseLen) {
                                        maxPhraseLen = wordLen
                                    }
                                }
                            }
                        }
                    }
                }

                parseLexiconFile(zhLexiconFile, allowEnglishPhraseLen = false)
                if (enLexiconFile != null && enLexiconFile.exists()) {
                    parseLexiconFile(enLexiconFile, allowEnglishPhraseLen = true)
                }

                runCatching {
                    saveBinaryCache(cacheFile, tokensFile, zhLexiconFile, enLexiconFile, isPiper, maxPhraseLen, lexicon)
                }
            }

            val bosId = if (isPiper) (tokenStr2Id["^"] ?: 1).toLong() else 0L
            val eosId = if (isPiper) (tokenStr2Id["$"] ?: 2).toLong() else 0L
            val breakChars = if (isPiper) {
                listOf(",", ".", "!", "?", ";", ":", "—", "…", "_")
            } else {
                listOf(" ", ",", ".", "!", "?", ";", ":", "—", "…")
            }
            val breakTokenIds = breakChars.mapNotNull { tokenStr2Id[it] }.toSet()

            return MobeiLexicon(
                tokenStr2Id = tokenStr2Id,
                lexicon = lexicon,
                maxPhraseLen = maxPhraseLen.coerceIn(1, 16),
                breakTokenIds = breakTokenIds,
                isPiper = isPiper,
                bosId = bosId,
                eosId = eosId,
                emitSpaceToken = !isPiper,
                groupPadZero = groupPadZero,
            )
        }

        private fun tryLoadBinaryCache(
            cacheFile: File,
            tokensFile: File,
            zhLexiconFile: File,
            enLexiconFile: File?,
            isPiper: Boolean,
        ): Pair<HashMap<String, IntArray>, Int>? {
            if (!cacheFile.isFile || cacheFile.length() < 64L) return null
            val bytes = cacheFile.readBytes()
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.int != BIN_MAGIC) return null
            if (buf.int != BIN_VERSION) return null
            if (buf.int != (if (isPiper) 1 else 0)) return null
            if (buf.long != tokensFile.length() || buf.long != tokensFile.lastModified()) return null
            if (buf.long != zhLexiconFile.length() || buf.long != zhLexiconFile.lastModified()) return null
            val enLen = enLexiconFile?.takeIf { it.exists() }?.length() ?: -1L
            val enMtime = enLexiconFile?.takeIf { it.exists() }?.lastModified() ?: -1L
            if (buf.long != enLen || buf.long != enMtime) return null

            val maxPhraseLen = buf.int
            val entryCount = buf.int
            if (entryCount <= 0 || entryCount > 2_000_000) return null

            val map = HashMap<String, IntArray>((entryCount * 4 / 3) + 16)
            for (idx in 0 until entryCount) {
                if (buf.remaining() < 3) return null
                val wordLen = buf.short.toInt() and 0xFFFF
                if (wordLen <= 0 || buf.remaining() < wordLen + 1) return null
                val wordPos = buf.position()
                val word = String(bytes, wordPos, wordLen, Charsets.UTF_8)
                buf.position(wordPos + wordLen)
                val phoneCount = buf.get().toInt() and 0xFF
                if (buf.remaining() < phoneCount * 2) return null
                val phones = IntArray(phoneCount)
                for (p in 0 until phoneCount) {
                    phones[p] = buf.short.toInt() and 0xFFFF
                }
                map[word] = phones
            }
            if (buf.hasRemaining()) return null
            return map to maxPhraseLen
        }

        private fun saveBinaryCache(
            cacheFile: File,
            tokensFile: File,
            zhLexiconFile: File,
            enLexiconFile: File?,
            isPiper: Boolean,
            maxPhraseLen: Int,
            lexicon: Map<String, IntArray>,
        ) {
            if (lexicon.isEmpty()) return
            var totalPayload = 68 // 12 (magic/ver/flag) + 48 (6 longs) + 8 (maxPhrase/count)
            val entries = ArrayList<Pair<ByteArray, IntArray>>(lexicon.size)
            for ((k, v) in lexicon) {
                val kb = k.toByteArray(Charsets.UTF_8)
                if (kb.isEmpty() || kb.size > 65535 || v.size > 255) return
                for (tid in v) {
                    if (tid < 0 || tid > 65535) return
                }
                entries.add(kb to v)
                totalPayload += 3 + kb.size + v.size * 2
            }

            val buf = ByteBuffer.allocate(totalPayload).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(BIN_MAGIC)
            buf.putInt(BIN_VERSION)
            buf.putInt(if (isPiper) 1 else 0)
            buf.putLong(tokensFile.length())
            buf.putLong(tokensFile.lastModified())
            buf.putLong(zhLexiconFile.length())
            buf.putLong(zhLexiconFile.lastModified())
            val enLen = enLexiconFile?.takeIf { it.exists() }?.length() ?: -1L
            val enMtime = enLexiconFile?.takeIf { it.exists() }?.lastModified() ?: -1L
            buf.putLong(enLen)
            buf.putLong(enMtime)
            buf.putInt(maxPhraseLen)
            buf.putInt(entries.size)
            for ((kb, phones) in entries) {
                buf.putShort(kb.size.toShort())
                buf.put(kb)
                buf.put(phones.size.toByte())
                for (tid in phones) {
                    buf.putShort(tid.toShort())
                }
            }

            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmpFile.writeBytes(buf.array())
            if (cacheFile.exists()) cacheFile.delete()
            if (!tmpFile.renameTo(cacheFile)) {
                cacheFile.writeBytes(buf.array())
                tmpFile.delete()
            }
        }

        fun parseTokensFromPiperJson(jsonFile: File): String? {
            if (!jsonFile.isFile) return null
            val raw = runCatching { jsonFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            val keyIdx = raw.indexOf("\"phoneme_id_map\"")
            if (keyIdx < 0) return null
            val objStart = raw.indexOf('{', keyIdx)
            if (objStart < 0) return null

            val pairs = ArrayList<Pair<String, Int>>(260)
            var i = objStart + 1
            val n = raw.length
            while (i < n) {
                while (i < n && (raw[i].isWhitespace() || raw[i] == ',')) i++
                if (i >= n || raw[i] == '}') break
                if (raw[i] != '"') {
                    i++
                    continue
                }
                i++
                val symSb = StringBuilder()
                while (i < n) {
                    val c = raw[i++]
                    if (c == '"') break
                    if (c == '\\' && i < n) {
                        when (val esc = raw[i++]) {
                            '"', '\\', '/' -> symSb.append(esc)
                            'n' -> symSb.append('\n')
                            'r' -> symSb.append('\r')
                            't' -> symSb.append('\t')
                            'u' -> {
                                if (i + 4 <= n) {
                                    val code = raw.substring(i, i + 4).toIntOrNull(16)
                                    if (code != null) symSb.append(code.toChar())
                                    i += 4
                                }
                            }
                            else -> symSb.append(esc)
                        }
                    } else {
                        symSb.append(c)
                    }
                }
                while (i < n && raw[i] != '[') {
                    if (raw[i] == '}') break
                    i++
                }
                if (i >= n || raw[i] != '[') break
                i++
                while (i < n && raw[i].isWhitespace()) i++
                val numStart = i
                while (i < n && raw[i].isDigit()) i++
                val id = if (i > numStart) raw.substring(numStart, i).toIntOrNull() else null
                val arrEnd = raw.indexOf(']', i)
                if (arrEnd < 0) break
                i = arrEnd + 1

                val sym = symSb.toString()
                if (id != null && sym.isNotEmpty() && '\n' !in sym && '\r' !in sym) {
                    pairs.add(sym to id)
                }
            }
            if (pairs.size < 50) return null
            return buildString(pairs.size * 8) {
                for ((sym, id) in pairs.sortedBy { it.second }) {
                    append(sym).append(' ').append(id).append('\n')
                }
            }
        }

        private val PIPER_EN_LETTER_IPA = mapOf(
            'a' to "ˈeɪ",
            'b' to "bˈiː",
            'c' to "sˈiː",
            'd' to "dˈiː",
            'e' to "ˈiː",
            'f' to "ˈɛf",
            'g' to "ʤˈiː",
            'h' to "ˈeɪtʃ",
            'i' to "ˈaɪ",
            'j' to "ʤˈeɪ",
            'k' to "kˈeɪ",
            'l' to "ˈɛl",
            'm' to "ˈɛm",
            'n' to "ˈɛn",
            'o' to "ˈoʊ",
            'p' to "pˈiː",
            'q' to "kjˈuː",
            'r' to "ˈɑːɹ",
            's' to "ˈɛs",
            't' to "tˈiː",
            'u' to "jˈuː",
            'v' to "vˈiː",
            'w' to "dˈʌbəljˌuː",
            'x' to "ˈɛks",
            'y' to "wˈaɪ",
            'z' to "zˈiː",
        )

        private val PIPER_EN_IPA_WORDS = mapOf(
            "ok" to "oʊkˈeɪ",
            "yes" to "jˈɛs",
            "no" to "nˈoʊ",
            "bye" to "bˈaɪ",
            "hello" to "həlˈoʊ",
            "hi" to "hˈaɪ",
            "sorry" to "sˈɑːɹi",
            "thanks" to "θˈæŋks",
            "good" to "ɡˈʊd",
            "nice" to "nˈaɪs",
            "cool" to "kˈuːl",
            "god" to "ɡˈɑːd",
            "boss" to "bˈɑːs",
            "bug" to "bˈʌɡ",
            "app" to "ˈæp",
            "pro" to "pɹˈoʊ",
            "max" to "mˈæks",
            "plus" to "plˈʌs",
            "mini" to "mˈɪni",
            "level" to "lˈɛvəl",
            "skill" to "skˈɪl",
            "wifi" to "wˈaɪfˈaɪ",
            "oppo" to "ˈɑːpoʊ",
            "vivo" to "vˈiːvoʊ",
            "android" to "ˈændɹɔɪd",
            "ios" to "ˌaɪoʊˈɛs",
            "ram" to "ɹˈæm",
        )
    }
}
