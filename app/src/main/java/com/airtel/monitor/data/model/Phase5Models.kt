package com.airtel.monitor.data.model

/** Scheduled auto-reboot state for `cmd 263` (`TIME_TO_RESTART`). */
data class ScheduledRebootConfig(
    val enabled: Boolean,
    val hour: Int,
    val minute: Int,
    /** Weekday codes used by ZLT firmware (`1` = Mon .. `6` = Sat, `0` = Sun). */
    val weekDays: Set<Int>
)

/** Log severity grade for `cmd 322` (`LOG_INFO`). */
enum class LogGrade(val wireValue: String, val label: String) {
    DEFAULT("0", "Default"),
    ERROR("1", "Error"),
    WARNING("2", "Warning"),
    DEBUG("3", "Debug"),
    INFO("4", "Info");

    companion object {
        fun fromWire(raw: String): LogGrade =
            entries.firstOrNull { it.wireValue == raw.trim() } ?: DEFAULT
    }
}

/** Log settings state for `cmd 322` (`LOG_INFO`). */
data class LogSettingsConfig(
    val grade: LogGrade,
    val sizeKb: Int
)

/** Hardware, firmware, and cellular identity fields parsed from `cmd 207` / `cmd 133` / `cmd 113`. */
data class AboutRouterInfo(
    val oduModel: String,
    val iduModel: String,
    val hardwareVersion: String,
    val firmwareVersion: String,
    val fakeVersion: String,
    val configVersion: String,
    val buildDate: String,
    val imei: String,
    val imsi: String,
    val iccid: String,
    val serialNumber: String,
    val msisdn: String,
    val eid: String,
    val moduleType: String,
    val moduleFirmware: String,
    val uptimeText: String,
    val cpuUsage: String,
    val temperature: String,
    val memoryText: String,
    val iduMac: String,
    val lanMac: String,
    val linkRates: List<String>
)

enum class SpeedTestPhase {
    IDLE,
    PING,
    DOWNLOAD,
    UPLOAD,
    COMPLETE,
    ERROR,
    CANCELLED
}

data class SpeedTestProgress(
    val phase: SpeedTestPhase = SpeedTestPhase.IDLE,
    val progressFraction: Float = 0f,
    val pingMs: Double? = null,
    val jitterMs: Double? = null,
    val downloadMbps: Double? = null,
    val uploadMbps: Double? = null,
    val statusLabel: String = "",
    val errorMessage: String? = null
)
