package com.airtel.monitor.data.repository


import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.SettingsWriter
import com.airtel.monitor.core.network.WriteSpec
import com.airtel.monitor.core.network.map
import com.airtel.monitor.core.util.SensitiveFormatters
import com.airtel.monitor.data.model.AboutRouterInfo
import com.airtel.monitor.data.model.LogGrade
import com.airtel.monitor.data.model.LogSettingsConfig
import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.data.model.ScheduledRebootConfig
import org.json.JSONObject
import java.util.Locale

class SystemRepository(
    private val session: RouterSession,
    private val writer: SettingsWriter = SettingsWriter(session),
    private val routerModel: () -> RouterModel = { RouterModel.UNKNOWN }
) {
    fun reboot(): RouterResult<Unit> {
        val res = session.executePostWithFreshToken(
            cmd = 6,
            extra = mapOf("rebootType" to 1),
            timeoutSeconds = 8L,
            allowEmptyReply = true
        )
        return when (res) {
            is RouterResult.Ok -> {
                val json = res.data
                if (json.length() == 0 || json.optBoolean("success", false) || json.optString("message") == "success") {
                    RouterResult.Ok(Unit)
                } else {
                    RouterResult.BadResponse(
                        json.optString("message", "Reboot rejected by router"),
                        json.toString()
                    )
                }
            }
            is RouterResult.NotLoggedIn -> res
            is RouterResult.LimitedAccess -> res
            is RouterResult.Unreachable -> res
            is RouterResult.BadResponse -> res
        }
    }

    fun startPing(target: String, pingTimes: Int = 4): RouterResult<Unit> {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) {
            return RouterResult.BadResponse("Target IP or hostname is required")
        }
        val res = session.executePostWithFreshToken(
            cmd = 168,
            extra = mapOf(
                "subcmd" to 0,
                "pingTimes" to pingTimes,
                "url" to cleanTarget,
                "wan_index" to ""
            ),
            timeoutSeconds = 8L
        )
        return when (res) {
            is RouterResult.Ok -> {
                if (res.data.optBoolean("success", false)) RouterResult.Ok(Unit)
                else RouterResult.BadResponse(res.data.optString("message", "Failed to start ping"), res.data.toString())
            }
            is RouterResult.NotLoggedIn -> res
            is RouterResult.LimitedAccess -> res
            is RouterResult.Unreachable -> res
            is RouterResult.BadResponse -> res
        }
    }

    fun getPingOutput(): String {
        val fileUrl = if (routerModel().usesNumericDiagUrl) "1" else "/tmp/tzwww/pingrt"
        val raw = session.executeRaw(
            cmd = 204,
            method = "GET",
            extra = mapOf("url" to fileUrl, "subcmd" to 168)
        ).getOrNull().orEmpty()
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || (trimmed.startsWith("{") && trimmed.contains("\"success\""))) return ""
        return trimmed
    }

    fun stopPing() {
        session.executePostWithFreshToken(
            cmd = 168,
            extra = mapOf("subcmd" to 0, "pingTimes" to 0, "url" to "", "wan_index" to ""),
            timeoutSeconds = 5L
        )
    }

    fun startTrace(target: String): RouterResult<Unit> {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) {
            return RouterResult.BadResponse("Target IP or hostname is required")
        }
        val res = session.executePostWithFreshToken(
            cmd = 168,
            extra = mapOf(
                "subcmd" to 2,
                "stopped" to "0",
                "port" to -1,
                "url" to cleanTarget,
                "wan_index" to ""
            ),
            timeoutSeconds = 8L
        )
        return when (res) {
            is RouterResult.Ok -> {
                if (res.data.optBoolean("success", false)) RouterResult.Ok(Unit)
                else RouterResult.BadResponse(res.data.optString("message", "Failed to start traceroute"), res.data.toString())
            }
            is RouterResult.NotLoggedIn -> res
            is RouterResult.LimitedAccess -> res
            is RouterResult.Unreachable -> res
            is RouterResult.BadResponse -> res
        }
    }

    fun isTraceRunning(): Boolean {
        val res = session.execute(cmd = 168, method = "GET", extra = mapOf("subcmd" to 2)).getOrNull() ?: return false
        return res.optString("message", "0") == "1"
    }

    fun getTraceOutput(): String {
        val fileUrl = if (routerModel().usesNumericDiagUrl) "2" else "/tmp/tzwww/tracepathrt"
        val raw = session.executeRaw(
            cmd = 204,
            method = "GET",
            extra = mapOf("url" to fileUrl, "subcmd" to 168)
        ).getOrNull().orEmpty()
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || (trimmed.startsWith("{") && trimmed.contains("\"success\""))) return ""
        return trimmed
    }

    fun stopTrace() {
        session.executePostWithFreshToken(
            cmd = 168,
            extra = mapOf("subcmd" to 2, "stopped" to "1", "port" to -1, "url" to "", "wan_index" to ""),
            timeoutSeconds = 5L
        )
    }

    fun loadAboutInfo(): RouterResult<AboutRouterInfo> {
        val devRes = session.execute(cmd = 207, method = "GET")
        val dev207 = when (devRes) {
            is RouterResult.Ok -> devRes.data
            is RouterResult.NotLoggedIn -> return devRes
            is RouterResult.LimitedAccess -> JSONObject()
            is RouterResult.Unreachable -> return devRes
            is RouterResult.BadResponse -> JSONObject()
        }
        val info133 = session.execute(cmd = 133, method = "GET").getOrNull() ?: JSONObject()
        val sys113 = session.execute(cmd = 113, method = "GET").getOrNull() ?: JSONObject()

        if (dev207.length() == 0 && info133.length() == 0 && sys113.length() == 0 && devRes !is RouterResult.Ok) {
            return when (devRes) {
                is RouterResult.NotLoggedIn -> devRes
                is RouterResult.LimitedAccess -> devRes
                is RouterResult.Unreachable -> devRes
                is RouterResult.BadResponse -> devRes
                is RouterResult.Ok -> error("Unreachable")
            }
        }

        fun pick(key: String, vararg fallbackKeys: String): String {
            val allKeys = arrayOf(key, *fallbackKeys)
            for (k in allKeys) {
                val from207 = dev207.optString(k, "").trim()
                if (from207.isNotEmpty()) return from207
                val from133 = info133.optString(k, "").trim()
                if (from133.isNotEmpty()) return from133
                val from113 = sys113.optString(k, "").trim()
                if (from113.isNotEmpty()) return from113
            }
            return ""
        }

        val rawUptime = pick("uptime")
        val rawCpu = pick("cpu_usage")
        val rawTemp = pick("device_temperature")
        val linkRates = dev207.optString("negotiatton_rate", "")
            .split(",")
            .mapIndexedNotNull { idx, rawRate ->
                val mbps = rawRate.trim().toIntOrNull() ?: return@mapIndexedNotNull null
                if (mbps > 0) "Port ${idx + 1}: $mbps Mbps" else null
            }

        return RouterResult.Ok(
            AboutRouterInfo(
                oduModel = pick("board_type", "real_device", "REAL_DEVICE_5G").ifEmpty { "ZLT Router" },
                iduModel = pick("idu_dev_type"),
                hardwareVersion = pick("hwversion"),
                firmwareVersion = pick("real_fwversion", "fake_version"),
                fakeVersion = pick("fake_version"),
                configVersion = pick("config_version"),
                buildDate = pick("build_date"),
                imei = pick("module_imei", "imei"),
                imsi = pick("IMSI", "imsi"),
                iccid = pick("ICCID", "iccid"),
                serialNumber = pick("device_sn", "sn"),
                msisdn = pick("device_msisdn", "msisdn"),
                eid = pick("eid"),
                moduleType = pick("module_type"),
                moduleFirmware = pick("module_softver", "module_cp_softver"),
                uptimeText = SensitiveFormatters.formatUptimeSeconds(rawUptime),
                cpuUsage = if (rawCpu.isEmpty()) "" else if (rawCpu.endsWith("%")) rawCpu else "$rawCpu%",
                temperature = if (rawTemp.isEmpty()) "" else if (rawTemp.contains("C")) rawTemp else "$rawTemp °C",
                memoryText = formatMemoryField(pick("memory")),
                iduMac = pick("idu_device_mac"),
                lanMac = pick("lan_mac"),
                linkRates = linkRates
            )
        )
    }

    fun loadRouterTime(): RouterResult<String> =
        session.execute(cmd = 11, method = "GET").map { json ->
            json.optString("systime", "").trim()
        }

    fun loadScheduledReboot(): RouterResult<ScheduledRebootConfig> =
        session.execute(cmd = 263, method = "GET").map(::parseScheduledReboot)

    suspend fun saveScheduledReboot(config: ScheduledRebootConfig): RouterResult<ScheduledRebootConfig> {
        val cleanHour = config.hour.coerceIn(0, 23)
        val cleanMinute = config.minute.coerceIn(0, 59)
        if (config.enabled && config.weekDays.isEmpty()) {
            return RouterResult.BadResponse("Select at least one weekday for scheduled reboot")
        }
        val orderedWeek = ZLT_WEEKDAY_ORDER.filter { it in config.weekDays }
        val weekString = orderedWeek.joinToString(",")
        val hourStr = String.format(Locale.US, "%02d", cleanHour)
        val minuteStr = String.format(Locale.US, "%02d", cleanMinute)
        val targetSwitch = if (config.enabled) "1" else "0"

        return writer.write(
            WriteSpec(
                cmd = 263,
                buildPayload = {
                    if (config.enabled) {
                        mapOf(
                            "timrRestartSwitch" to "1",
                            "restartHour" to hourStr,
                            "restartMinute" to minuteStr,
                            "restartSecond" to "00",
                            "restartWeek" to weekString
                        )
                    } else {
                        mapOf("timrRestartSwitch" to "0")
                    }
                },
                verify = { readBack ->
                    val switchOk = readBack.optString("timrRestartSwitch", "") == targetSwitch
                    if (!config.enabled) {
                        switchOk
                    } else {
                        val readDays = parseWeekDays(readBack.optString("restartWeek", ""))
                        switchOk &&
                            readBack.optString("restartHour", "").toIntOrNull() == cleanHour &&
                            readBack.optString("restartMinute", "").toIntOrNull() == cleanMinute &&
                            readDays == orderedWeek.toSet()
                    }
                },
                parseResult = ::parseScheduledReboot,
                verifyRetries = 2,
                verifyDelayMs = 250L
            )
        )
    }

    fun loadLogSettings(): RouterResult<LogSettingsConfig> =
        session.execute(cmd = 322, method = "GET").map(::parseLogSettings)

    suspend fun saveLogSettings(grade: LogGrade, sizeKb: Int): RouterResult<LogSettingsConfig> {
        val err = SensitiveFormatters.validateLogSizeKb(sizeKb.toString())
        if (err != null) return RouterResult.BadResponse(err)
        val targetBytes = sizeKb * 1000
        return writer.write(
            WriteSpec(
                cmd = 322,
                buildPayload = {
                    mapOf(
                        "logGrade" to grade.wireValue,
                        "logSize" to targetBytes
                    )
                },
                verify = { readBack ->
                    val readGrade = readBack.optString("logGrade", "")
                    val readKb = (readBack.optString("logSize", "").toLongOrNull() ?: -1L) / 1000L
                    readGrade == grade.wireValue && readKb == sizeKb.toLong()
                },
                parseResult = ::parseLogSettings,
                verifyRetries = 2,
                verifyDelayMs = 250L
            )
        )
    }

    fun loadSysLog(): RouterResult<List<String>> {
        val rawRes = session.executeRaw(cmd = 17, method = "GET", timeoutSeconds = 8L)
        val raw = when (rawRes) {
            is RouterResult.Ok -> rawRes.data
            is RouterResult.NotLoggedIn -> return rawRes
            is RouterResult.LimitedAccess -> return rawRes
            is RouterResult.Unreachable -> return rawRes
            is RouterResult.BadResponse -> return rawRes
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return RouterResult.Ok(emptyList())
        if (trimmed.startsWith("{") && trimmed.contains("\"success\"")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null && !json.optBoolean("success", false)) {
                val msg = json.optString("message", "")
                return RouterResult.BadResponse(msg.ifEmpty { "Failed to load system log" }, trimmed)
            }
        }
        val lines = raw.lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .toList()
            .reversed()
        return RouterResult.Ok(lines)
    }

    fun clearSysLog(): RouterResult<Unit> {
        val tokenRes = session.fetchWriteToken()
        val token = when (tokenRes) {
            is RouterResult.Ok -> tokenRes.data
            is RouterResult.NotLoggedIn -> return tokenRes
            is RouterResult.LimitedAccess -> return tokenRes
            is RouterResult.Unreachable -> return tokenRes
            is RouterResult.BadResponse -> return tokenRes
        }
        val postRes = session.execute(
            cmd = 17,
            method = "POST",
            extra = mapOf("token" to token),
            timeoutSeconds = 8L,
            allowEmptyReply = true
        )
        return when (postRes) {
            is RouterResult.Ok -> {
                val json = postRes.data
                if (json.length() == 0 || json.optBoolean("success", false) || json.optString("message") in listOf("0", "success", "")) {
                    RouterResult.Ok(Unit)
                } else {
                    RouterResult.BadResponse(json.optString("message", "Clear log rejected"), json.toString())
                }
            }
            is RouterResult.NotLoggedIn -> postRes
            is RouterResult.LimitedAccess -> postRes
            is RouterResult.Unreachable -> postRes
            is RouterResult.BadResponse -> postRes
        }
    }

    private fun parseScheduledReboot(json: JSONObject): ScheduledRebootConfig = ScheduledRebootConfig(
        enabled = json.optString("timrRestartSwitch", "0") == "1",
        hour = (json.optString("restartHour", "3").toIntOrNull() ?: 3).coerceIn(0, 23),
        minute = (json.optString("restartMinute", "0").toIntOrNull() ?: 0).coerceIn(0, 59),
        weekDays = parseWeekDays(json.optString("restartWeek", ""))
    )

    private fun parseWeekDays(raw: String): Set<Int> =
        raw.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 0..6 }
            .toSet()

    private fun parseLogSettings(json: JSONObject): LogSettingsConfig {
        val rawBytes = json.optString("logSize", "").toLongOrNull() ?: 500_000L
        val kb = (rawBytes / 1000L).toInt().coerceIn(1, 2000)
        return LogSettingsConfig(
            grade = LogGrade.fromWire(json.optString("logGrade", "0")),
            sizeKb = kb
        )
    }

    private fun formatMemoryField(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        val parts = clean.split(",").mapNotNull { part ->
            Regex("\\d+").find(part)?.value?.toLongOrNull()
        }
        return when {
            parts.size >= 4 && parts[0] > 0 -> {
                val totalMb = parts[0] / 1024.0
                val usedMb = (parts[0] - parts[3]).coerceAtLeast(0L) / 1024.0
                String.format(Locale.US, "%.0f MB / %.0f MB", usedMb, totalMb)
            }
            clean.all { it.isDigit() } -> "$clean%"
            else -> clean
        }
    }

    companion object {
        val ZLT_WEEKDAY_ORDER = listOf(1, 2, 3, 4, 5, 6, 0)
    }
}
