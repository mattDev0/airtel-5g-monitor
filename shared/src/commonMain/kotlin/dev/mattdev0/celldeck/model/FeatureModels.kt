package dev.mattdev0.celldeck.model

enum class ConnectionInterface {
    WIFI_5G,
    WIFI_24G,
    LAN,
    UNKNOWN,
}

data class ClientDevice(
    val mac: String,
    val hostname: String,
    val ip: String,
    val iface: ConnectionInterface,
    val ssid: String = "",
    val rssiDbm: Int? = null,
    val txRateMbps: Int? = null,
    val rxRateMbps: Int? = null,
)

data class WifiBandConfig(
    val is5GHz: Boolean,
    val enabled: Boolean,
    val ssid: String,
    val password: String,
    val broadcastSsid: Boolean,
    val authType: String,
    val wifiSames: String,
    val wifiWmm: String,
    val channel: String = "",
)

data class WifiState(
    val band24: WifiBandConfig? = null,
    val band5: WifiBandConfig? = null,
)

data class SmsMessage(
    val index: Int,
    val isRead: Boolean,
    val phoneNumber: String,
    val timestamp: String,
    val body: String,
    val isOutbox: Boolean,
)

data class SmsBoxState(
    val inbox: List<SmsMessage> = emptyList(),
    val outbox: List<SmsMessage> = emptyList(),
    val unreadCount: Int = 0,
    val inboxFull: Boolean = false,
    val outboxFull: Boolean = false,
)

enum class DiagToolMode { PING, TRACEROUTE }

data class PingSummary(
    val transmitted: Int,
    val received: Int,
    val lossPercent: Int,
    val minMs: Double?,
    val avgMs: Double?,
    val maxMs: Double?,
)

data class DiagnosticState(
    val mode: DiagToolMode = DiagToolMode.PING,
    val targetHost: String = "8.8.8.8",
    val pingCount: Int = 4,
    val running: Boolean = false,
    val rawOutput: String = "",
    val summary: PingSummary? = null,
    val errorMessage: String? = null,
)

data class BandLockState(
    val band4gEnabled: Boolean = false,
    val supported4gBands: List<Int> = emptyList(),
    val locked4gBands: Set<Int> = emptySet(),
    val band5gEnabled: Boolean = false,
    val supported5gBands: List<Int> = emptyList(),
    val locked5gBands: Set<Int> = emptySet(),
    val restricted: Boolean = false,
)

data class CellLockEntry(
    val band: String = "",
    val freq: String,
    val pci: String,
)

data class CellLockState(
    val lteLockEnabled: Boolean = false,
    val lteStatus: String = "",
    val lteEntries: List<CellLockEntry> = emptyList(),
    val nrLockEnabled: Boolean = false,
    val nrStatus: String = "",
    val nrEntries: List<CellLockEntry> = emptyList(),
    val currentLteFreq: String = "",
    val currentLtePci: String = "",
    val currentNrBand: String = "",
    val currentNrFreq: String = "",
    val currentNrPci: String = "",
    val requiresReboot: Boolean = false,
    val restricted: Boolean = false,
)
