package com.storm.shijuan.data

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 番茄小说移动端网关签名层（从 fanqie_app.py / 原 sign.py 逐字节移植）。
 *
 * 纯 JVM 实现，不依赖 Android API：
 *   · SM3 国密摘要
 *   · x-gorgon / x-helios / x-medusa（自定义 AES + protobuf）
 *   · f13 分支哈希（branch 0 / 2）
 *   · signRequest：按参数顺序拼 query，0~31 次分支搜索后生成全套签名头
 */

internal fun hexToBytes(s: String): ByteArray {
    val out = ByteArray(s.length / 2)
    for (i in out.indices) {
        out[i] = ((hexVal(s[i * 2]) shl 4) or hexVal(s[i * 2 + 1])).toByte()
    }
    return out
}

private fun hexVal(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> 0
}

internal fun ByteArray.toHex(): String {
    val hex = "0123456789abcdef"
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        sb.append(hex[v ushr 4]).append(hex[v and 15])
    }
    return sb.toString()
}

internal fun ByteArray.toHexUpper(): String = toHex().uppercase()

internal object FanqieSign {

    const val GORGON_SDK_VERSION = 67503104
    const val APP_ID = "1967"
    const val CHANNEL_ID = "1588093228"

    private val MEDUSA_SIGN_KEY = hexToBytes(
        "8ebdfa3806ecc5cee79423e6029ed82540bc2218bb7eaef71cb691f7aa8aa2f5"
    )
    private val MEDUSA_AES_KEY = hexToBytes("f1593376766ea98d34f31b057a9d5be4")
    private val MEDUSA_AES_IV = hexToBytes("1fe109a4125283f418de9e051a969e12")

    private const val MEDUSA_SBOX_B64 =
        "+n0Ia5xZs0sEXznQOEqRmQBnpiCf9U2Ccybu3xhmgzOAAxn72f6uqqmwUsYL83klTni0NqxdGieeiNu9PGPsSRXBMB/cuFbUbM3KCUPINaPvHvSW0vwOcnuUhNHqRVpiAj/TEoE0K91+5ijypUYTATsh9mE3KSoN7Yyvv51cuyR2D3XkU4nhmI2xmmVwT1RMWKtub4sjxAcRDLrPoKSO2AU9FLLadMPX577Wf95IFj6FkKFVt3dCIsmGUC4X+WQxLJvxbRxEaOPpqJOXyzJX6+Vxaq3AzMfF/WAdoi1Hp+JRaV56zgpBtpWP97mH4DoGEIq1+FvV8LyS/3wvwugbQOwb2r26mJEMsiuDQTRn+wrYdrVGBVlhI3WQhyrjUBVMrLF5667llUcEaPCGPVGLD8qO5LlO8hKCvA7V9+8oJc9bXelqVQLhM76T5/WtnT45JKji+hdX0HoNCDDWuKON/QeaxB5uImSX0h2wv0VmP2zd2yeApxHcpsVS+MC2yFwAc2B7oBkTqsk1SEvTpM2fmfMQREBUfin0Bh+iq6EvPPavhWI2IX9e3yAas7Tm/3KEj2UmlFp36kN4x0rMLBRrxuh0U/zUHM4xcAMYjJY4MonxOl/X+alpt2M3WMI7w3HLnpIBigtNiJu7T21v4P6lSd5WFgntnMEt7oF92XzRLkJbTcGmXepE/UVOG6E/0YnhfS+q26utWcuxzpooyeD2cDlK1/8w9d28VzsRjbLuALbmGlp8+d7EzS6Au7lMpZ+ECMZvQmzwJ+eLOpxR+2chdUExp8ogQyq3v9l68rX4jCwjg0+PYKAEEzcU4wHFY2ZcdIHfWL1okD3SszT0GZMyKdZJrg1L2AeerB4tC0C4crp2EHGo5FYdSP7lwkeR2ocmnR+Ia8CYviUJlzOjhRZef9xuVOn3qcjow3fQgivsAmKKkg4+sA8F8/GWeDiGNhg8JM8KtFPMYWWkx5TVFX5t73kiNRJqjlIGVXtGZFCV4gzt0xcDopuZ6xz8r9Rzafpf9ywev8jh8592gHFIqpStZPuJxmDDMrNN0uBE3V+oscdoIzTJbRJ/t+sVvqnReJOgDJKk10fjisJwqyZBmnmn2BSFj8BvVtCMEbkuPOKdzw7eA11GPs04Qw8zWtkaZWwiO/wwpojqN6K0jY5RnNZA7vn4hPSul+nKCkVnVwQvg1zVxcSCtqORmB9KrJaBbssbCQivGJVJfVTt+hYxOtq4ZvWl8f4QAQZ0zGPffCgl9s6yT4vlvIdpu4YhBwA25wtQWZsc6GJYGWHyvSdeuh3mmUI9DSq13Fsp8C1MU3tqc04/df9LoTUXVXI5INOw/e8C7Hd+5CvbkMEFnnrUUmskEw=="

    private val MEDUSA_SBOX = b64Decode(MEDUSA_SBOX_B64)

    private const val BRANCH2_ORDERS_HEX =
        "0f0704000908030a060b050d0e010c020f05080c0009020103070e060b0a0d04060500070c000a04080f010b0d09020e060b02050403080101070a000d0c090e0d070e0f0b0208030c0509010004060a0d0902060f0b0a040807000c0503010e0c090f07060f030e020d0405010b0a000c050a090e0802040407030f01060b000b0f0408020a0700090d06010e03050c0b060a0508020c03070f0e090d0001040906080f050800040a0b030d01020c0e090d0c0604070a03030f00080105020e01000d0f090a0b0e0402080703060c0501080a0c0f0905060b000304020e070d04080f000c0f0e0d0a01060207090503040205080d0b0a0606000e0f070c09030a08040f000b01060d0c0709030e05020a070b050f00020e0108030d0c0609040d070f08050f06040b0a0e0c090002030d0c020704010b0e0e08060f09050003"

    private val BRANCH2_ORDERS = hexToBytes(BRANCH2_ORDERS_HEX)

    private val BRANCH2_SV = intArrayOf(
        0xa7aefe20.toInt(), 0x7149f1d6, 0x47e4ca07, 0xe9b58f67.toInt(), 0x93b924de.toInt(), 0xc614d0f5.toInt(), 0x38afe0ef, 0xb2bbad73.toInt(),
        0xe24444c3.toInt(), 0x9d3aec9b.toInt(), 0xdf7b37e4.toInt(), 0xd8b16d40.toInt(), 0xf8ac31b8.toInt(), 0x76b9a90b, 0x31d833ee, 0x953fce64.toInt(),
        0x353595a4, 0x4609c13b, 0x36925008, 0x8c6d0925.toInt(), 0x5df5c177, 0x1cfbf52b, 0x8a4fa7f0.toInt(), 0x114ca35e,
        0x8193f984.toInt(), 0x7a7a8733, 0x316ab4d5, 0x3c20cfc9, 0xa6d84453.toInt(), 0x3a18500c, 0x798ec47a, 0x97a76b28.toInt(),
        0x66c4ff96, 0x51716443, 0x0dd2fc3b, 0xb5696da7.toInt(), 0xbbeb3ac5.toInt(), 0x5c53d204, 0xd32608ce.toInt(), 0x7279b9ec,
        0xf4188ecf.toInt(), 0xf7d793db.toInt(), 0x332cc491, 0xab76ae15.toInt(), 0x9bebe727.toInt(), 0x18a01384, 0x5be9f8a7, 0x5f90a754,
        0x39b663c0, 0x36673c83, 0x7c92f514, 0x9d7d94d7.toInt(), 0xe2e8d9aa.toInt(), 0x5f7e9ea9, 0x7abd4551, 0x569e05da,
        0x40a25632, 0x3df5a9a5, 0xbab37d80.toInt(), 0x454286dc, 0x3f5d4e78, 0x03d7b75d, 0xb1fe4af7.toInt(), 0xa5ab26a3.toInt(),
    )

    private val BRANCH0_IV = intArrayOf(
        0xc4a78580.toInt(), 0xb3c0fd39.toInt(), 0xc58c5686.toInt(), 0xc9aa3ba7.toInt(), 0xf5a7adf2.toInt(), 0x963c2ed1.toInt(),
    )
    private val BRANCH0_TT = intArrayOf(
        0xebb64faf.toInt(), 0x07aadcc2, 0xcf3187bf.toInt(), 0xe01138ff.toInt(), 0x6d0bfcff, 0x5a30a3be, 0xb41ad638.toInt(), 0x34180eb8,
        0xf233eb6f.toInt(), 0xb1a584cc.toInt(), 0xccc30dc7.toInt(), 0x47d1db51, 0xd55653de.toInt(), 0x70a84fa1, 0x57473c12, 0xf76f0288.toInt(),
        0x2c077f0a, 0xda0dcad0.toInt(), 0xfbb86f6c.toInt(), 0xfdc4cf00.toInt(), 0x688a020d, 0xe676c6a6.toInt(), 0x8cd6338b.toInt(), 0x1a3c8d0e,
        0xcce8b06b.toInt(), 0x6ad0ed0b, 0xa0522717.toInt(), 0xdc71ac83.toInt(), 0x2285db71, 0xd5b4dda6.toInt(), 0x736f8650, 0x6560306c,
        0x617ce2a6, 0xe423417e.toInt(), 0x0a40e143, 0x544e4032, 0x88dffb2a.toInt(), 0x716c1ae0, 0x4c467a88, 0x05b23bb3,
        0xe1d0b866.toInt(), 0xbaa3dcb8.toInt(), 0xae3374d3.toInt(), 0xc3381a50.toInt(), 0x1702f75b, 0xfe6da368.toInt(), 0xf0b4cf48.toInt(), 0x4e0ffbb8,
        0x72aad10d, 0x26c53a3d, 0xf2bce0f6.toInt(), 0xb4557581.toInt(), 0x4a257fdd, 0x8c3182a2.toInt(), 0xab0b3b86.toInt(), 0x3d5dfb14,
        0x4f103634, 0xd37b52d7.toInt(), 0x444eff16, 0xeb0a33d1.toInt(), 0x6ca86f6e, 0x00284ba7, 0x08387cfa, 0x5fb37586,
    )
    private val BRANCH0_INIT = intArrayOf(
        0x7aba4fc8, 0x67166507, 0x6403fa00, 0x340f512f,
        984304912, 3005047866.toInt(), 2874125293.toInt(), 2152413264.toInt(),
    )
    private val BRANCH0_ROUNDS = arrayOf(
        intArrayOf(101, 5, 7, 6, 3, 2, 1, 0, 5, 4, 3),
        intArrayOf(96, 0, 6, 7, 5, 3, 2, 1, 5, 4, 4),
        intArrayOf(96, 7, 6, 2, 1, 4, 0, 5, 4, 3, 5),
        intArrayOf(99, 3, 6, 2, 4, 5, 1, 0, 0, 7, 6),
        intArrayOf(96, 0, 5, 6, 7, 3, 1, 2, 5, 4, 4),
        intArrayOf(100, 2, 0, 3, 5, 4, 6, 7, 2, 1, 5),
    )

    // ------------------------------------------------------------------
    //  基础工具
    // ------------------------------------------------------------------

    private fun Byte.u8(): Int = this.toInt() and 0xFF


    private fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte(),
    )

    private fun be32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte(),
    )

    private fun le64(v: Long): ByteArray = ByteArray(8) { i -> ((v ushr (8 * i)) and 0xFF).toByte() }

    private fun putLe32(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun be32At(data: ByteArray, off: Int): Int =
        ((data[off].u8() shl 24) or (data[off + 1].u8() shl 16) or
            (data[off + 2].u8() shl 8) or data[off + 3].u8())

    private fun le32At(data: ByteArray, off: Int): Int =
        (data[off].u8() or (data[off + 1].u8() shl 8) or
            (data[off + 2].u8() shl 16) or (data[off + 3].u8() shl 24))

    private fun le64At(data: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = v or (data[off + i].u8().toLong() shl (8 * i))
        return v
    }

    private fun putBe32(buf: ByteArray, off: Int, v: Int) {
        buf[off] = ((v ushr 24) and 0xFF).toByte()
        buf[off + 1] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 3] = (v and 0xFF).toByte()
    }

    private fun rol32(v: Int, n: Int): Int = Integer.rotateLeft(v, n)
    private fun ror32(v: Int, n: Int): Int = Integer.rotateRight(v, n)
    private fun ror64(v: Long, n: Int): Long = java.lang.Long.rotateRight(v, n)

    private fun bitReverse(v: Int): Int {
        var r = 0
        for (i in 0 until 8) r = ((r shl 1) or ((v ushr i) and 1)) and 0xFF
        return r
    }

    fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

    // ------------------------------------------------------------------
    //  Base64（纯 Kotlin 实现，JVM 单测与 Android 均可运行）
    // ------------------------------------------------------------------

    private const val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun b64Encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].u8()
            val b1 = if (i + 1 < data.size) data[i + 1].u8() else 0
            val b2 = if (i + 2 < data.size) data[i + 2].u8() else 0
            val n = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(B64_CHARS[(n ushr 18) and 63])
            sb.append(B64_CHARS[(n ushr 12) and 63])
            sb.append(if (i + 1 < data.size) B64_CHARS[(n ushr 6) and 63] else '=')
            sb.append(if (i + 2 < data.size) B64_CHARS[n and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun b64Decode(s: String): ByteArray {
        val out = ByteArray(s.length * 3 / 4 + 3)
        var pos = 0
        var buffer = 0
        var bits = 0
        for (i in 0 until s.length) {
            val c = s[i]
            if (c.code <= 32) continue
            if (c == '=') break
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> continue
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[pos++] = ((buffer ushr bits) and 0xFF).toByte()
            }
        }
        return if (pos == out.size) out else out.copyOf(pos)
    }

    // ------------------------------------------------------------------
    //  SM3
    // ------------------------------------------------------------------

    private val SM3_TJ_ROT = IntArray(64) { j ->
        rol32(if (j < 16) 0x79CC4519 else 0x7A879D8A, j)
    }

    private fun sm3P0(x: Int): Int = x xor rol32(x, 9) xor rol32(x, 17)
    private fun sm3P1(x: Int): Int = x xor rol32(x, 15) xor rol32(x, 23)

    fun sm3(msg: ByteArray): ByteArray {
        val h = intArrayOf(
            0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600.toInt(),
            0xA96F30BC.toInt(), 0x163138AA, 0xE38DEE4D.toInt(), 0xB0FB0E4E.toInt(),
        )
        val bitLen = msg.size.toLong() * 8
        val padLen = ((56 - (msg.size + 1) % 64) + 64) % 64
        val data = ByteArray(msg.size + 1 + padLen + 8)
        System.arraycopy(msg, 0, data, 0, msg.size)
        data[msg.size] = 0x80.toByte()
        for (i in 0 until 8) data[data.size - 8 + i] = ((bitLen ushr (56 - 8 * i)) and 0xFF).toByte()

        val w = IntArray(68)
        val wp = IntArray(64)
        var off = 0
        while (off < data.size) {
            for (i in 0 until 16) w[i] = be32At(data, off + i * 4)
            for (j in 16 until 68) {
                val x = w[j - 16] xor w[j - 9] xor rol32(w[j - 3], 15)
                w[j] = sm3P1(x) xor rol32(w[j - 13], 7) xor w[j - 6]
            }
            for (j in 0 until 64) wp[j] = w[j] xor w[j + 4]

            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
            var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (j in 0 until 64) {
                val a12 = rol32(a, 12)
                val ss1 = rol32(a12 + e + SM3_TJ_ROT[j], 7)
                val ss2 = ss1 xor a12
                val ff = if (j < 16) a xor b xor c else (a and b) or (a and c) or (b and c)
                val gg = if (j < 16) e xor f xor g else (e and f) or (e.inv() and g)
                val tt1 = ff + d + ss2 + wp[j]
                val tt2 = gg + hh + ss1 + w[j]
                d = c
                c = rol32(b, 9)
                b = a
                a = tt1
                hh = g
                g = rol32(f, 19)
                f = e
                e = sm3P0(tt2)
            }
            h[0] = h[0] xor a; h[1] = h[1] xor b; h[2] = h[2] xor c; h[3] = h[3] xor d
            h[4] = h[4] xor e; h[5] = h[5] xor f; h[6] = h[6] xor g; h[7] = h[7] xor hh
            off += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) putBe32(out, i * 4, h[i])
        return out
    }

    // ------------------------------------------------------------------
    //  PKCS7 + AES-CBC（javax.crypto，Android / JVM 通用）
    // ------------------------------------------------------------------

    fun pkcs7Pad(data: ByteArray, block: Int = 16): ByteArray {
        val n = block - (data.size % block)
        return data + ByteArray(n) { n.toByte() }
    }

    fun pkcs7Unpad(data: ByteArray, block: Int = 16): ByteArray {
        if (data.isEmpty()) return data
        val n = data[data.size - 1].u8()
        if (n in 1..block && data.size >= n) {
            var ok = true
            for (i in data.size - n until data.size) {
                if (data[i].u8() != n) { ok = false; break }
            }
            if (ok) return data.copyOfRange(0, data.size - n)
        }
        return data
    }

    fun cbcEncrypt(plain: ByteArray, key: ByteArray, iv: ByteArray, pad: Boolean = true): ByteArray {
        val input = if (pad) pkcs7Pad(plain) else plain
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(input)
    }

    fun cbcDecrypt(ct: ByteArray, key: ByteArray, iv: ByteArray, unpad: Boolean = true): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val out = cipher.doFinal(ct)
        return if (unpad) pkcs7Unpad(out) else out
    }

    // ------------------------------------------------------------------
    //  tt_encrypt（设备注册包体）
    // ------------------------------------------------------------------

    private val TT_CONST = hexToBytes(
        "4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524" +
            "f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58"
    )
    private val TT_PREFIX = hexToBytes(
        "3176c9b6d71579d7e82179c9e7cbde787b54d541bad3b15f2e8fed92293fa25a"
    )
    private val TT_MAGIC = byteArrayOf(0x74, 0x63, 0x05, 0x10, 0x00, 0x00)

    private val TT_KEY_IV: ByteArray by lazy {
        val prefixHash = sha512(TT_PREFIX)
        sha512(prefixHash + TT_CONST)
    }
    private val TT_KEY: ByteArray by lazy { TT_KEY_IV.copyOfRange(0, 16) }
    private val TT_IV: ByteArray by lazy { TT_KEY_IV.copyOfRange(16, 32) }

    fun ttEncrypt(data: ByteArray): ByteArray {
        val plain = sha512(data) + data
        return TT_MAGIC + TT_PREFIX + cbcEncrypt(plain, TT_KEY, TT_IV, pad = true)
    }

    // ------------------------------------------------------------------
    //  URL 编码（与 Python encode_component 一致）
    // ------------------------------------------------------------------

    private const val UNRESERVED = "-_.!~*'()"
    private const val HEX_DIGITS = "0123456789ABCDEF"

    fun encodeComponent(value: String): String {
        val raw = value.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(raw.size * 3)
        for (b in raw) {
            val c = b.u8()
            val ch = c.toChar()
            if (c in 0x41..0x5A || c in 0x61..0x7A || c in 0x30..0x39 || UNRESERVED.indexOf(ch) >= 0) {
                sb.append(ch)
            } else {
                sb.append('%').append(HEX_DIGITS[c ushr 4]).append(HEX_DIGITS[c and 15])
            }
        }
        return sb.toString()
    }

    fun encodeQuery(pairs: List<Pair<String, String>>): String =
        pairs.joinToString("&") { encodeComponent(it.first) + "=" + encodeComponent(it.second) }

    // ------------------------------------------------------------------
    //  熵
    // ------------------------------------------------------------------

    data class Entropy(
        var envLaunch: Long = 0,
        var envPid: Long = 0,
        var nowSecs: Long = 0,
        var messageRandom: Long = 0,
        var random: Long = 0,
        var packedRandom: Long = 0,
        var gorgonRandom: Long = 0,
        var heliosRandom: Long = 0,
    )

    private val rng = SecureRandom()

    fun drawEntropy(nowMillis: Long): Entropy {
        val buf = ByteArray(16)
        rng.nextBytes(buf)
        var n = 0L
        for (i in 0 until 8) n = n or (buf[i].u8().toLong() shl (8 * i))
        val pid = ((buf[8].u8()) or (buf[9].u8() shl 8)) % 2000
        return Entropy(
            envLaunch = 100L + (n % 21L),
            envPid = 10001L + pid,
            nowSecs = nowMillis / 1000L,
            messageRandom = le32At(buf, 0).toLong() and 0xFFFFFFFFL,
            random = le32At(buf, 4).toLong() and 0xFFFFFFFFL,
            packedRandom = le32At(buf, 8).toLong() and 0xFFFFFFFFL,
            gorgonRandom = ((buf[12].u8()) or (buf[13].u8() shl 8)).toLong(),
            heliosRandom = le32At(buf, 12).toLong() and 0xFFFFFFFFL,
        )
    }

    // ------------------------------------------------------------------
    //  x-gorgon
    // ------------------------------------------------------------------

    private fun rc4Gorgon(data: ByteArray, key: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + key[i % key.size].u8()) and 255
            s[i] = s[j]
        }
        val out = ByteArray(data.size)
        var i = 0
        var jj = 0
        for (n in data.indices) {
            i += 1
            val x = s[i and 255]
            jj = (jj + x) and 255
            val y = s[jj and 255]
            s[i and 255] = y
            out[n] = (data[n].u8() xor s[(y + y) and 255]).toByte()
        }
        return out
    }

    fun xGorgon(
        query: String,
        body: ByteArray?,
        hasBody: Boolean,
        khronos: Int,
        rand: Int,
        precomputedBodyMd5: ByteArray? = null,
    ): String {
        val queryMd5 = md5(query.toByteArray(Charsets.UTF_8))
        val bodyMd5 = precomputedBodyMd5 ?: if (hasBody && body != null) md5(body) else ByteArray(16)
        val payload = ByteArray(20)
        System.arraycopy(queryMd5, 0, payload, 0, 4)
        System.arraycopy(bodyMd5, 0, payload, 4, 4)
        putLe32(payload, 12, GORGON_SDK_VERSION)
        putBe32(payload, 16, khronos)
        val r = rand
        val key = byteArrayOf(
            0x4A, 0x40, 0x16, ((r ushr 8) and 255).toByte(),
            0x47, 0x6C, 0x01, (r and 255).toByte(),
        )
        val out = rc4Gorgon(payload, key)
        val n = out.size
        // 注意：原实现是原地改写 out —— 最后一位引用的是已改写的 out[0]
        for (i in 0 until n) {
            val value = out[i].u8()
            val swapped = ((value ushr 4) or (value shl 4)) and 0xFF
            val nxt = if (i + 1 < n) out[i + 1].u8() else out[0].u8()
            out[i] = ((bitReverse(nxt xor swapped) xor 20).inv() and 0xFF).toByte()
        }
        val head = byteArrayOf(
            0x84.toByte(), 0x04, (r and 255).toByte(), ((r ushr 8) and 255).toByte(), 0x40, 0x01,
        )
        return (head + out).toHex()
    }

    // ------------------------------------------------------------------
    //  x-helios
    // ------------------------------------------------------------------

    private fun diffuseHelios(words: LongArray): LongArray {
        val table = LongArray(35)
        table[0] = words[0]
        var b0 = words[0]
        var b8 = words[1]
        val queue = LongArray(36)
        queue[0] = words[2]
        queue[1] = words[3]
        var head = 0
        var tail = 2
        for (i in 0 until 34) {
            var x8 = (ror64(b8, 8) + b0) xor i.toLong()
            queue[tail++] = x8
            x8 = x8 xor ror64(b0, 61)
            table[i + 1] = x8
            b0 = x8
            b8 = queue[head++]
        }
        return table
    }

    private fun heliosPad(khronos: Int): ByteArray {
        val text = "${khronos.toUInt()}-$CHANNEL_ID-$APP_ID".toByteArray(Charsets.UTF_8)
        val fill = 16 - (text.size % 16)
        val size = ((text.size + 1 + 15) / 16) * 16
        val out = ByteArray(size) { fill.toByte() }
        System.arraycopy(text, 0, out, 0, text.size)
        return out
    }

    fun assembleHelios(khronos: Int, rand: Int): String {
        val r = rand
        val seed = le32(r) + APP_ID.toByteArray(Charsets.UTF_8)
        val digest = md5(seed)
        val asciiHex = digest.toHex().toByteArray(Charsets.US_ASCII)
        val words = LongArray(4) { i -> le64At(asciiHex, i * 8) }
        val table = diffuseHelios(words)
        val padded = heliosPad(khronos)
        val out = java.io.ByteArrayOutputStream()
        out.write(le32(r))
        var off = 0
        while (off < padded.size) {
            var a = le64At(padded, off)
            var b = le64At(padded, off + 8)
            for (t in 0 until 34) {
                b = table[t] xor (a + ror64(b, 8))
                a = b xor ror64(a, 61)
            }
            out.write(le64(a))
            out.write(le64(b))
            off += 16
        }
        return b64Encode(out.toByteArray())
    }

    // ------------------------------------------------------------------
    //  protobuf 编码
    // ------------------------------------------------------------------

    private fun varint(value: Long): ByteArray {
        var v = value
        val out = java.io.ByteArrayOutputStream()
        while ((v and -128L) != 0L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7FL).toInt())
        return out.toByteArray()
    }

    private fun protoKey(tag: Int, wire: Int): ByteArray = varint(((tag shl 3) or wire).toLong())

    private fun protoBytes(tag: Int, body: ByteArray?): ByteArray {
        if (body == null || body.isEmpty()) return ByteArray(0)
        return protoKey(tag, 2) + varint(body.size.toLong()) + body
    }

    private fun protoString(tag: Int, s: String): ByteArray = protoBytes(tag, s.toByteArray(Charsets.UTF_8))

    private fun zigzag(value: Long): Long = (value shl 1) xor (if (value < 0) -1L else 0L)

    private fun protoSint(tag: Int, value: Long): ByteArray = protoKey(tag, 0) + varint(zigzag(value))

    private fun protoFloat(tag: Int, value: Float): ByteArray {
        val bits = java.lang.Float.floatToRawIntBits(value)
        return protoKey(tag, 5) + le32(bits)
    }

    // ------------------------------------------------------------------
    //  自定义 AES（medusa）
    // ------------------------------------------------------------------

    private val AES_CON2 = arrayOf(
        intArrayOf(1, 0, 2, 3),
        intArrayOf(2, 0, 3, 1),
        intArrayOf(0, 1, 3, 2),
        intArrayOf(1, 0, 2, 3),
    )
    private val AES_ORDER = arrayOf(
        intArrayOf(0, 9, 14, 11, 4, 13, 2, 7, 8, 1, 6, 15, 12, 5, 10, 3),
        intArrayOf(0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11),
        intArrayOf(0, 9, 14, 7, 4, 13, 2, 11, 8, 1, 6, 3, 12, 5, 10, 15),
        intArrayOf(0, 9, 14, 11, 4, 13, 2, 7, 8, 1, 6, 15, 12, 5, 10, 3),
    )
    private val AES_INIT_WORD = intArrayOf(
        0xCA025DDC.toInt(), 0x823DC546.toInt(), 0xC9420583.toInt(), 0xC298225F.toInt(),
    )

    private fun expandAes(key: ByteArray, word: Int): Array<IntArray> {
        val init = AES_INIT_WORD[word]
        val boxOffset = word * 256
        val initial = ByteArray(16)
        val initBytes = le32(init)
        for (i in 0 until 16) initial[i] = initBytes[i and 3]
        val expanded = IntArray(48)
        for (i in 0 until 16) expanded[i] = initial[i].u8() xor key[i].u8()
        var rounds = 8
        for (i in 4 until 12) {
            val at = 4 * (i - 1)
            var a = expanded[at]
            var b = expanded[at + 1]
            var c = expanded[at + 2]
            var d = expanded[at + 3]
            if ((i and 3) == 0) {
                val t = ((init ushr (rounds and 24)) xor MEDUSA_SBOX[boxOffset + b].u8()) and 255
                b = MEDUSA_SBOX[boxOffset + c].u8()
                c = MEDUSA_SBOX[boxOffset + d].u8()
                d = MEDUSA_SBOX[boxOffset + a].u8()
                a = t
            }
            rounds += 2
            expanded[at + 4] = a xor expanded[at - 12]
            expanded[at + 5] = b xor expanded[at - 11]
            expanded[at + 6] = c xor expanded[at - 10]
            expanded[at + 7] = d xor expanded[at - 9]
        }
        return Array(12) { r ->
            intArrayOf(expanded[r * 4], expanded[r * 4 + 1], expanded[r * 4 + 2], expanded[r * 4 + 3])
        }
    }

    private fun addCon(state: Array<IntArray>, keys: Array<IntArray>, rowOffset: Int, con2: IntArray) {
        for (i in 0 until 4) {
            for (j in 0 until 4) {
                state[i][j] = state[i][j] xor keys[rowOffset + i][con2[j]]
            }
        }
    }

    private fun aesSub(boxOffset: Int, state: Array<IntArray>, con2: IntArray) {
        for (i in 0 until 4) for (j in 0 until 4) state[i][j] = MEDUSA_SBOX[boxOffset + state[i][j]].u8()
        val old = Array(4) { i -> state[i].copyOf() }
        for (i in 0 until 4) state[i] = old[con2[i]].copyOf()
    }

    private fun aesShift(order: IntArray, state: Array<IntArray>) {
        val flat = IntArray(16) { idx -> state[idx / 4][idx % 4] }
        for (i in 0 until 16) state[i / 4][i % 4] = flat[order[i]]
    }

    private fun aesShiftCon(state: Array<IntArray>, con2: IntArray) {
        val old = Array(4) { i -> state[i].copyOf() }
        for (i in 0 until 4) for (j in 0 until 4) state[i][j] = old[i][con2[j]]
    }

    private fun xt(x: Int): Int {
        var v = (x shl 1) and 0xFF
        if ((x and 128) != 0) v = v xor 0x1B
        return v
    }

    private fun mixColumns(state: Array<IntArray>) {
        for (i in 0 until 4) {
            val t = state[0][i] xor state[1][i] xor state[2][i] xor state[3][i]
            val u = state[0][i]
            state[0][i] = state[0][i] xor t xor xt(state[0][i] xor state[1][i])
            state[1][i] = state[1][i] xor t xor xt(state[1][i] xor state[2][i])
            state[2][i] = state[2][i] xor t xor xt(state[2][i] xor state[3][i])
            state[3][i] = state[3][i] xor t xor xt(state[3][i] xor u)
        }
    }

    private fun aesBlock(
        boxOffset: Int, con2: IntArray, order: IntArray,
        keys: Array<IntArray>, value: ByteArray,
    ): ByteArray {
        val state = Array(4) { i -> IntArray(4) { j -> value[i * 4 + j].u8() } }
        addCon(state, keys, 0, con2)
        for (i in 1..2) {
            aesSub(boxOffset, state, con2)
            aesShift(order, state)
            if (i == 1) {
                aesShiftCon(state, con2)
                mixColumns(state)
            }
            addCon(state, keys, i * 4, con2)
        }
        for (i in 0 until 4) for (j in 0 until 4) state[i][j] = state[i][j] xor keys[4 + i][j]
        val out = ByteArray(16)
        for (i in 0 until 4) for (j in 0 until 4) out[i * 4 + j] = (state[i][j] and 0xFF).toByte()
        return out
    }

    private val MEDUSA_EXPANDED_KEYS: Array<Array<IntArray>> by lazy {
        Array(4) { word -> expandAes(MEDUSA_AES_KEY, word) }
    }

    private fun aesEncryptMedusa(data: ByteArray, iv: ByteArray, khronos: Int): ByteArray {
        val source = data.copyOf()
        val plaintext = IntArray(32)
        for (i in 0 until 31) {
            val at = i * 8
            val n0 = (source[at].u8() ushr 4) and 2
            val n1 = n0 or (source[at + 1].u8() and 64)
            val n2 = n1 or ((source[at + 2].u8() ushr 2) and 1)
            val n3 = n2 or (((source[at + 3].u8() shl 3) and 0xFF) and 128)
            val n4 = n3 or ((source[at + 4].u8() ushr 1) and 4)
            val n5 = n4 or (((source[at + 5].u8() shl 3) and 0xFF) and 16)
            val n6 = n5 or (((source[at + 6].u8() shl 5) and 0xFF) and 32)
            plaintext[i] = (n6 or ((source[at + 7].u8() ushr 4) and 8)) and 0xFF
        }
        plaintext[31] = 1

        val word = khronos and 3
        val boxOffset = word * 256
        val con2 = AES_CON2[word]
        val order = AES_ORDER[word]
        val keys = MEDUSA_EXPANDED_KEYS[word]

        var previous = iv.copyOf()
        val blocks = ByteArray(32)
        for (bi in 0..1) {
            val off = bi * 16
            val xored = ByteArray(16) { idx -> (plaintext[off + idx] xor previous[idx].u8()).toByte() }
            val value = aesBlock(boxOffset, con2, order, keys, xored)
            System.arraycopy(value, 0, blocks, off, 16)
            previous = value
        }

        val out = source
        for (i in 0 until 31) {
            val at = i * 8
            val k = blocks[i].u8()
            out[at] = ((out[at].u8() and 0xDF) or ((k shl 4) and 32)).toByte()
            out[at + 1] = ((out[at + 1].u8() and 0xBF) or (k and 64)).toByte()
            out[at + 2] = ((out[at + 2].u8() and 0xFB) or ((k shl 2) and 4)).toByte()
            out[at + 3] = ((out[at + 3].u8() and 0xEF) or ((k ushr 3) and 16)).toByte()
            out[at + 4] = ((out[at + 4].u8() and 0xF7) or (((k + k) and 0xFF) and 8)).toByte()
            out[at + 5] = ((out[at + 5].u8() and 0xFD) or ((k ushr 3) and 2)).toByte()
            out[at + 6] = ((out[at + 6].u8() and 0xFE) or ((k ushr 5) and 1)).toByte()
            out[at + 7] = ((out[at + 7].u8() and 0x7F) or ((k shl 4) and 128)).toByte()
        }
        val res = ByteArray(out.size + 1)
        res[0] = blocks[31]
        System.arraycopy(out, 0, res, 1, out.size)
        return res
    }

    // ------------------------------------------------------------------
    //  medusa 组装
    // ------------------------------------------------------------------

    private fun xmxor(data: ByteArray, key: ByteArray): ByteArray {
        val n = data.size
        val encoded = IntArray(n)
        for (i in 0 until n) {
            val at = (i * 4) and 28
            val d0 = key[at].u8()
            val d1 = key[at + 1].u8()
            val b = data[i].u8()
            var d2 = ((((b shl 4) or (b ushr 4)) and 0xFF) + d0) and 0xFF
            d2 = ((d2.inv() and 0xFF) xor d1)
            d2 = ((d2 shl 3) or (d2 ushr 5)) and 0xFF
            d2 = (d2 + d1) and 0xFF
            d2 = d2 xor d0
            encoded[n - i - 1] = d2.inv() and 0xFF
        }
        val last = encoded[n - 1] xor encoded[n - 2]
        val first = encoded[0]
        encoded[0] = ((last.inv() and 0xFF) + first) and 0xFF
        encoded[1] = ((encoded[0] xor encoded[n - 1] xor 254) + encoded[1]) and 0xFF
        val shifted = ((encoded[1] shl 3) or (encoded[1] ushr 5)) and 0xFF
        val fix2 = ((last - first) xor (shifted xor 2)) and 0xFF
        encoded[2] = (encoded[2] + fix2) and 0xFF
        for (i in 0 until n - 4) {
            val sh = ((encoded[i + 2] shl 3) or (encoded[i + 2] ushr 5)) and 0xFF
            val temp = sh xor encoded[i + 1] xor ((i + 3) and 0xFF)
            encoded[i + 3] = ((temp.inv() and 0xFF) + encoded[i + 3]) and 0xFF
        }
        encoded[n - 1] = encoded[n - 1] xor encoded[n - 2]
        var s = 0
        for (i in 1 until n) s = (s + encoded[i]) and 0xFF
        encoded[0] = ((encoded[0] xor encoded[1]) + (s and 0xFF)) and 0xFF
        return ByteArray(n) { i -> (encoded[i] and 0xFF).toByte() }
    }

    private fun keyHash(signKey: ByteArray, rand: Long): Pair<ByteArray, ByteArray> {
        val r = rand and 0xFFFFFFFFL
        val h = sm3(signKey + le32(r.toInt()) + signKey)
        val d1 = ((r ushr 16) and 255L).toInt()
        var d2 = ((d1 shl 11) or (r ushr 24).toInt())
        d2 = d2 xor (d1 ushr 5)
        d2 = d2 xor d1
        d2 = d2.inv()
        return h to le32(d2)
    }

    private fun deviceProto(deviceId: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun w(b: ByteArray) = out.write(b)
        w(protoSint(1, 1)); w(protoSint(2, 2)); w(protoString(3, APP_ID))
        w(protoString(4, deviceId)); w(protoString(5, "Ai6svO3PyrwDOUSmO6ZcResxu"))
        w(protoString(6, "!noperm!")); w(protoSint(7, -888888)); w(protoSint(8, -888888))
        w(protoSint(9, 3)); w(protoSint(10, -888888)); w(protoString(11, "!notset!"))
        w(protoString(12, "Asia/Shanghai,8")); w(protoString(13, "zh_CN")); w(protoSint(14, 4))
        w(protoFloat(16, 255.24993896484375f)); w(protoFloat(17, 35.58599090576172f))
        w(protoFloat(18, 3.467449188232422f)); w(protoFloat(19, 3.467449188232422f))
        w(protoFloat(20, 255.1754913330078f)); w(protoFloat(21, 42.17544174194336f))
        w(protoString(22, "16")); w(protoSint(23, 41)); w(protoSint(24, 36))
        w(protoSint(25, 1728388016635L)); w(protoSint(26, 1728388016635L))
        w(protoSint(27, 1728388016635L)); w(protoSint(28, 1728388016637L))
        w(protoSint(29, -1)); w(protoString(30, "25053RT47C")); w(protoString(31, "Redmi"))
        w(protoString(32, "25053RT47C")); w(protoString(33, "25053RT47C"))
        w(protoString(34, "Xiaomi")); w(protoString(35, "Redmi")); w(protoString(36, "Redmi"))
        w(protoSint(38, 31))
        return out.toByteArray()
    }

    private val MEDUSA_FIXED1 = hexToBytes("f7e85ffad7d7dc3bd62ac87057cf6118")
    private val MEDUSA_FIXED2 = hexToBytes("4001000000000000")
    private val MEDUSA_VERSION = hexToBytes("03000000f7e85ffad7d7dc3bd62ac87057cf6118")
    private val MEDUSA_NONE_BYTES = "none".toByteArray(Charsets.UTF_8)
    private val MEDUSA_NESTED by lazy {
        protoSint(1, 111) + protoSint(2, 10) + protoSint(3, 694367) + protoSint(5, 586952199)
    }

    fun assembleMedusa(
        rawUrl: String,
        body: ByteArray?,
        hasBody: Boolean,
        khronos: Int,
        deviceId: String,
        versionName: String,
        entropy: Entropy,
        precomputedBodyMd5: ByteArray? = null,
        precomputedQuerySm3: ByteArray? = null,
    ): String {
        val bodyMd5 = precomputedBodyMd5 ?: if (hasBody && body != null) md5(body) else ByteArray(16)
        val q = rawUrl.indexOf('?')
        val queryRaw = if (q >= 0) rawUrl.substring(q + 1) else ""
        val queryBytes = queryRaw.toByteArray(Charsets.UTF_8)
        val querySm3 = precomputedQuerySm3 ?: sm3(queryBytes)
        val ts = le32(khronos)
        val queryBodyTs = hashF13(querySm3, bodyMd5, ts, khronos)
        val check = (((querySm3[0].u8() and 63) shl 14) or 0x18000001 or
            ((queryBodyTs[0].u8() and 63) shl 8))

        val nested13 = protoSint(1, entropy.nowSecs) + protoSint(2, -2) + protoSint(4, 200)
        val env = protoSint(1, entropy.envLaunch) +
            protoSint(2, 146331399) + protoSint(3, 146331396) + protoSint(5, 7) +
            protoString(6, "v04.06.04.03-bugfix") + protoSint(7, entropy.envPid) +
            protoBytes(12, deviceProto(deviceId)) + protoBytes(13, nested13) +
            protoString(14, versionName)
        val queryHash = sm3(queryBytes + bodyMd5 + MEDUSA_NONE_BYTES)

        val message = protoBytes(1, MEDUSA_FIXED1) +
            protoSint(2, 3) +
            protoSint(3, entropy.messageRandom and 0xFFFFFFFFL) +
            protoString(4, APP_ID) +
            protoString(5, deviceId) +
            protoString(6, CHANNEL_ID) +
            protoString(7, versionName) +
            protoString(8, "v04.06.04-ml-android") +
            protoSint(9, 67503104) +
            protoBytes(10, MEDUSA_FIXED2) +
            protoSint(12, khronos.toLong() and 0xFFFFFFFFL) +
            protoBytes(13, queryBodyTs) +
            protoBytes(14, querySm3.copyOfRange(0, 6)) +
            protoBytes(15, MEDUSA_NESTED) +
            protoString(16, "AXYQOS6n2m60x1fVZHIrH3iol") +
            protoSint(17, khronos.toLong() and 0xFFFFFFFFL) +
            protoBytes(19, queryHash) +
            protoString(20, "none") +
            protoSint(21, 312) +
            protoBytes(23, env) +
            protoString(24, """{"cmr":16777216,"cmr2":16777216,"un_h":1879194040,"vpn":0,"kd":0,"fkd":3672518972,"pd":-1872573247,"dyn":"","do":0,"tk":true}""")

        val kh = keyHash(MEDUSA_SIGN_KEY, entropy.random and 0xFFFFFFFFL)
        val h = kh.first
        val seed = kh.second
        val xored = xmxor(message, h)
        val transformed = ByteArray(MEDUSA_FIXED2.size + xored.size)
        System.arraycopy(MEDUSA_FIXED2, 0, transformed, 0, MEDUSA_FIXED2.size)
        System.arraycopy(xored, 0, transformed, MEDUSA_FIXED2.size, xored.size)
        transformed.reverse()
        for (i in transformed.indices) {
            transformed[i] = (transformed[i].u8() xor seed[3 - (i and 3)].u8()).toByte()
        }

        val packedOut = java.io.ByteArrayOutputStream(11 + transformed.size)
        packedOut.write(0x35)
        packedOut.write(le32(entropy.packedRandom.toInt()))
        packedOut.write(le32(check))
        packedOut.write(transformed)
        packedOut.write((entropy.random ushr 16).toInt() and 255)
        packedOut.write((entropy.random ushr 24).toInt() and 255)
        val packed = packedOut.toByteArray()
        val encrypted = aesEncryptMedusa(packed, MEDUSA_AES_IV, khronos)

        val prefix = ByteArray(20)
        for (i in 0 until 5) {
            val v = le32At(MEDUSA_VERSION, i * 4)
            putLe32(prefix, i * 4, v xor khronos)
        }
        val out = prefix +
            byteArrayOf(
                (entropy.random and 255).toByte(),
                ((entropy.random ushr 8) and 255).toByte(),
                0, 1,
            ) + encrypted
        return b64Encode(out)
    }

    // ------------------------------------------------------------------
    //  f13 哈希
    // ------------------------------------------------------------------

    private fun getIv(iv: Int, data: ByteArray): Int {
        var value = iv
        for (i in data.indices) {
            val b = data[i].u8()
            if ((i and 1) == 0) {
                value = (value ushr 4) xor value xor (value shl 6) xor b
            } else {
                val inner = (value ushr 7) xor value xor (b or (value shl 12))
                value = inner.inv()
            }
        }
        return value
    }

    private fun sumMd5(data: ByteArray): Int {
        var check = 0x20220420
        for (i in 0 until 12) {
            val d = data[i].u8()
            if ((i and 1) == 0) {
                val temp = (check ushr 3) xor check
                check = d xor (check shl 7)
                check = check xor temp
            } else {
                val temp = (check ushr 5) xor check
                check = (d or (check shl 11)).inv()
                check = check xor temp
            }
        }
        return (check or 4) xor 0x01000000
    }

    fun branchOf(querySm3: ByteArray, bodyMd5: ByteArray, ts: ByteArray): Int {
        var iv = getIv(0x20230928, querySm3)
        iv = getIv(iv, bodyMd5)
        iv = getIv(iv, ts)
        val low = iv and 15
        return low - (((low * 171) shr 9) * 3)
    }

    private fun expandWords(data: ByteArray): IntArray {
        val di = IntArray(128)
        val count = data.size / 4
        for (i in 0 until minOf(count, 16)) di[i] = be32At(data, i * 4)
        var di0 = di[0]
        for (i in 0 until 112) {
            val di1 = di[i + 1]
            val di14 = di[i + 14]
            val r1 = rol32(di1, 14) xor rol32(di1, 25) xor (di1 ushr 3)
            val r2 = rol32(di14, 13) xor rol32(di14, 15) xor (di14 ushr 10)
            di[i + 16] = di0 + di[i + 9] + r1 + r2
            di0 = di1
        }
        return di
    }

    private val BRANCH0_SEED = intArrayOf(0xFA, 0x45, 0x61, 0xD7)
    private val BRANCH0_TAIL = hexToBytes("00000000000001a0")
    private val BRANCH2_N1S = intArrayOf(
        0x8980F29B.toInt(), 0xEB549C7F.toInt(), 0xB08726DB.toInt(),
        0xD40CB5E6.toInt(), 0xE8F559E4.toInt(),
    )
    private val BRANCH2_SEED = intArrayOf(0x84, 0x96, 0x77, 0x9D, 0xD4, 0x15, 0x0B, 0xF8)
    private val BRANCH2_TAIL = hexToBytes("a0010000")
    private val MD5_SHIFTS_0 = intArrayOf(7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22)
    private val MD5_SHIFTS_1 = intArrayOf(5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20)
    private val MD5_SHIFTS_2 = intArrayOf(4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23)
    private val MD5_SHIFTS_3 = intArrayOf(6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21)

    private fun mixRounds(
        stateIn: IntArray,
        rounds: IntArray,
        di: IntArray,
        tt: IntArray,
        ivV1: Int,
    ): IntArray {
        val state = stateIn.copyOf()
        val lastIdx = state.size - 1
        for (i in 0 until rounds[0]) {
            val base = ivV1 + i
            val w = di[base and 127]
            val n1 = (((state[rounds[3]] xor state[rounds[4]]) and state[rounds[1]]) xor state[rounds[3]])
            val n2 = rol32(state[rounds[1]], 26) xor rol32(state[rounds[1]], 21) xor rol32(state[rounds[1]], 7)
            val n4 = w + n1 + n2 + tt[base and 63] + state[rounds[5]]
            val n5 = rol32(state[rounds[2]], 30) xor rol32(state[rounds[2]], 19) xor rol32(state[rounds[2]], 10)
            val n6 = (state[rounds[2]] and state[rounds[6]]) or
                ((state[rounds[2]] or state[rounds[6]]) and state[rounds[7]])
            val n7 = n5 + n6
            val old = state[rounds[9]]
            val last = state[lastIdx]
            for (k in lastIdx downTo 1) state[k] = state[k - 1]
            state[0] = last
            state[rounds[10]] = n7 + n4
            state[rounds[8]] = old + n4
        }
        return state
    }

    private fun branch0F13(
        querySm3: ByteArray,
        bodyMd5: ByteArray,
        ts: ByteArray,
        khronos: Int,
        ivV0: Int,
    ): ByteArray {
        val ivV1 = BRANCH0_IV[minOf(ivV0, BRANCH0_IV.size - 1)]
        val countV1 = (ivV1 + khronos + 1) and 255
        val countV2 = ivV1 + khronos
        val tt = IntArray(BRANCH0_TT.size) { ror32(BRANCH0_TT[it], countV1) }
        val n0 = (countV2 + 2) and 7
        val pad = ByteArray(4) { i ->
            (((BRANCH0_SEED[i] or (BRANCH0_SEED[i] shl 8)) ushr n0) and 255).toByte()
        }
        val data = querySm3 + bodyMd5 + ts + pad + BRANCH0_TAIL
        val di = expandWords(data)
        val init = IntArray(BRANCH0_INIT.size) { ror32(BRANCH0_INIT[it], countV2 and 31) }
        val d = mixRounds(init, BRANCH0_ROUNDS[ivV0], di, tt, ivV1)
        val ret = ByteArray(32)
        for (i in 0 until 8) putBe32(ret, i * 4, d[i] + init[i])
        for (i in 0 until 16) ret[i] = (ret[i].u8() xor ret[16 + i].u8()).toByte()
        val out = ByteArray(20)
        System.arraycopy(ret, 0, out, 0, 16)
        putLe32(out, 16, sumMd5(ret))
        return out
    }

    private fun md5Step(kind: Int, a: Int, b: Int, c: Int, d: Int, m: Int, shift: Int, constant: Int): Int {
        val f = when (kind) {
            0 -> (b and c) or (b.inv() and d)
            1 -> (b and d) or (c and d.inv())
            2 -> b xor c xor d
            else -> c xor (b or d.inv())
        }
        return b + rol32(a + f + m + constant, shift)
    }

    private fun md5SumV3(
        message: ByteArray,
        countV2: Int,
        orders: ByteArray,
        ordersOffset: Int,
        countV1: Int,
    ): ByteArray {
        val sv = IntArray(BRANCH2_SV.size) { ror32(BRANCH2_SV[it], countV1) }
        val start = intArrayOf(
            ror32(0x79E0F2FB, countV2), ror32(0xC8B52570.toInt(), countV2),
            ror32(0xEBC2F8CD.toInt(), countV2), ror32(0x7C104D93, countV2),
        )
        val endCount = (countV2 + 6) and 255
        val end = intArrayOf(
            ror32(0x19BE4866, endCount), ror32(0xE85986B4.toInt(), endCount),
            ror32(0xE19B326E.toInt(), endCount), ror32(0x71D1D7D4, endCount),
        )
        val m = IntArray(16) { le32At(message, it * 4) }
        var a = start[0]
        var b = start[1]
        var c = start[2]
        var d = start[3]

        fun run(kind: Int, shifts: IntArray, offset: Int) {
            for (i in 0 until 16) {
                val phase = i and 3
                val w = m[orders[ordersOffset + offset + i].u8()]
                val k = sv[offset + i]
                when (phase) {
                    0 -> a = md5Step(kind, a, b, c, d, w, shifts[i], k)
                    1 -> d = md5Step(kind, d, a, b, c, w, shifts[i], k)
                    2 -> c = md5Step(kind, c, d, a, b, w, shifts[i], k)
                    else -> b = md5Step(kind, b, c, d, a, w, shifts[i], k)
                }
            }
        }
        run(0, MD5_SHIFTS_0, 0)
        run(1, MD5_SHIFTS_1, 16)
        run(2, MD5_SHIFTS_2, 32)
        run(3, MD5_SHIFTS_3, 48)

        val out = ByteArray(20)
        putLe32(out, 0, (start[0] + a) xor end[0])
        putLe32(out, 4, (start[1] + b) xor end[1])
        putLe32(out, 8, (start[2] + c) xor end[2])
        putLe32(out, 12, (start[3] + d) xor end[3])
        putLe32(out, 16, sumMd5(out))
        return out
    }

    private fun branch2F13(
        iv: Int,
        querySm3: ByteArray,
        bodyMd5: ByteArray,
        ts: ByteArray,
        khronos: Int,
    ): ByteArray {
        val v = (iv and 13) * 86
        val ivV0 = ((v ushr 15) and 255) + ((v ushr 8) and 255)
        val n1 = BRANCH2_N1S[minOf(ivV0, BRANCH2_N1S.size - 1)]
        val countV1 = (n1 + khronos + 1) and 255
        val countV2 = n1 + khronos
        val shift = (countV2 + 5) and 7
        val pad = ByteArray(8) { i ->
            (((BRANCH2_SEED[i] or (BRANCH2_SEED[i] shl 8)) ushr shift) and 255).toByte()
        }
        val data = querySm3 + bodyMd5 + ts + pad + BRANCH2_TAIL
        val begin = ivV0 shl 6
        return md5SumV3(data, countV2, BRANCH2_ORDERS, begin, countV1)
    }

    fun hashF13(querySm3: ByteArray, bodyMd5: ByteArray, ts: ByteArray, khronos: Int): ByteArray {
        var iv = getIv(0x20230928, querySm3)
        iv = getIv(iv, bodyMd5)
        iv = getIv(iv, ts)
        val low = iv and 15
        val ivV0 = (low * 171) shr 9
        val branch = low - ivV0 * 3
        return when (branch) {
            2 -> branch2F13(iv, querySm3, bodyMd5, ts, khronos)
            0 -> branch0F13(querySm3, bodyMd5, ts, khronos, ivV0)
            else -> querySm3.copyOfRange(0, 16) + bodyMd5 + le32(sumMd5(querySm3 + bodyMd5))
        }
    }

    // ------------------------------------------------------------------
    //  signRequest
    // ------------------------------------------------------------------

    data class SignedRequest(
        val query: String,
        val headers: Map<String, String>,
        val ticket: Long,
        val khronos: Int,
    )

    fun signRequest(
        path: String,
        pairs: List<Pair<String, String>>,
        nowMillis: Long,
        deviceId: String,
        versionName: String,
        body: ByteArray? = null,
        entropy: Entropy? = null,
    ): SignedRequest {
        val ent = entropy?.copy() ?: drawEntropy(nowMillis)
        val hasBody = body != null
        val bodyMd5 = if (hasBody) md5(body!!) else ByteArray(16)
        val baseQuery = encodeQuery(pairs)
        val queryPrefix = if (baseQuery.isEmpty()) "" else "$baseQuery&"

        var query = ""
        var querySm3: ByteArray? = null
        var ticket = 0L
        var khronos = 0
        for (offset in 0 until 32) {
            ticket = nowMillis + offset
            khronos = (ticket / 1000L).toInt()
            query = "${queryPrefix}ts=${khronos.toUInt()}&_rticket=$ticket"
            val digest = sm3(query.toByteArray(Charsets.UTF_8))
            querySm3 = digest
            if (branchOf(digest, bodyMd5, le32(khronos)) != 1) break
        }
        if (ent.nowSecs == 0L) ent.nowSecs = khronos.toLong() and 0xFFFFFFFFL

        val rawUrl = "https://reading.snssdk.com$path?$query"
        val headers = LinkedHashMap<String, String>(16)
        headers["Accept"] = "application/json; charset=utf-8,application/x-protobuf"
        headers["x-xs-from-web"] = "0"
        headers["x-ss-req-ticket"] = ticket.toString()
        headers["x-tt-request-tag"] = "t=0;n=0"
        headers["sdk-version"] = "2"
        headers["passport-sdk-version"] = "50561"
        headers["x-vc-bdturing-sdk-version"] = "3.7.2.cn"
        headers["x-khronos"] = khronos.toUInt().toString()
        headers["x-ladon"] = b64Encode(be32(khronos))
        headers["x-argus"] = b64Encode(le32(khronos))
        headers["x-gorgon"] = xGorgon(query, body, hasBody, khronos, ent.gorgonRandom.toInt(), bodyMd5)
        headers["x-helios"] = assembleHelios(khronos, ent.heliosRandom.toInt())
        headers["x-medusa"] = assembleMedusa(
            rawUrl, body, hasBody, khronos, deviceId, versionName, ent,
            precomputedBodyMd5 = bodyMd5,
            precomputedQuerySm3 = querySm3,
        )
        headers["x-tt-dt"] = ""
        if (hasBody) {
            headers["Content-Type"] = "application/json; charset=UTF-8"
            headers["x-ss-stub"] = bodyMd5.toHexUpper()
        }
        return SignedRequest(query, headers, ticket, khronos)
    }
}
