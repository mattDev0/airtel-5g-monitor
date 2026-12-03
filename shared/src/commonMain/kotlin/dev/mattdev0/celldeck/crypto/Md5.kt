package dev.mattdev0.celldeck.crypto

/**
 * Pure Kotlin MD5 digest used for generating 64-char client session IDs (`md5(r1) + md5(r2)`).
 */
object Md5 {
    private val SHIFTS = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )

    private val TABLE = IntArray(64) { i ->
        (kotlin.math.abs(kotlin.math.sin((i + 1).toDouble())) * 4294967296.0).toLong().toInt()
    }

    fun hex(input: String): String = hex(input.encodeToByteArray())

    fun hex(bytes: ByteArray): String {
        val bitLen = bytes.size.toLong() * 8L
        val paddedLen = ((bytes.size + 8) / 64 + 1) * 64
        val msg = ByteArray(paddedLen)
        bytes.copyInto(msg)
        msg[bytes.size] = 0x80.toByte()
        for (i in 0 until 8) {
            msg[paddedLen - 8 + i] = ((bitLen ushr (i * 8)) and 0xFFL).toByte()
        }

        var a0 = 0x67452301
        var b0 = -0x10325477
        var c0 = -0x67452302
        var d0 = 0x10325476

        val m = IntArray(16)
        var offset = 0
        while (offset < msg.size) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                m[i] = (msg[j].toInt() and 0xFF) or
                    ((msg[j + 1].toInt() and 0xFF) shl 8) or
                    ((msg[j + 2].toInt() and 0xFF) shl 16) or
                    ((msg[j + 3].toInt() and 0xFF) shl 24)
            }

            var a = a0
            var b = b0
            var c = c0
            var d = d0

            for (i in 0 until 64) {
                val f: Int
                val g: Int
                when {
                    i < 16 -> {
                        f = (b and c) or (b.inv() and d)
                        g = i
                    }
                    i < 32 -> {
                        f = (d and b) or (d.inv() and c)
                        g = (5 * i + 1) % 16
                    }
                    i < 48 -> {
                        f = b xor c xor d
                        g = (3 * i + 5) % 16
                    }
                    else -> {
                        f = c xor (b or d.inv())
                        g = (7 * i) % 16
                    }
                }
                val temp = d
                d = c
                c = b
                b += (a + f + TABLE[i] + m[g]).rotateLeft(SHIFTS[i])
                a = temp
            }

            a0 += a
            b0 += b
            c0 += c
            d0 += d
            offset += 64
        }

        return buildString(32) {
            appendLittleEndianHex(a0)
            appendLittleEndianHex(b0)
            appendLittleEndianHex(c0)
            appendLittleEndianHex(d0)
        }
    }

    private fun StringBuilder.appendLittleEndianHex(word: Int) {
        for (byteIdx in 0 until 4) {
            val b = (word ushr (byteIdx * 8)) and 0xFF
            append(HEX_CHARS[(b ushr 4) and 0xF])
            append(HEX_CHARS[b and 0xF])
        }
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
