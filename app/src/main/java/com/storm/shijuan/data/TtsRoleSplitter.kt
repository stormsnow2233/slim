package com.storm.shijuan.data

data class TtsSegment(
    val gender: String, // "N" 旁白, "M" 男声, "F" 女声
    val text: String,
)

/**
 * 小说文本本地规则拆句器（纯离线，按中文引号拆分旁白/对话，并结合上下文人称/称谓判断男女）。
 */
object TtsRoleSplitter {

    private val quoteRegex = Regex("""[“「"]([^”」"\n]+)[”」"]""")
    private val maleHints = listOf(
        "他", "少年", "男子", "男人", "大汉", "老者", "老人", "青年", "公子",
        "师兄", "师弟", "师父", "师尊", "哥哥", "弟弟", "父亲", "爸爸", "爷爷",
        "伯父", "叔叔", "将军", "皇上", "陛下", "王爷", "少爷", "小子", "壮汉",
    )
    private val femaleHints = listOf(
        "她", "少女", "女子", "女人", "姑娘", "女孩", "小姐", "仙子", "美人",
        "师姐", "师妹", "姐姐", "妹妹", "母亲", "妈妈", "奶奶", "阿姨", "姑姑",
        "夫人", "皇后", "公主", "王妃", "丫鬟", "闺蜜", "女帝", "师娘",
    )

    fun splitByRules(paragraphs: List<String>): List<TtsSegment> {
        val out = ArrayList<TtsSegment>()
        var lastDialogueGender = "N"
        for (rawPara in paragraphs) {
            val para = rawPara.trim()
            if (para.isBlank()) continue
            val matches = quoteRegex.findAll(para).toList()
            if (matches.isEmpty()) {
                out.add(TtsSegment("N", para))
                continue
            }
            var cursor = 0
            for (m in matches) {
                if (m.range.first > cursor) {
                    val narr = para.substring(cursor, m.range.first).trim()
                    if (narr.isNotBlank() && narr.any { it.isLetterOrDigit() }) {
                        out.add(TtsSegment("N", narr))
                    }
                }
                val quoteText = m.groupValues[1].trim()
                if (quoteText.isNotBlank()) {
                    val beforeCtx = para.substring(maxOf(0, m.range.first - 16), m.range.first)
                    val afterCtx = para.substring(
                        minOf(para.length, m.range.last + 1),
                        minOf(para.length, m.range.last + 18)
                    )
                    val ctx = beforeCtx + " " + afterCtx
                    val gender = inferGenderFromContext(ctx)
                        ?: if (lastDialogueGender != "N") lastDialogueGender else "N"
                    lastDialogueGender = gender
                    out.add(TtsSegment(gender, quoteText))
                }
                cursor = m.range.last + 1
            }
            if (cursor < para.length) {
                val tail = para.substring(cursor).trim()
                if (tail.isNotBlank() && tail.any { it.isLetterOrDigit() }) {
                    out.add(TtsSegment("N", tail))
                }
            }
        }
        return mergeShortSegments(out)
    }

    private fun inferGenderFromContext(ctx: String): String? {
        val hasMale = maleHints.any { ctx.contains(it) }
        val hasFemale = femaleHints.any { ctx.contains(it) }
        return when {
            hasFemale && !hasMale -> "F"
            hasMale && !hasFemale -> "M"
            else -> null
        }
    }

    private fun mergeShortSegments(input: List<TtsSegment>): List<TtsSegment> {
        if (input.isEmpty()) return emptyList()
        val out = ArrayList<TtsSegment>(input.size)
        for (seg in input) {
            val prev = out.lastOrNull()
            if (prev != null && prev.gender == seg.gender && prev.text.length + seg.text.length <= 160) {
                out[out.lastIndex] = prev.copy(text = "${prev.text}。${seg.text}")
            } else {
                out.add(seg)
            }
        }
        return out
    }
}
