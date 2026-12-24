package com.storm.shijuan.data

/**
 * 轻小说与动漫别名映射及智能模糊匹配引擎。
 * 解决轻小说不同译名（如 台版《败北女角太多了！》 vs 大陆网络《败犬女主太多了！》）、
 * 繁简体差异、读者简称（如 春物、实教、骨王、路人女主、转生史莱姆、兔女郎学姐）以及
 * 漫画近义词（如《古见同学有社交障碍》 vs 《古见同学有交流障碍症》）检索匹配问题。
 */
object NovelAliasHelper {

    // 核心别名同义词库（全部双向互通）
    private val ALIAS_GROUPS = listOf(
        // 败犬女主 / 败北女角
        listOf("败犬女主角太多了", "败犬女主太多了", "败犬女主", "败犬女主角", "败北女角太多了", "败北女角", "败犬", "负けヒロインが多すぎる"),
        // 古见同学
        listOf("古见同学有社交障碍", "古见同学有交流障碍症", "古见同学有交流障碍", "古见同学", "古见同学交流障碍", "古见同学社交障碍"),
        // 春物 / 大老师
        listOf("春物", "大老师", "果然我的青春恋爱喜剧搞错了", "我的青春恋爱物语果然有问题", "我的青春恋爱喜剧果然有问题"),
        // 路人女主
        listOf("路人女主", "路人女主的养成方法", "不起眼女主角培育法", "路人女主培育法"),
        // 转生史莱姆
        listOf("转生史莱姆", "关于我转生变成史莱姆这档事", "关于我转生后成为史莱姆的那件事", "史莱姆这档事"),
        // 兔女郎学姐
        listOf("兔女郎学姐", "青春猪头少年不会梦到兔女郎学姐", "青春猪头少年不会梦到兔女郎学姊", "青春猪头少年系列", "青春猪头"),
        // 欢迎来到实力至上主义的教室
        listOf("实教", "实力至上主义的教室", "实力至上主义教室", "欢迎来到实力至上主义的教室", "实力至上"),
        // OVERLORD / 骨王
        listOf("骨王", "骨傲天", "不死者之王", "OVERLORD", "overlord"),
        // 盾娘 / 怕痛
        listOf("盾娘", "怕痛的我把防御力点满就对了", "因为太怕痛就全点防御力了", "防振"),
        // 剃须
        listOf("剃须", "捡到女高中生", "剃须。然后捡到女高中生。", "剃须然后捡到女高中生"),
        // 魔禁 / 超炮
        listOf("魔禁", "魔法禁书目录"),
        listOf("超炮", "某科学的超电磁炮"),
        // 魔劣 / 劣等生
        listOf("魔劣", "魔法科高中的劣等生", "劣等生"),
        // 无职转生
        listOf("无职转生", "无职转生~到了异世界就拿出真本事~", "无职转生～到了异世界就拿出真本事～"),
        // 邻家天使
        listOf("邻家天使", "天使大人", "关于邻家的天使大人不知不觉把我惯成了废人这档事", "邻家天使大人"),
        // 间谍过家家
        listOf("间谍过家家", "间谍家家酒", "SPY×FAMILY", "SPYxFAMILY"),
        // 义妹生活
        listOf("义妹生活", "义妹"),
        // 地下城 / 地错
        listOf("地错", "在地下城寻求邂逅是否搞错了什么", "地下城寻求邂逅"),
        // 刀剑神域
        listOf("刀剑神域", "SAO", "sao"),
        // Re:从零开始
        listOf("从零开始的异世界生活", "Re0", "re0", "从零开始"),
    )

    private val NORMALIZE_PUNCT_REGEX = Regex("[\\s·:：;；、\\-—_()（）\\[\\]《》【】！!？?~～,，.。…\"'“”‘’]")
    private val STRIP_SUFFIX_REGEX = Regex("(太多了|这档事|果然有问题|的养成方法|不会梦到|的故事|同人).*$")
    private val CHAPTER_NORM_PUNCT_REGEX = Regex("[\\s\\-_（）()《》【】\\[\\]·]+")
    private val CHAPTER_VOL_PREFIX_REGEX = Regex("^(第[0-9一二三四五六七八九十百]+卷|卷[0-9一二三四五六七八九十百]+)")
    private val CHAPTER_CN_NUM_REGEX = Regex("第\\s*([0-9]+|[零一二三四五六七八九十百千万]+)\\s*[章话回节]")
    private val CHAPTER_LEAD_NUM_REGEX = Regex("^\\s*([0-9]+)\\b")

    private val MORPHEME_REPLACEMENTS = listOf(
        "女主角" to "女主",
        "女主" to "女角",
        "女主角" to "女角",
        "败犬" to "败北",
        "社交障碍" to "交流障碍症",
        "社交障碍" to "交流障碍",
        "家家酒" to "过家家",
        "学姊" to "学姐",
        "学姐" to "学姊",
    )

    // 构建快速查找映射表（必须在正则初始化之后构建）
    private val ALIAS_MAP: Map<String, Set<String>> by lazy {
        buildMap {
            for (group in ALIAS_GROUPS) {
                for (name in group) {
                    val others = group.filter { it != name }.toSet()
                    val norm = normalize(name)
                    put(norm, (get(norm) ?: emptySet()) + others)
                }
            }
        }
    }

    /** 预编译的搜索查询对象：一次扩展别名与字符集，供数千条候选快速打分复用，避免重复计算 */
    class PreparedQuery internal constructor(
        val raw: String,
        val norm: String,
        val aliasNorms: List<String>,
        internal val queryCharSet: Set<Char>,
    ) {
        val isEmpty: Boolean get() = norm.isEmpty()
    }

    /** 标准化清洗：繁转简、去除空格与标点、转小写 */
    fun normalize(s: String): String {
        if (s.isBlank()) return ""
        return ChineseConverter.toSimplified(s)
            .replace(NORMALIZE_PUNCT_REGEX, "")
            .lowercase()
    }

    /** 预编译查询词（一次搜索仅调用一次） */
    fun prepareQuery(rawQuery: String): PreparedQuery {
        val q = rawQuery.trim()
        val norm = normalize(q)
        if (norm.isEmpty()) {
            return PreparedQuery(q, "", emptyList(), emptySet())
        }
        val aliasNorms = expandQueries(q)
            .map { normalize(it) }
            .filter { it.isNotEmpty() && it != norm }
            .distinct()
        val charSet = HashSet<Char>(norm.length * 2)
        for (c in norm) charSet.add(c)
        return PreparedQuery(q, norm, aliasNorms, charSet)
    }

    /**
     * 扩展搜索词列表：包含原词清洗版、别名映射、核心主体词提取。
     * 保证传入 "败犬女主角太多了" 时，返回包含 "败北女角太多了"、"败北女角" 等高命中词。
     */
    fun expandQueries(query: String): List<String> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val simp = ChineseConverter.toSimplified(q)
        val result = LinkedHashSet<String>()
        result.add(q)
        if (simp != q) result.add(simp)

        val norm = normalize(q)
        if (norm.isEmpty()) return result.toList()

        // 1. 查找完全匹配或子串包含的别名
        ALIAS_MAP[norm]?.let { result.addAll(it) }

        for ((key, aliases) in ALIAS_MAP) {
            if (key.isNotEmpty() && (norm.contains(key) || key.contains(norm))) {
                result.addAll(aliases)
            }
        }

        // 2. 词素替换规则（常见通用别名/异构词替换）
        for ((from, to) in MORPHEME_REPLACEMENTS) {
            if (simp.contains(from)) {
                val replaced = simp.replace(from, to)
                result.add(replaced)
                normalize(replaced).let { ALIAS_MAP[it]?.let { a -> result.addAll(a) } }
            }
        }

        // 3. 提取主体前缀（去除末尾冗余词如 "太多了"、"这档事" 等）
        val stripped = simp.replace(STRIP_SUFFIX_REGEX, "").trim()
        if (stripped.length >= 2 && stripped != simp) {
            result.add(stripped)
            normalize(stripped).let { ALIAS_MAP[it]?.let { a -> result.addAll(a) } }
        }

        return result.filter { it.isNotBlank() }.toList()
    }

    /**
     * 计算输入搜索词与目标条目（书名/作者）的匹配得分。
     * 得分范围：0.0 ~ 3.0。
     * >= 1.0 为强匹配（完全包含或别名精确命中），0.5 ~ 0.99 为高置信度模糊匹配，< 0.5 为不匹配。
     */
    fun matchScore(targetTitle: String, targetAuthor: String, rawQuery: String): Double {
        val prepared = prepareQuery(rawQuery)
        if (prepared.isEmpty) return 0.0
        return matchScore(targetTitle, targetAuthor, prepared)
    }

    /** 使用预编译 [PreparedQuery] 快速打分（单作者版本） */
    fun matchScore(targetTitle: String, targetAuthor: String, prepared: PreparedQuery): Double {
        if (prepared.isEmpty) return 0.0
        return matchScoreNormalized(normalize(targetTitle), normalize(targetAuthor), prepared)
    }

    /** 使用预编译 [PreparedQuery] 对多作者聚合条目打分（取所有作者最高分，避免被「佚名」拖低排名） */
    fun matchScore(targetTitle: String, targetAuthors: Collection<String>, prepared: PreparedQuery): Double {
        if (prepared.isEmpty) return 0.0
        val nTitle = normalize(targetTitle)
        if (targetAuthors.isEmpty()) {
            return matchScoreNormalized(nTitle, "", prepared)
        }
        var best = matchScoreNormalized(nTitle, "", prepared)
        if (best >= 2.0) return best
        val nQuery = prepared.norm
        for (author in targetAuthors) {
            if (author.isBlank() || author == "佚名") continue
            val nAuthor = normalize(author)
            if (nAuthor.isEmpty()) continue
            val authorScore = when {
                nAuthor == nQuery -> 2.1
                nAuthor.contains(nQuery) -> 1.9
                nQuery.length >= 2 && nQuery.contains(nAuthor) && nAuthor.length >= 2 -> 1.6
                else -> 0.0
            }
            if (authorScore > best) best = authorScore
        }
        return best
    }

    /** 直接基于已规范化的书名与作者打分（本地索引 4,300+ 条目扫描专用，近零分配） */
    fun matchScoreNormalized(nTitle: String, nAuthor: String, prepared: PreparedQuery): Double {
        val nQuery = prepared.norm
        if (nQuery.isEmpty()) return 0.0

        // 1. 绝对精确包含（原词直接命中）
        if (nTitle.isNotEmpty()) {
            if (nTitle == nQuery) return 3.0
            if (nTitle.contains(nQuery)) return 2.0 + (nQuery.length.toDouble() / nTitle.length)
            if (nQuery.contains(nTitle)) return 1.8 + (nTitle.length.toDouble() / nQuery.length)
        }

        // 2. 作者命中
        if (nAuthor.isNotEmpty() && (nAuthor == nQuery || nAuthor.contains(nQuery))) {
            return if (nAuthor == nQuery) 2.1 else 1.9
        }

        if (nTitle.isEmpty()) return 0.0

        // 3. 扩展别名库匹配
        for (cq in prepared.aliasNorms) {
            if (nTitle == cq) return 2.8
            if (nTitle.contains(cq)) return 2.0 + (cq.length.toDouble() / nTitle.length)
            if (cq.contains(nTitle)) return 1.7 + (nTitle.length.toDouble() / cq.length)
        }

        // 4. 快速字符交集剪枝：绝大多数不相关书名在 O(m) 内直接淘汰，不触发 LCS DP
        val minNeededForCoverage = maxOf(3, (nQuery.length + 1) / 2)
        val minNeededForRatio = ((3 * (nTitle.length + nQuery.length) + 9) / 10) // ceil(0.3 * (m + n))
        val minNeeded = minOf(minNeededForCoverage, minNeededForRatio)
        var upperBoundHits = 0
        val qChars = prepared.queryCharSet
        for (c in nTitle) {
            if (c in qChars) {
                upperBoundHits++
                if (upperBoundHits >= minNeeded) break
            }
        }
        if (upperBoundHits < minNeeded) return 0.0

        // 5. 滚动一维数组计算最长公共子序列 (LCS)
        val lcs = longestCommonSubsequence(nTitle, nQuery)
        val lcsRatio = (2.0 * lcs) / (nTitle.length + nQuery.length)
        val queryCoverage = lcs.toDouble() / nQuery.length
        if (lcs >= 3 && queryCoverage >= 0.5) {
            return 0.8 + (queryCoverage * 0.5) + (lcsRatio * 0.2)
        }
        return if (lcsRatio >= 0.6) lcsRatio else 0.0
    }

    /** 滚动一维数组动态规划计算最长公共子序列长度（空间 O(min(m, n))） */
    private fun longestCommonSubsequence(text1: String, text2: String): Int {
        val m = text1.length
        val n = text2.length
        if (m == 0 || n == 0) return 0
        val longStr = if (m >= n) text1 else text2
        val shortStr = if (m >= n) text2 else text1
        val shortLen = shortStr.length
        var prev = IntArray(shortLen + 1)
        var curr = IntArray(shortLen + 1)
        for (i in 0 until longStr.length) {
            val ch = longStr[i]
            for (j in 1..shortLen) {
                curr[j] = if (ch == shortStr[j - 1]) {
                    prev[j - 1] + 1
                } else {
                    maxOf(prev[j], curr[j - 1])
                }
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[shortLen]
    }

    /** 智能章节匹配：用于自动换源时精准定位新源中对应的章节 */
    fun matchChapterIndex(targetName: String, fallbackIndex: Int, chapters: List<Chapter>): Int {
        if (chapters.isEmpty()) return 0
        // 1. 完全相同
        val exact = chapters.indexOfFirst { it.name == targetName }
        if (exact >= 0) return exact

        // 2. 规范化后相同（去除空格、标点、括号、卷号）
        fun norm(s: String): String = s.replace(CHAPTER_NORM_PUNCT_REGEX, "")
            .replace(CHAPTER_VOL_PREFIX_REGEX, "")
            .lowercase()

        val normTarget = norm(targetName)
        val normMatch = chapters.indexOfFirst { norm(it.name) == normTarget }
        if (normMatch >= 0) return normMatch

        // 3. 包含关系（如果标题较长）
        if (normTarget.length >= 4) {
            val containMatch = chapters.indexOfFirst {
                val n = norm(it.name)
                n.contains(normTarget) || normTarget.contains(n)
            }
            if (containMatch >= 0) return containMatch
        }

        // 4. 章节数字序号匹配（第 X 章 / 第 X 话 / X ）
        fun extractNum(s: String): Int? {
            val m = CHAPTER_CN_NUM_REGEX.find(s)
            if (m != null) {
                val raw = m.groupValues[1]
                raw.toIntOrNull()?.let { return it }
                return chineseToInt(raw)
            }
            val m2 = CHAPTER_LEAD_NUM_REGEX.find(s)
            return m2?.groupValues?.get(1)?.toIntOrNull()
        }

        val targetNum = extractNum(targetName)
        if (targetNum != null && targetNum > 0) {
            val numMatch = chapters.indexOfFirst { extractNum(it.name) == targetNum }
            if (numMatch >= 0) return numMatch
        }

        // 5. 兜底：序号安全对齐
        return fallbackIndex.coerceIn(0, chapters.size - 1)
    }

    private fun chineseToInt(s: String): Int? {
        val digits = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        if (s.length == 1) return digits[s[0]]
        if (s == "十") return 10
        if (s.startsWith("十") && s.length == 2) return 10 + (digits[s[1]] ?: 0)
        if (s.endsWith("十") && s.length == 2) return (digits[s[0]] ?: 1) * 10
        if (s.length == 3 && s[1] == '十') return (digits[s[0]] ?: 1) * 10 + (digits[s[2]] ?: 0)
        return null
    }
}
