package dev.mattdev0.celldeck.domain

import dev.mattdev0.celldeck.crypto.Base64Codec
import dev.mattdev0.celldeck.model.SmsMessage
import dev.mattdev0.celldeck.net.str
import kotlinx.serialization.json.JsonObject

data class SmsPageResult(
    val messages: List<SmsMessage>,
    val total: Int,
    val sendFull: Boolean,
    val receiveFull: Boolean,
    val flashFull: Boolean,
)

/**
 * Decodes ZLT `cmd 12` `sms_list` payloads and encodes outgoing `cmd 13` messages.
 * Format after Base64 decode per entry: `"<index> <flag> <phone_with_$> <date> <time> <body...>"`.
 */
object SmsCodec {

    fun parseCmd12(obj: JsonObject, isOutbox: Boolean): SmsPageResult {
        val rawList = obj.str("sms_list")
        val messages = if (rawList.isBlank()) {
            emptyList()
        } else {
            rawList.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { encoded -> decodeRecord(encoded, isOutbox) }
        }
        return SmsPageResult(
            messages = messages,
            total = obj.str("sms_total").toIntOrNull() ?: messages.size,
            sendFull = obj.str("send_full") == "1",
            receiveFull = obj.str("receive_full") == "1",
            flashFull = obj.str("sms_flash_full") == "1",
        )
    }

    fun decodeRecord(encoded: String, isOutbox: Boolean): SmsMessage? {
        val decoded = runCatching { Base64Codec.decodeToString(encoded) }.getOrNull() ?: return null
        val parts = decoded.split(" ", limit = 6)
        if (parts.size < 5) return null
        val index = parts[0].toIntOrNull() ?: return null
        val flag = parts[1]
        val phone = parts[2].replace('$', ' ').trim()
        val timestamp = "${parts[3]} ${parts[4]}".trim()
        val body = if (parts.size >= 6) parts[5] else ""
        return SmsMessage(
            index = index,
            isRead = flag == "1" || isOutbox,
            phoneNumber = phone,
            timestamp = timestamp,
            body = body,
            isOutbox = isOutbox,
        )
    }

    fun encodeBody(text: String): String = Base64Codec.encode(text)
}
