package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuralTtsEngineTest {
    @Test
    fun generatesValidSecMsGecAndEscapedSsml() {
        val gec = NeuralTtsEngine.generateSecMsGec(1765780000123L)
        assertEquals(64, gec.length)
        assertTrue(gec.all { it in '0'..'9' || it in 'A'..'F' })

        val ssml = NeuralTtsEngine.buildSsml(
            text = "“怎么会这样？”林默惊呼道！<测试>&",
            voiceName = "zh-CN-XiaoxiaoNeural",
            rateStr = "+5%",
            pitchStr = "+3Hz",
        )
        assertTrue(ssml.contains("zh-CN-XiaoxiaoNeural"))
        assertTrue(ssml.contains("&lt;测试&gt;&amp;"))
    }

    @Test
    fun selectsDistinctRoleVoicesAndExpressiveProsody() {
        assertEquals("zh-CN-XiaoxiaoNeural", NeuralTtsEngine.pickVoiceForGender("zh-CN-XiaoxiaoNeural", "N"))
        assertEquals("zh-CN-YunxiNeural", NeuralTtsEngine.pickVoiceForGender("zh-CN-XiaoxiaoNeural", "M"))
        assertEquals("zh-CN-XiaomoNeural", NeuralTtsEngine.pickVoiceForGender("zh-CN-XiaoxiaoNeural", "F"))

        val (rateExcl, pitchExcl) = NeuralTtsEngine.computeExpressiveProsody("不可能！", "M", 1.0f)
        assertEquals("+6%", rateExcl)
        assertEquals("+1Hz", pitchExcl)

        val (rateEllipsis, pitchEllipsis) = NeuralTtsEngine.computeExpressiveProsody("算了……", "N", 1.0f)
        assertEquals("-6%", rateEllipsis)
        assertEquals("-1Hz", pitchEllipsis)
    }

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

    @Test
    fun buildSsmlInsertsStammerBreakForDunhaoRepetition() {
        val ssml = NeuralTtsEngine.buildSsml(
            text = "话、话说回来，才、才没这回事！？苹果、香蕉不算。",
            voiceName = "zh-CN-XiaoxiaoNeural",
            rateStr = "+0%",
            pitchStr = "+0Hz",
        )
        assertTrue(ssml.contains("话<break time='220ms'/>话说回来"))
        assertTrue(ssml.contains("才<break time='220ms'/>才没这回事！？"))
        assertTrue(ssml.contains("苹果、香蕉不算。"))
    }
}
