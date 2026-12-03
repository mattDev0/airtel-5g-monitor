package dev.mattdev0.celldeck.domain

import dev.mattdev0.celldeck.model.PingSummary

/**
 * Parses ping and traceroute outputs returned by ZLT `cmd 204`.
 */
object PingTraceParser {

    private val PACKET_REGEX = Regex(
        """(\d+)\s+packets transmitted,\s+(\d+)\s+(?:packets\s+)?received.*?(\d+(?:\.\d+)?)%\s+packet loss""",
        RegexOption.IGNORE_CASE,
    )
    private val RTT_REGEX = Regex(
        """(?:rtt|round-trip)\s+min/avg/max(?:/mdev)?\s*=\s*([0-9.]+)/([0-9.]+)/([0-9.]+)""",
        RegexOption.IGNORE_CASE,
    )

    fun isPingComplete(output: String): Boolean {
        val lower = output.lowercase()
        return "statistic" in lower || "network is unreachable" in lower || "unknown host" in lower
    }

    fun parsePingSummary(output: String): PingSummary? {
        val pktMatch = PACKET_REGEX.find(output) ?: return null
        val transmitted = pktMatch.groupValues[1].toIntOrNull() ?: return null
        val received = pktMatch.groupValues[2].toIntOrNull() ?: return null
        val loss = pktMatch.groupValues[3].toDoubleOrNull()?.toInt() ?: 0

        val rttMatch = RTT_REGEX.find(output)
        return PingSummary(
            transmitted = transmitted,
            received = received,
            lossPercent = loss,
            minMs = rttMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull(),
            avgMs = rttMatch?.groupValues?.getOrNull(2)?.toDoubleOrNull(),
            maxMs = rttMatch?.groupValues?.getOrNull(3)?.toDoubleOrNull(),
        )
    }
}
