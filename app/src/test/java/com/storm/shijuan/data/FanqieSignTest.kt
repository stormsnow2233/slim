package com.storm.shijuan.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 移动端网关加密/签名层测试。
 *
 * 期望值由 fanqie_app.py 在同一组固定输入下生成，Kotlin 移植必须逐字节一致。
 */
class FanqieSignTest {

    private fun entropy() = FanqieSign.Entropy(
        envLaunch = 7,
        envPid = 2345,
        nowSecs = 1700000000,
        messageRandom = 287454020,
        random = 1432778632,
        packedRandom = 2578103244,
        gorgonRandom = 305419896,
        heliosRandom = 2596069104,
    )

    @Test
    fun sm3MatchesOfficialVector() {
        assertEquals("66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0", FanqieSign.sm3("abc".toByteArray()).toHex())
        assertEquals("900150983cd24fb0d6963f7d28e17f72", FanqieSign.md5("abc".toByteArray()).toHex())
    }

    @Test
    fun ttEncryptMatchesPython() {
        assertEquals("7463051000003176c9b6d71579d7e82179c9e7cbde787b54d541bad3b15f2e8fed92293fa25a624c46a19fecdb5ba69617ad72908b5022fbf4e0201a79afa68810bcc8b121f0579dacc478c453dec4f95573c5c33a19ae5bb83db444ea8d71df7bd9fbac15e915fb45a90ea75d3b4311324873faf49f", FanqieSign.ttEncrypt("hello-tt".toByteArray()).toHex())
    }

    @Test
    fun gorgonMatchesPython() {
        assertEquals("840415cd4001e73eae6ef71efbeb423782399e9043eca68997bf", FanqieSign.xGorgon("a=1&b=2", "{\"x\":1}".toByteArray(), true, 1700000000, 123456789))
        assertEquals("8404efcd400121b92cbf472aeae0461be37b6a8784f936313dd2", FanqieSign.xGorgon("q=%E5%8D%81%E6%97%A5", ByteArray(0), false, 1700000001, 0x89abcdef.toInt()))
    }

    @Test
    fun heliosMatchesPython() {
        assertEquals("Fc1bB890zkcem5fpfYRs6NjnALHks0Y73YPHyyYizcwo2tfG", FanqieSign.assembleHelios(1700000000, 123456789))
    }

    @Test
    fun f13BranchesMatchPython() {
        val q = "a=1&b=2&ts=1700000000&_rticket=1700000000123".toByteArray()
        val bodyMd5 = FanqieSign.md5("{\"x\":1}".toByteArray())
        val qsm3 = FanqieSign.sm3(q)
        assertEquals("9f607c9967c0dd733ef527e07002f9874699ce4e", FanqieSign.hashF13(qsm3, bodyMd5, le32(1700000000), 1700000000).toHex())
        assertEquals("8cc878e52c86f0261083a6b83b3162f467331277", FanqieSign.hashF13(qsm3, bodyMd5, le32(1700000002), 1700000002).toHex())
    }

    @Test
    fun medusaMatchesPython() {
        assertEquals(
            "A/FTZfcZDJ/XJo9e1tubFVc+Mn2IdwABMDWMu7qRAyCIGAtNd77tPXaKrgN2LuEm18W7btamkH+VzJlHzuKJffEOH9jEsrwmgZ3NlBfOCDdNwqJMpg9P+qGBgHCj8/n7hw42yxp4vEAzzDp5wP0rqvIqisdNuSwQdrbUOzmPr6omMucyukXRiYDPiBKOSRXrfrYaMf2eHremmgX3TM/Liw18m2jnf3duW7syTCWhxo5EzKIa+ZwfO26bx4WdRUAIrCujNaFYM3B+GnZQAt7AyHTD31/stY0TNBForL7rfUJB1dqV3s+aNUYBo1PEttIQ9S3gjvOjCEIMQpm7WCDFbDBtZ8i2BziWR2P9XtRdW6HhG7uSFAep9SPpuIPElg32PnCqTSNHdAdhv2CPJqeBGbFjhYsvr0xagB7BOtR/K3rva3EPnJ32NGDEGJFcxGXeMuPhDnRrbtfoN5DICHrabYHe7kTK8FQLX/nJ5KEhHmnzUfSIIdFeimTJQqOseBk3TqXgDAIfqpopp4z+3W4vPiQ4JNxO8C1gmg5149iGlNoLy35Rut81GWNWeCmOaUcrciAy2FxcrP5RGmOrTbVtpx2t2ve6Q7KmA86FSQkBLQW5Kjl+63gpvSl2wayxnI0tEtZuByil21ec36zpFWXT4IivtPZ/GRYa6o5nAQfHzLbx4je32udky7CdlfWeD+vXzBidbnuINk6q2V+SVFx05vKLdcFHvJpey8KGMxPtnFg46rmhmYrlvjwri9UJa/d+cr/Lno2xaSfhDdmSkFvVoEnPH96Qv8oc6YG1uBE87Qryyuj6SVTKi2jZ2+/nw98hnYAJfnTUETqObnfntaneg5b0U+Prph5EfVLX9s1rYKQ9nnlo7TOMbgo5fnQGh/+M9sF9Y6BI+8xctcAvDvgg6kB1zFWViWK0ao5dVhYSIq/wtpyboubv7jmFuo5trACptQyigbm/C7u0evAktGpFekvNrYmCZg9HR4EwkjPMZvmyz//8z8///Y9mVQ==",
            FanqieSign.assembleMedusa(
                "https://reading.snssdk.com/reading/crypt/registerkey?iid=1&device_id=2",
                "{\"content\":\"abc\",\"keyver\":0}".toByteArray(), true, 1700000000,
                "7000000000000000001", "6.1.7.32", entropy(),
            ),
        )
        assertEquals(
            "AvFTZfYZDJ/WJo9e19ubFVY+Mn2IdwABDRXMu6qRAyUJOBsdFgXBlA+5bxgf9HD0VjsKr6kaIG5rBGXob0h/fAvaP2VJXUycIg7y3mp3oo1wpVWyRpKDD7IubZIhzcgRCQFAb5GEwCYMUEc0XVq1PdjM5uZw93G9XmNjsz5PlrPVpAKHgttdXiIAqWhsfA79eZWFyG3kTXdRZacXWxTGgRt9naqpBZjJWeSlvhNRdiDhLx+D4JSVxCk2VXjAnLPE1YjmYkRCgudx8WaLHHvnUkPw9281iye97xIdAuQb5NbcSXs2oo3u3VNV8u8+DacFQVhtLB5mhAWmtDu4Mj8aMSif93gCc9nhIcuKlBpdWaBhG7uSFAep9SPpuIPElg32PnCqTSNHdAdhv2CPJqeBGbFjhYsvr0xagB7BOtR/K3rva3EPnJ32NGDEGJFcxGXeMuPhDnRrbtfoN5DICHrabYHe7kTK8FQLX/nJ5KEhHmnzUfSIIdFeimTJQqOseBk3TqXgDAIfqpopp4z+3W4vPiQ4JNxO8C1gmg5149iGlNoLy35Rut81GWNWeCmOaUcrciAy2FxcrP5RGmOrTbVtpx2t2ve6Q7KmA86FSQkBLQW5Kjl+63gpvSl2wayxnI0tEtZuByil21ec36zpFWXT4IivtPZ/GRYa6o5nAQfHzLbx4je32udky7CdlfWeD+vXzBidbnuINk6q2V+SVFx05vKLdcFHvJpey8KGMxPtnFg46rmhmYrlvjwri9UJa/d+cr/Lno2xaSfhDdmSkFvVoEnPH96Qv8oc6YG1uBE87Qryyuj6SVTKi2jZ2+/nw98hnYAJfnTUETqObnfntaneg5b0U+Prph5EfVLX9s1rYKQ9nnlo7TOMbgo5fnQGh/+M9sF9Y6BI+8xctcAvDvgg6kB1zFWViWK0ao5dVhYSIq/wtpyboubv7jmFuo5trACptQyigbm/C7u0evAktGpFekvNrYmCZg9HR4EwkjPMZvmIz//8z8///Y9mVQ==",
            FanqieSign.assembleMedusa(
                "https://reading.snssdk.com/reading/reader/full/v?iid=1&device_id=2&book_id=0&item_id=7230042687586435636",
                ByteArray(0), false, 1700000001,
                "7000000000000000001", "6.1.7.32", entropy(),
            ),
        )
    }

    @Test
    fun signRequestMatchesPython() {
        val pairs = listOf(
            "iid" to "111", "device_id" to "222", "aid" to "1967",
            "query" to "十日终焉", "offset" to "0", "count" to "10",
        )
        val get = FanqieSign.signRequest(
            "/reading/bookapi/search/page/v/", pairs, 1700000000123,
            "7000000000000000001", "6.1.7.32", null, entropy(),
        )
        assertEquals("iid=111&device_id=222&aid=1967&query=%E5%8D%81%E6%97%A5%E7%BB%88%E7%84%89&offset=0&count=10&ts=1700000000&_rticket=1700000000125", get.query)
        val eg = mapOf(
            "Accept" to "application/json; charset=utf-8,application/x-protobuf",
            "x-xs-from-web" to "0",
            "x-ss-req-ticket" to "1700000000125",
            "x-tt-request-tag" to "t=0;n=0",
            "sdk-version" to "2",
            "passport-sdk-version" to "50561",
            "x-vc-bdturing-sdk-version" to "3.7.2.cn",
            "x-khronos" to "1700000000",
            "x-ladon" to "ZVPxAA==",
            "x-argus" to "APFTZQ==",
            "x-gorgon" to "84047856400103ab324209c4193557b9bea69da8e14d50e567db",
            "x-helios" to "8N68mu6FjGEz66ZSTTQXf8+ni+EYLzYpWsa8A/YR5kGNwavZ",
            "x-medusa" to "A/FTZfcZDJ/XJo9e1tubFVc+Mn2IdwABjDXMv7qRAZoLGOiqi3C1INjzgg/ygjDN11sOq706P+aydihU9YyRT2Z8YTvZDwzoR23MigZEDZzlHeRF2HNK73qriN7uZ5AtolxCou2iz5nKyATg9j8XtH5VTShPvAoljWE8SxJG6kh2N/4RiqXk0Nc4Pqz9zBgtS3BYA175mLzCkmiyruDuHE9ey03rCRzi+ngrBuzWCKHzO2wEu7tcs2sLfty++6jlVeu9Z5XH42YWbrzaPB10pMMa4Oto6an2ubpzDVaHljkNnMXUv4e5de8JzDS2BsUqseDyuirVuGDCR9ms9EpHENwVULTxG7xw35nZ4JZdWaFhG7uSFAep9SPpuIPElg32PnCqTSNHdAdhv2CPJqeBGbFjhYsvr0xagB7BOtR/K3rva3EPnJ32NGDEGJFcxGXeMuPhDnRrbtfoN5DICHrabYHe7kTK8FQLX/nJ5KEhHmnzUfSIIdFeimTJQqOseBk3TqXgDAIfqpopp4z+3W4vPiQ4JNxO8C1gmg5149iGlNoLy35Rut81GWNWeCmOaUcrciAy2FxcrP5RGmOrTbVtpx2t2ve6Q7KmA86FSQkBLQW5Kjl+63gpvSl2wayxnI0tEtZuByil21ec36zpFWXT4IivtPZ/GRYa6o5nAQfHzLbx4je32udky7CdlfWeD+vXzBidbnuINk6q2V+SVFx05vKLdcFHvJpey8KGMxPtnFg46rmhmYrlvjwri9UJa/d+cr/Lno2xaSfhDdmSkFvVoEnPH96Qv8oc6YG1uBE87Qryyuj6SVTKi2jZ2+/nw98hnYAJfnTUETqObnfntaneg5b0U+Prph5EfVLX9s1rYKQ9nnlo7TOMbgo5fnQGh/+M9sF9Y6BI+8xctcAvDvgg6kB1zFWViWK0ao5dVhYSIq/wtpyboubv7jmFuo5trACptQyigbm/C7u0evAktGpFekvNrYmCZg9HR4EwkjPMZvnoz//8z8///Y9mVQ==",
            "x-tt-dt" to "",
        )
        assertEquals(eg, get.headers)

        val post = FanqieSign.signRequest(
            "/reading/crypt/registerkey", pairs, 1700000000456,
            "7000000000000000001", "6.1.7.32", "{\"content\":\"abc\",\"keyver\":0}".toByteArray(), entropy(),
        )
        assertEquals("iid=111&device_id=222&aid=1967&query=%E5%8D%81%E6%97%A5%E7%BB%88%E7%84%89&offset=0&count=10&ts=1700000000&_rticket=1700000000456", post.query)
        val ep = mapOf(
            "Accept" to "application/json; charset=utf-8,application/x-protobuf",
            "x-xs-from-web" to "0",
            "x-ss-req-ticket" to "1700000000456",
            "x-tt-request-tag" to "t=0;n=0",
            "sdk-version" to "2",
            "passport-sdk-version" to "50561",
            "x-vc-bdturing-sdk-version" to "3.7.2.cn",
            "x-khronos" to "1700000000",
            "x-ladon" to "ZVPxAA==",
            "x-argus" to "APFTZQ==",
            "x-gorgon" to "84047856400111fa791c632a945757b9bea69da8e14d50e56793",
            "x-helios" to "8N68mu6FjGEz66ZSTTQXf8+ni+EYLzYpWsa8A/YR5kGNwavZ",
            "x-medusa" to "A/FTZfcZDJ/XJo9e1tubFVc+Mn2IdwAB1jWMv7qRA5KGGKGjnsdfJjC20OJrEVNIUtdwwDin/BVsaU9Q3EGqxKmAA05cHFMnfFNXKKivNICsV673Z1yG+YSp4oty4GIrInYSIjmIClVnfYtng5FPxLcvJ7NpiMEumt96learS6hSkrbcHNqDp8f2ebDaCVtZod7GTWLGRwVYv/4XCedTC4kgugrsl18AyhlI5g7rno8m3CfFP4XI53UWgdqhAX40h435g055XXAqnFfxnhVSnNC/YWD3kuGcPM/nku5z6V4d+24ur1VvNROqzZ+4ne+8vduVNRZgoUopWAeUoxH4+OtKCnTKEAJGSpcmLOJdWaFhG7uSFAep9SPpuIPElg32PnCqTSNHdAdhv2CPJqeBGbFjhYsvr0xagB7BOtR/K3rva3EPnJ32NGDEGJFcxGXeMuPhDnRrbtfoN5DICHrabYHe7kTK8FQLX/nJ5KEhHmnzUfSIIdFeimTJQqOseBk3TqXgDAIfqpopp4z+3W4vPiQ4JNxO8C1gmg5149iGlNoLy35Rut81GWNWeCmOaUcrciAy2FxcrP5RGmOrTbVtpx2t2ve6Q7KmA86FSQkBLQW5Kjl+63gpvSl2wayxnI0tEtZuByil21ec36zpFWXT4IivtPZ/GRYa6o5nAQfHzLbx4je32udky7CdlfWeD+vXzBidbnuINk6q2V+SVFx05vKLdcFHvJpey8KGMxPtnFg46rmhmYrlvjwri9UJa/d+cr/Lno2xaSfhDdmSkFvVoEnPH96Qv8oc6YG1uBE87Qryyuj6SVTKi2jZ2+/nw98hnYAJfnTUETqObnfntaneg5b0U+Prph5EfVLX9s1rYKQ9nnlo7TOMbgo5fnQGh/+M9sF9Y6BI+8xctcAvDvgg6kB1zFWViWK0ao5dVhYSIq/wtpyboubv7jmFuo5trACptQyigbm/C7u0evAktGpFekvNrYmCZg9HR4EwkjPMZvnZz//8z8///Y9mVQ==",
            "Content-Type" to "application/json; charset=UTF-8",
            "x-ss-stub" to "4FA25D649F5892D5CB537E83077B2073",
            "x-tt-dt" to "",
        )
        assertEquals(ep, post.headers)
    }

    @Test
    fun decryptMatchesPython() {
        val key = "00112233445566778899aabbccddeeff"
        assertEquals(
            "<p>你好，世界</p><p>第二段</p>",
            FanqieMobile.decryptChapter(
                "Dw4NDAsKCQgHBgUEAwIBAOhTT4OOcLj6Zi3Z+qpj/UTaXxvN42AocxerzKSqN1Tmse4jE0tjekOqVPNpNsAcSA==",
                key, 0,
            ),
        )
        assertEquals(
            "<p>你好，世界</p><p>第二段</p>",
            FanqieMobile.decryptChapter(
                "Dw4NDAsKCQgHBgUEAwIBAIa8n5okTcR436PNgzoP9oOm4reVYGWT6lcpadTMlyrsB27pZZ2ccKoO5sczq88fSJ3FE3skPbw8SjFzEqL8vZE=",
                key, 0,
            ),
        )
        val rawKey = FanqieSign.b64Decode("YWJjZGVmMDEyMzQ1Njc4Ocxp+5QvDOJ+qZYE/5evFx/rJIKL/65/dP03VONMkq3g")
        val plain = FanqieSign.cbcDecrypt(
            rawKey.copyOfRange(16, rawKey.size), hexToBytes("ac25c67ddd8f38c1b37a2348828e222e"),
            rawKey.copyOfRange(0, 16), unpad = true,
        )
        assertEquals("11223344556677880000000000000000", plain.toHex())
    }

    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte(),
    )
}
