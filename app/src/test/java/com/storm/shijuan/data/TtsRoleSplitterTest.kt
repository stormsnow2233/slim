package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TtsRoleSplitterTest {
    @Test
    fun splitsAlternatingDialoguesAccurately() {
        val paras = listOf(
            "但要是让她知道我慌了，她肯定会拿我开涮的。为了守护住我的尊严，我必须展现出我的从容。",
            "「话、话说回来，你想好之后去哪儿了吗？」",
            "「呃……先去看一看衣服吧」",
            "「原来你什么都没想啊」",
            "「才、才没这回事！？今天要全听我的！」",
            "「好好好……还请手下留情」",
        )
        val segs = TtsRoleSplitter.splitByRules(paras)
        val dialogueGenders = segs.filter { it.gender != "N" }.map { it.gender }
        // 第1句男声 -> 第2句两段女声 -> 第3句男声 -> 第4句两段女声 -> 第5句两段男声
        assertEquals(listOf("M", "F", "F", "M", "F", "F", "M", "M"), dialogueGenders)
    }

    @Test
    fun splitsAlternatingDialoguesAcrossSplitNarrationParagraphs() {
        val paras = listOf(
            "但要是让她知道我慌了，她肯定会拿我开涮的。",
            "为了守护住我的尊严，我必须展现出我的从容。",
            "「话、话说回来，你想好之后去哪儿了吗？」",
            "「呃……先去看一看衣服吧」",
            "「原来你什么都没想啊」",
            "「才、才没这回事！？今天要全听我的！」",
            "「好好好……还请手下留情」",
            "就这样，我们逛起了街。",
        )
        val segs = TtsRoleSplitter.splitByRules(paras)
        assertEquals(
            listOf("N", "N", "M", "F", "F", "M", "F", "F", "M", "M", "N"),
            segs.map { it.gender }
        )
    }
}
