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
        assertEquals("zh-CN-XiaoyiNeural", NeuralTtsEngine.pickVoiceForGender("zh-CN-XiaoxiaoNeural", "F"))

        val (rateExcl, pitchExcl) = NeuralTtsEngine.computeExpressiveProsody("不可能！", "M", 1.0f)
        assertEquals("+7%", rateExcl)
        assertEquals("+3Hz", pitchExcl)

        val (rateEllipsis, pitchEllipsis) = NeuralTtsEngine.computeExpressiveProsody("算了……", "N", 1.0f)
        assertEquals("-8%", rateEllipsis)
        assertEquals("-2Hz", pitchEllipsis)
    }
}
