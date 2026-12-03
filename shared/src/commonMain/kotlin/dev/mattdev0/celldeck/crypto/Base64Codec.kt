package dev.mattdev0.celldeck.crypto

/**
 * Pure Kotlin UTF-8 Base64 codec used for router SSIDs and SMS payloads.
 */
object Base64Codec {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        ALPHABET.forEachIndexed { index, ch -> this[ch.code] = index }
        this['-'.code] = 62
        this['_'.code] = 63
    }

    fun encode(text: String): String = encodeBytes(text.encodeToByteArray())

    fun encodeBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(ALPHABET[(triple ushr 18) and 0x3F])
            out.append(ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    fun decodeToString(encoded: String): String = decodeBytes(encoded).decodeToString()

    fun decodeOrOriginal(maybeEncoded: String): String {
        if (maybeEncoded.isBlank()) return ""
        return runCatching { decodeToString(maybeEncoded) }.getOrElse { maybeEncoded }
    }

    fun decodeBytes(encoded: String): ByteArray {
        val clean = encoded.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)

        val padding = when {
            clean.endsWith("==") -> 2
            clean.endsWith("=") -> 1
            else -> 0
        }
        val out = ArrayList<Byte>((clean.length * 3) / 4)
        var i = 0
        while (i < clean.length) {
            val c0 = decodeChar(clean[i])
            val c1 = if (i + 1 < clean.length) decodeChar(clean[i + 1]) else 0
            val c2Char = if (i + 2 < clean.length) clean[i + 2] else '='
            val c3Char = if (i + 3 < clean.length) clean[i + 3] else '='
            val c2 = if (c2Char == '=') 0 else decodeChar(c2Char)
            val c3 = if (c3Char == '=') 0 else decodeChar(c3Char)

            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out.add(((triple ushr 16) and 0xFF).toByte())
            if (c2Char != '=') out.add(((triple ushr 8) and 0xFF).toByte())
            if (c3Char != '=') out.add((triple and 0xFF).toByte())
            i += 4
        }
        val arr = ByteArray(out.size)
        for (idx in out.indices) arr[idx] = out[idx]
        if (padding > 0 && arr.isEmpty()) return arr
        return arr
    }

    private fun decodeChar(ch: Char): Int {
        val code = ch.code
        if (code >= 128) throw IllegalArgumentException("Invalid Base64 char: $ch")
        val value = DECODE_TABLE[code]
        if (value < 0) throw IllegalArgumentException("Invalid Base64 char: $ch")
        return value
    }
}
