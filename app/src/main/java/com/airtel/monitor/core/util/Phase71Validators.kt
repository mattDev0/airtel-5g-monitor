package com.airtel.monitor.core.util

import java.util.Locale

sealed interface UssdDecodedMessage {
    data object Empty : UssdDecodedMessage
    data object Timeout : UssdDecodedMessage
    data object CarrierError : UssdDecodedMessage
    data class Text(val text: String) : UssdDecodedMessage
}

/**
 * Input validators and firmware payload codecs derived from the ZLT X17M second-level web UI scripts.
 */
object Phase71Validators {

    private val APN_NAME_REGEX =
        Regex("""^(?!rac|lac|sgsn|\.)(?!.*\.gprs$)(?!.*\.\.)(?!.*-\.)(?!.*\.-)[.a-zA-Z0-9-\s]{1,63}$""")
    private val NON_WHITESPACE_REGEX = Regex("""^\S+$""")
    private val URL_NO_SPACE_REGEX = Regex("""^\S{1,128}$""")
    private val HHMM_REGEX = Regex("""^([01]\d|2[0-3]):([0-5]\d)$""")
    private val USSD_HEX_CHUNK_REGEX = Regex("""[A-Fa-f0-9]{4}""")
    private val IPV6_GROUP_REGEX = Regex("""^[0-9A-Fa-f]{1,4}$""")

    /** Normalizes a 12-hex MAC string into uppercase `AA:BB:CC:DD:EE:FF`, or returns null if malformed. */
    fun normalizeMac(raw: String): String? {
        val compact = raw.trim().replace(":", "").replace("-", "").replace(".", "")
        if (compact.length != 12 || !compact.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return null
        }
        val upper = compact.uppercase(Locale.US)
        return (0 until 12 step 2).joinToString(":") { upper.substring(it, it + 2) }
    }

    /** Validates unicast non-zero, non-broadcast MAC per `js/main.js` / `macFilter.js`. */
    fun validateUnicastMac(raw: String): String? {
        val normalized = normalizeMac(raw)
            ?: return "Enter a valid MAC address (AA:BB:CC:DD:EE:FF)"
        if (normalized == "00:00:00:00:00:00") return "All-zero MAC address is not allowed"
        if (normalized == "FF:FF:FF:FF:FF:FF") return "Broadcast MAC address is not allowed"
        val firstOctet = normalized.substring(0, 2).toInt(16)
        if ((firstOctet and 0x01) != 0) {
            return "Multicast MAC addresses are not allowed"
        }
        return null
    }

    /** Validates a USSD dial code or interactive menu reply (`js/manage/ussd.js`). */
    fun validateUssdInput(raw: String, isReply: Boolean): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return if (isReply) "Reply cannot be blank" else "Enter a USSD code (e.g. *123#)"
        if (clean.length > 160) return "USSD code is too long"
        if (clean.any { it.code < 0x20 }) return "Invalid control character in USSD input"
        if (!isReply && !clean.startsWith('*') && !clean.startsWith('#')) {
            return "USSD dial code should start with * or #"
        }
        return null
    }

    /** Decodes ZLT UTF-16BE 4-hex-digit USSD response (`"507"`, `"506"`, or encoded text). */
    fun decodeUssdResponse(rawMessage: String): UssdDecodedMessage {
        val clean = rawMessage.trim()
        return when (clean) {
            "" -> UssdDecodedMessage.Empty
            "507" -> UssdDecodedMessage.Timeout
            "506" -> UssdDecodedMessage.CarrierError
            else -> {
                if (clean.length < 4 || clean.length % 4 != 0) {
                    return UssdDecodedMessage.Text(clean)
                }
                val sb = StringBuilder()
                val matches = USSD_HEX_CHUNK_REGEX.findAll(clean).toList()
                val joinedLen = matches.sumOf { it.value.length }
                if (matches.isEmpty() || joinedLen != clean.length) {
                    return UssdDecodedMessage.Text(clean)
                }
                for (match in matches) {
                    val chunk = match.value
                    if (chunk == "0009" || chunk == "0000") continue
                    val code = chunk.toIntOrNull(16) ?: continue
                    sb.append(code.toChar())
                }
                val text = sb.toString().trim()
                if (text.isEmpty()) UssdDecodedMessage.Empty else UssdDecodedMessage.Text(text)
            }
        }
    }

    private fun ipv4ToLong(ip: String): Long {
        val parts = ip.split('.')
        var out = 0L
        for (p in parts) {
            out = (out shl 8) or (p.toLong() and 0xFFL)
        }
        return out
    }
}
