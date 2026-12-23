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
        firstClauseMinWords: Int = if (isPiper) 20 else 10,
    ): List<LongArray> {
        var normalized = MobeiTextNormalizer.normalizeForKokoro(
            Normalizer.normalize(rawText, Normalizer.Form.NFC)
        )
        if (isPiper) {
            // Piper 词表中 `…` 与 `,` 同为停顿符(72)，将三连句号转为逗号避免连读三次句号停顿
            normalized = normalized.replace("...", ",")
        }
        if (normalized.isBlank()) return emptyList()

        val defaultMin = if (isPiper) 20 else 10
        val sentences = MobeiTextNormalizer.splitIntoSentences(
            normalized = normalized,
            minWords = defaultMin,
            maxWords = if (isPiper) 46 else 24,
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
            val firstWord = words[startIdx]
            if (firstWord == " " || isPunctuation(firstWord)) return null
            val maxLook = minOf(maxPhraseLen, n - startIdx)
            val sbLook = StringBuilder()
            for (len in maxLook downTo 1) {
                sbLook.setLength(0)
                var valid = true
                for (k in startIdx until startIdx + len) {
                    val part = words[k]
                    if (part == " " || isPunctuation(part)) {
                        valid = false
                        break
                    }
                    val prevCjk = sbLook.isNotEmpty() && MobeiTextNormalizer.isCjk(sbLook.last())
                    val currCjk = part.isNotEmpty() && MobeiTextNormalizer.isCjk(part[0])
                    if (k > startIdx && !(prevCjk && currCjk)) sbLook.append(' ')
                    sbLook.append(part.lowercase())
                }
                if (!valid) continue
                val entry = lexicon[sbLook.toString()]
                if (entry != null) {
                    return entry.firstOrNull { it in 64..68 }
                }
            }
            return null
        }

        fun resolvePhones(vararg phones: String): IntArray? {
            val out = IntArray(phones.size)
            for (idx in phones.indices) {
                out[idx] = tokenStr2Id[phones[idx]] ?: return null
            }
            return out
        }

        fun resolveContextualOverride(idx: Int, ch: String): IntArray? {
            if (!isPiper) return null
            val prev1 = words.getOrNull(idx - 1)?.singleOrNull()
            val prev2 = words.getOrNull(idx - 2)?.singleOrNull()
            val next1 = words.getOrNull(idx + 1)?.singleOrNull()
            val prevCtx = buildString(4) {
                for (k in maxOf(0, idx - 4) until idx) {
                    val p = words[k]
                    if (p.length == 1 && MobeiTextNormalizer.isCjk(p[0])) append(p) else setLength(0)
                }
            }
            return when (ch) {
                "地" -> {
                    val isRedup = prev1 != null && prev2 != null && prev1 == prev2 && MobeiTextNormalizer.isCjk(prev1)
                    val isAdvPrefix = ADVERBIAL_DE_PREFIXES.any { prevCtx.endsWith(it) }
                    val isGeneralAdvDe = prev1 != null && next1 != null &&
                        MobeiTextNormalizer.isCjk(prev1) && MobeiTextNormalizer.isCjk(next1) &&
                        prev1 !in NOUN_DI_PREV_CHARS && next1 !in NOUN_DI_NEXT_CHARS
                    if (isRedup || isAdvPrefix || isGeneralAdvDe) resolvePhones("d", "e", "5") else null
                }
                "得" -> {
                    val modalBlockedPrev = prev1 != null && prev1 in "值觉记舍懒显变免省恨巴获求赢懂"
                    val isModalPrev = prev1 != null && prev1 in "总非真还就我你他她它" && !modalBlockedPrev
                    val isModalNext = next1 != null && next1 in "先去走回跑找想说问看听写做吃喝穿用拿放让把给等赶马立好有要能花用靠重离"
                    val isVerbCompPrev = (prev1 != null && prev1 in VERB_COMPLEMENT_PREV_CHARS) ||
                        prevCtx.endsWith("明白") || prevCtx.endsWith("清楚") || prevCtx.endsWith("糊涂") ||
                        prevCtx.endsWith("高兴") || prevCtx.endsWith("开心") || prevCtx.endsWith("紧张")
                    val compBlockedNext = next1 == null || next1 in "了到出住过以失罪胜意计手当力分主空宠道"
                    when {
                        !modalBlockedPrev && (isModalPrev && next1 != null && MobeiTextNormalizer.isCjk(next1) && !compBlockedNext || (prev1 == null || prev1 !in VERB_COMPLEMENT_PREV_CHARS) && isModalNext) ->
                            resolvePhones("d", "ei", "3")
                        isVerbCompPrev && next1 != null && MobeiTextNormalizer.isCjk(next1) && !compBlockedNext ->
                            resolvePhones("d", "e", "5")
                        else -> null
                    }
                }
                "传" -> {
                    val isBioTitle = prev1 != null && prev1 in "自外小别列正秘家言野评水传"
                    val isVerbNext = next1 != null && next1 in "出来去开回递音神给到入达扬诵闻播话令召唤送承授世染统真热感动"
                    if (!isBioTitle && isVerbNext) resolvePhones("ch", "uan", "2") else null
                }
                "差" -> {
                    if (next1 != null && next1 in "点一不太很多劲评别距价错额强池" && prev1 !in listOf('出', '公', '钦', '参')) {
                        resolvePhones("ch", "a", "4")
                    } else null
                }
                else -> null
            }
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
                    } else if (isPiper && len == 1) {
                        val contextual = resolveContextualOverride(i, w)
                        val emitArr = contextual ?: found
                        val nextW = words.getOrNull(i + 1)
                        val isTone3Redup = contextual == null && w.length == 1 && MobeiTextNormalizer.isCjk(w[0]) &&
                            nextW == w && emitArr.any { it == 66 }
                        if (isTone3Redup) {
                            var sandhiDone = false
                            for (tid in emitArr) {
                                if (!sandhiDone && tid == 66) {
                                    appendId(65L)
                                    sandhiDone = true
                                } else {
                                    appendId(tid.toLong())
                                }
                            }
                        } else {
                            for (tid in emitArr) appendId(tid.toLong())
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

        if (isPiper) {
            // 通用普通话连续上声（三声 66）变调：句内不被标点隔开的连续三声按韵律分组变为二声（65）
            val run = ArrayList<Int>(8)
            fun flushTone3Run() {
                val k = run.size
                if (k == 2) {
                    ids[run[0]] = 65L
                } else if (k == 3) {
                    ids[run[0]] = 65L
                    ids[run[1]] = 65L
                } else if (k == 4) {
                    ids[run[0]] = 65L
                    ids[run[2]] = 65L
                } else if (k >= 5) {
                    for (m in 0 until k - 1) {
                        if (m % 2 == 0 || m == k - 2) ids[run[m]] = 65L
                    }
                }
                run.clear()
            }
            for (pos in ids.indices) {
                val tid = ids[pos]
                when (tid) {
                    66L -> run.add(pos)
                    64L, 65L, 67L, 68L, 69L, 70L, 71L, 72L -> flushTone3Run()
                }
            }
            flushTone3Run()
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
        private const val BIN_VERSION = 2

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
                if (isPiper) ".mobei_piper_lex_v2.bin" else ".mobei_kokoro_lex_v1.bin"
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

            if (isPiper && lexicon.size > 100) {
                maxPhraseLen = maxOf(maxPhraseLen, injectNovelCompoundFallbacks(lexicon, tokenStr2Id))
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

        private val ADVERBIAL_DE_PREFIXES = setOf(
            "猛", "逐渐", "渐渐", "不停", "不断", "不住", "不由", "拼命", "迅速", "飞快", "径直",
            "冷静", "平静", "温柔", "惊愕", "疑惑", "愤怒", "无奈", "失望", "下意识",
            "警觉", "警惕", "悄无声息", "缓缓", "轻声", "低声", "沉声", "急忙", "连忙", "小心", "仔细",
            "不动声色", "若无其事", "情不自禁", "不由自主", "小心翼翼", "毫不犹豫", "若有所思",
        )

        private const val NOUN_DI_PREV_CHARS =
            "天大土原本外内各两此某圣禁宝绝空平草雪山湿荒野沙泥水陆盆场阵基墓腹余境田一满遍落倒跪趴躺坐贴扫拖擦种耕翻占圈卖买租批在到离驻守"

        private const val NOUN_DI_NEXT_CHARS =
            "面方下上表层球图震主狱牢位理盘界势窖洞铁标名租皮契基雷瓜毯步点区道"

        private const val VERB_COMPLEMENT_PREV_CHARS =
            "跑走说笑哭喊叫看听写做打吓惊气急累疼痛慌忙抓站坐飞吃喝长变显滑摔热冷好坏快慢高低多少远近亮暗懂惨重轻稳准"

        private val PIPER_NOVEL_COMPOUND_FALLBACKS = mapOf(
            "传来" to arrayOf("ch", "uan", "2", "l", "ai", "2"),
            "传出" to arrayOf("ch", "uan", "2", "ch", "u", "1"),
            "传回" to arrayOf("ch", "uan", "2", "h", "ui", "2"),
            "传开" to arrayOf("ch", "uan", "2", "k", "ai", "1"),
            "传到" to arrayOf("ch", "uan", "2", "d", "ao", "4"),
            "传给" to arrayOf("ch", "uan", "2", "g", "ei", "3"),
            "传音" to arrayOf("ch", "uan", "2", "Ø", "in", "1"),
            "传话" to arrayOf("ch", "uan", "2", "h", "ua", "4"),
            "传唤" to arrayOf("ch", "uan", "2", "h", "uan", "4"),
            "传授" to arrayOf("ch", "uan", "2", "sh", "ou", "4"),
            "差点儿" to arrayOf("ch", "a", "4", "d", "ian", "3", "Ø", "er", "5"),
            "猛地" to arrayOf("m", "eng", "3", "d", "e", "5"),
            "渐渐地" to arrayOf("j", "ian", "4", "j", "ian", "4", "d", "e", "5"),
            "慢慢地" to arrayOf("m", "an", "4", "m", "an", "4", "d", "e", "5"),
            "轻轻地" to arrayOf("q", "ing", "1", "q", "ing", "1", "d", "e", "5"),
            "冷冷地" to arrayOf("l", "eng", "2", "l", "eng", "3", "d", "e", "5"),
            "缓缓" to arrayOf("h", "uan", "2", "h", "uan", "3"),
            "缓缓地" to arrayOf("h", "uan", "2", "h", "uan", "3", "d", "e", "5"),
            "紧紧地" to arrayOf("j", "in", "2", "j", "in", "3", "d", "e", "5"),
            "狠狠地" to arrayOf("h", "en", "2", "h", "en", "3", "d", "e", "5"),
            "悄悄地" to arrayOf("q", "iao", "1", "q", "iao", "1", "d", "e", "5"),
            "静静地" to arrayOf("j", "ing", "4", "j", "ing", "4", "d", "e", "5"),
            "不停地" to arrayOf("b", "u", "4", "t", "ing", "2", "d", "e", "5"),
            "不断地" to arrayOf("b", "u", "2", "d", "uan", "4", "d", "e", "5"),
            "不住地" to arrayOf("b", "u", "2", "zh", "u", "4", "d", "e", "5"),
            "微微地" to arrayOf("w", "ei", "1", "w", "ei", "1", "d", "e", "5"),
            "淡淡地" to arrayOf("d", "an", "4", "d", "an", "4", "d", "e", "5"),
            "深深地" to arrayOf("sh", "en", "1", "sh", "en", "1", "d", "e", "5"),
            "默默地" to arrayOf("m", "o", "4", "m", "o", "4", "d", "e", "5"),
            "变得" to arrayOf("b", "ian", "4", "d", "e", "5"),
            "隐藏" to arrayOf("Ø", "in", "3", "c", "ang", "2"),
            "露出" to arrayOf("l", "u", "4", "ch", "u", "1"),
            // 高频网文多音字词组消歧（重/长/行/觉/朝/降/强/弹/角/藏/背/血/差）
            "重生" to arrayOf("ch", "ong", "2", "sh", "eng", "1"),
            "重逢" to arrayOf("ch", "ong", "2", "f", "eng", "2"),
            "重塑" to arrayOf("ch", "ong", "2", "s", "u", "4"),
            "重伤" to arrayOf("zh", "ong", "4", "sh", "ang", "1"),
            "沉重" to arrayOf("ch", "en", "2", "zh", "ong", "4"),
            "长老" to arrayOf("zh", "ang", "2", "l", "ao", "3"),
            "成长" to arrayOf("ch", "eng", "2", "zh", "ang", "3"),
            "长辈" to arrayOf("zh", "ang", "3", "b", "ei", "4"),
            "长生" to arrayOf("ch", "ang", "2", "sh", "eng", "1"),
            "修行" to arrayOf("x", "iu", "1", "x", "ing", "2"),
            "行为" to arrayOf("x", "ing", "2", "w", "ei", "2"),
            "同行" to arrayOf("t", "ong", "2", "x", "ing", "2"),
            "觉醒" to arrayOf("j", "ue", "2", "x", "ing", "3"),
            "觉悟" to arrayOf("j", "ue", "2", "w", "u", "4"),
            "直觉" to arrayOf("zh", "i", "2", "j", "ue", "2"),
            "错觉" to arrayOf("c", "uo", "4", "j", "ue", "2"),
            "王朝" to arrayOf("w", "ang", "2", "ch", "ao", "2"),
            "朝代" to arrayOf("ch", "ao", "2", "d", "ai", "4"),
            "朝廷" to arrayOf("ch", "ao", "2", "t", "ing", "2"),
            "朝阳" to arrayOf("zh", "ao", "1", "Ø", "iang", "2"),
            "降临" to arrayOf("j", "iang", "4", "l", "in", "2"),
            "降落" to arrayOf("j", "iang", "4", "l", "uo", "4"),
            "投降" to arrayOf("t", "ou", "2", "x", "iang", "2"),
            "降服" to arrayOf("x", "iang", "2", "f", "u", "2"),
            "倔强" to arrayOf("j", "ue", "2", "j", "iang", "4"),
            "勉强" to arrayOf("m", "ian", "2", "q", "iang", "3"),
            "强迫" to arrayOf("q", "iang", "3", "p", "o", "4"),
            "弹指" to arrayOf("t", "an", "2", "zh", "i", "3"),
            "子弹" to arrayOf("z", "i", "3", "d", "an", "4"),
            "主角" to arrayOf("zh", "u", "3", "j", "ue", "2"),
            "配角" to arrayOf("p", "ei", "4", "j", "ue", "2"),
            "角色" to arrayOf("j", "ue", "2", "s", "e", "4"),
            "宝藏" to arrayOf("b", "ao", "3", "z", "ang", "4"),
            "躲藏" to arrayOf("d", "uo", "3", "c", "ang", "2"),
            "背负" to arrayOf("b", "ei", "1", "f", "u", "4"),
            "违背" to arrayOf("w", "ei", "2", "b", "ei", "4"),
            "鲜血" to arrayOf("x", "ian", "1", "x", "ue", "4"),
            "血脉" to arrayOf("x", "ue", "4", "m", "ai", "4"),
            "流血" to arrayOf("l", "iu", "2", "x", "ue", "4"),
            "差错" to arrayOf("ch", "a", "1", "c", "uo", "4"),
            "差别" to arrayOf("ch", "a", "1", "b", "ie", "2"),
            "出差" to arrayOf("ch", "u", "1", "ch", "ai", "1"),
        )

        private fun injectNovelCompoundFallbacks(
            lexicon: HashMap<String, IntArray>,
            tokenStr2Id: Map<String, Int>,
        ): Int {
            val sepId = tokenStr2Id["_"]
            var maxAddedLen = 1
            for ((word, phones) in PIPER_NOVEL_COMPOUND_FALLBACKS) {
                if (lexicon.containsKey(word)) continue
                val ids = ArrayList<Int>(phones.size + phones.size / 3)
                var valid = true
                for (p in phones) {
                    val tid = tokenStr2Id[p]
                    if (tid == null) {
                        valid = false
                        break
                    }
                    ids.add(tid)
                    if (sepId != null && p in listOf("1", "2", "3", "4", "5")) {
                        ids.add(sepId)
                    }
                }
                if (valid && ids.isNotEmpty()) {
                    lexicon[word] = ids.toIntArray()
                    if (word.length > maxAddedLen) maxAddedLen = word.length
                }
            }
            return maxAddedLen
        }
    }
}
