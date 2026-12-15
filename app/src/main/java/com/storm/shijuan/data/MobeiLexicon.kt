package com.storm.shijuan.data

import java.io.File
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
) {

    fun tokenizeToChunks(rawText: String, maxInnerTokens: Int = MAX_INNER_TOKENS): List<LongArray> {
        var normalized = MobeiTextNormalizer.normalizeForKokoro(
            Normalizer.normalize(rawText, Normalizer.Form.NFC)
        )
        if (isPiper) {
            // Piper 词表中 `…` 与 `,` 同为停顿符(72)，将三连句号转为逗号避免连读三次句号停顿
            normalized = normalized.replace("...", ",")
        }
        if (normalized.isBlank()) return emptyList()

        val sentences = MobeiTextNormalizer.splitIntoSentences(
            normalized = normalized,
            minWords = if (isPiper) 6 else 5,
            maxWords = if (isPiper) 45 else 20,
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

        var i = 0
        val n = words.size
        val spaceId = tokenStr2Id[" "]
        while (i < n) {
            val w = words[i]
            if (w == " ") {
                if (emitSpaceToken && spaceId != null) ids.add(spaceId.toLong())
                i++
                continue
            }
            if (isPunctuation(w)) {
                tokenStr2Id[w]?.let { ids.add(it.toLong()) }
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
                    for (tid in found) ids.add(tid.toLong())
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
                            for (tid in hit) ids.add(tid.toLong())
                        }
                    }
                } else {
                    val subParts = w.split('-').filter { it.isNotBlank() }
                    if (w.contains('-') && subParts.isNotEmpty()) {
                        for (part in subParts) {
                            val hit = lexicon[part.lowercase()]
                            if (hit != null) {
                                for (tid in hit) ids.add(tid.toLong())
                            }
                        }
                    } else {
                        val lower = w.lowercase()
                        val hit = lexicon[lower]
                        if (hit != null) {
                            for (tid in hit) ids.add(tid.toLong())
                        } else if (lower.length in 1..6 && lower.all { it in 'a'..'z' }) {
                            // 未知缩写按字母回退（如 AI / VIP /App）
                            for (ch in lower) {
                                val letterPhones = lexicon[ch.toString()]
                                if (letterPhones != null) {
                                    for (tid in letterPhones) ids.add(tid.toLong())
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
                if (pId != null && (ids.size < 2 || ids[ids.lastIndex] != pId)) {
                    ids.add(pId)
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

        fun load(
            tokensFile: File,
            zhLexiconFile: File,
            enLexiconFile: File? = null,
            isPiper: Boolean = false,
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

            val lexicon = HashMap<String, IntArray>(128_000)
            var maxPhraseLen = 1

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
            )
        }
    }
}
