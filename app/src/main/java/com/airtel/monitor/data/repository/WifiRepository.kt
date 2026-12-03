package com.airtel.monitor.data.repository

import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.SettingsWriter
import com.airtel.monitor.core.network.WriteSpec
import com.airtel.monitor.core.util.WifiAndLanValidators
import com.airtel.monitor.data.dto.decodeBase64Utf8
import com.airtel.monitor.data.dto.encodeBase64Utf8
import com.airtel.monitor.data.dto.parseWifiRadioConfig
import com.airtel.monitor.data.model.WifiAdvancedBandConfig
import com.airtel.monitor.data.model.WifiBandDetail
import com.airtel.monitor.data.model.WifiBandDetails
import com.airtel.monitor.data.model.WifiPower411Config
import com.airtel.monitor.data.model.WifiRadioConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class WifiRepository(
    private val session: RouterSession,
    private val writer: SettingsWriter,
    private val routerModel: () -> RouterModel = { RouterModel.UNKNOWN }
) {
    enum class WifiBand(val cmd: Int, val label: String) {
        BAND_24G(2, "2.4 GHz"),
        BAND_5G(211, "5 GHz")
    }

    private val _config = MutableStateFlow<WifiRadioConfig?>(null)
    val config: StateFlow<WifiRadioConfig?> = _config.asStateFlow()

    private val _bandDetails = MutableStateFlow<WifiBandDetails?>(null)
    val bandDetails: StateFlow<WifiBandDetails?> = _bandDetails.asStateFlow()

    private val _adv24g = MutableStateFlow<WifiAdvancedBandConfig?>(null)
    val adv24g: StateFlow<WifiAdvancedBandConfig?> = _adv24g.asStateFlow()

    private val _adv5g = MutableStateFlow<WifiAdvancedBandConfig?>(null)
    val adv5g: StateFlow<WifiAdvancedBandConfig?> = _adv5g.asStateFlow()

    private val _power411 = MutableStateFlow<WifiPower411Config?>(null)
    val power411: StateFlow<WifiPower411Config?> = _power411.asStateFlow()

    private var cachedForbiddenSsids: List<String> = emptyList()
    private var cachedForbiddenKeys: List<String> = emptyList()

    fun reset() {
        _config.value = null
        _bandDetails.value = null
        _adv24g.value = null
        _adv5g.value = null
        _power411.value = null
        cachedForbiddenSsids = emptyList()
        cachedForbiddenKeys = emptyList()
    }

    fun loadWifiRadios(): RouterResult<WifiRadioConfig> {
        val res24 = session.execute(2, extra = mapOf("subcmd" to 0))
        val res5 = session.execute(211, extra = mapOf("subcmd" to 0))

        val j24 = res24.getOrNull()
        val j5 = res5.getOrNull()
        val ok24 = j24 != null && (j24.optBoolean("success", false) || j24.has("wifiOpen"))
        val ok5 = j5 != null && (j5.optBoolean("success", false) || j5.has("wifiOpen"))

        if (!ok24 && !ok5) {
            return when {
                res24 is RouterResult.NotLoggedIn -> res24
                res5 is RouterResult.NotLoggedIn -> res5
                res24 is RouterResult.LimitedAccess -> res24
                res5 is RouterResult.LimitedAccess -> res5
                res24 is RouterResult.Unreachable -> res24
                res5 is RouterResult.Unreachable -> res5
                else -> RouterResult.BadResponse("Could not read Wi-Fi radio status")
            }
        }

        val parsed = parseWifiRadioConfig(j24 ?: JSONObject(), j5 ?: JSONObject())
        _config.value = parsed
        return RouterResult.Ok(parsed)
    }

    suspend fun setWifi24g(enabled: Boolean): RouterResult<String> = setWifiBand(WifiBand.BAND_24G, enabled)

    suspend fun setWifi5g(enabled: Boolean): RouterResult<String> = setWifiBand(WifiBand.BAND_5G, enabled)

    private suspend fun setWifiBand(band: WifiBand, enabled: Boolean): RouterResult<String> {
        when (val ready = preflightWifiReady()) {
            is RouterResult.Ok -> Unit
            is RouterResult.NotLoggedIn -> return ready
            is RouterResult.LimitedAccess -> return ready
            is RouterResult.Unreachable -> return ready
            is RouterResult.BadResponse -> return ready
        }
        val other = if (band == WifiBand.BAND_24G) WifiBand.BAND_5G else WifiBand.BAND_24G
        val state = if (enabled) "on" else "off"

        // Pre-check current band state before invoking SettingsWriter to avoid no-op or orphan lockout.
        val currentRes = session.execute(band.cmd, extra = mapOf("subcmd" to 0))
        val current = when (currentRes) {
            is RouterResult.Ok -> currentRes.data
            is RouterResult.NotLoggedIn -> return currentRes
            is RouterResult.LimitedAccess -> return currentRes
            is RouterResult.Unreachable -> return currentRes
            is RouterResult.BadResponse -> return currentRes
        }
        if (current.optString("wifiMode") == "1") {
            return RouterResult.BadResponse(
                "Wi-Fi settings are currently locked by EasyMesh / router mode",
                current.toString()
            )
        }
        if (!current.has("wifiOpen")) {
            return RouterResult.BadResponse(
                current.optString("message", "").ifEmpty { "Could not read ${band.label} Wi-Fi settings" },
                current.toString()
            )
        }
        if ((current.optString("wifiOpen") == "1") == enabled) {
            return RouterResult.Ok("${band.label} Wi-Fi is already $state")
        }

        // Never leave both radios off: every wireless device, including this phone,
        // would lose the router and the app could not turn Wi-Fi back on.
        if (!enabled) {
            val otherRes = session.execute(other.cmd, extra = mapOf("subcmd" to 0)).getOrNull()
            val otherEnabled = otherRes?.takeIf { it.has("wifiOpen") }?.optString("wifiOpen") == "1"
            when {
                otherRes == null || !otherRes.has("wifiOpen") ->
                    return RouterResult.BadResponse("Could not confirm ${other.label} is on, so ${band.label} was left on.")
                !otherEnabled ->
                    return RouterResult.BadResponse(
                        "${other.label} is off. Turning off ${band.label} too would disconnect every wireless device, including this phone. Turn on ${other.label} first."
                    )
            }
        }

        val writeRes = writer.write(
            WriteSpec(
                cmd = band.cmd,
                readExtra = mapOf("subcmd" to 0),
                buildPayload = { cur ->
                    buildMap {
                        put("subcmd", 0)
                        put("wifiOpen", if (enabled) "1" else "0")
                        put("broadcast", cur.optString("broadcast", "1"))
                        put("ssid", cur.optString("ssid", ""))
                        put("key", cur.optString("key", ""))
                        put("authenticationType", cur.optString("authenticationType", "2"))
                        if (cur.has("wifiSames")) {
                            put("wifiSames", cur.optString("wifiSames", "0"))
                        }
                    }
                },
                verify = { readBack ->
                    readBack.has("wifiOpen") && (readBack.optString("wifiOpen") == "1") == enabled
                },
                parseResult = { "${band.label} Wi-Fi turned $state, confirmed by router" },
                writeTimeoutSeconds = 20L,
                verifyRetries = 10,
                verifyDelayMs = 2000L,
                allowEmptyWriteReply = true
            )
        )

        return when (writeRes) {
            is RouterResult.Ok -> {
                _config.value?.let { prev ->
                    _config.value = if (band == WifiBand.BAND_24G) {
                        prev.copy(enabled24g = enabled)
                    } else {
                        prev.copy(enabled5g = enabled)
                    }
                }
                _bandDetails.value?.let { prev ->
                    _bandDetails.value = if (band == WifiBand.BAND_24G) {
                        prev.copy(band24g = prev.band24g.copy(enabled = enabled))
                    } else {
                        prev.copy(band5g = prev.band5g.copy(enabled = enabled))
                    }
                }
                writeRes
            }
            is RouterResult.BadResponse -> {
                val rawJson = runCatching { JSONObject(writeRes.rawBody) }.getOrNull()
                if (rawJson != null && rawJson.has("wifiOpen")) {
                    val actual = rawJson.optString("wifiOpen") == "1"
                    if (actual != enabled) {
                        return RouterResult.BadResponse(
                            "Router kept ${band.label} Wi-Fi ${if (actual) "on" else "off"}",
                            writeRes.rawBody
                        )
                    }
                }
                if (writeRes.rawBody.isEmpty() || writeRes.message.contains("did not answer")) {
                    RouterResult.BadResponse(
                        "Sent, but the router did not answer the check. If this phone was on ${band.label}, reconnect and refresh.",
                        writeRes.rawBody
                    )
                } else {
                    writeRes
                }
            }
            is RouterResult.LimitedAccess -> RouterResult.LimitedAccess(band.cmd, writeRes.message)
            else -> writeRes
        }
    }

    /** Loads full writable 2.4 GHz and 5 GHz parameters (`cmd 2` / `cmd 211`, `subcmd: 0`). */
    fun loadWifiBandDetails(): RouterResult<WifiBandDetails> {
        val res24 = session.execute(2, "GET", extra = mapOf("subcmd" to 0), timeoutSeconds = 5L)
        if (res24 !is RouterResult.Ok) {
            return when (res24) {
                is RouterResult.NotLoggedIn -> res24
                is RouterResult.LimitedAccess -> res24
                is RouterResult.Unreachable -> res24
                is RouterResult.BadResponse -> res24
                is RouterResult.Ok -> error("unreachable")
            }
        }
        val res5 = session.execute(211, "GET", extra = mapOf("subcmd" to 0), timeoutSeconds = 5L)
        if (res5 !is RouterResult.Ok) {
            return when (res5) {
                is RouterResult.NotLoggedIn -> res5
                is RouterResult.LimitedAccess -> res5
                is RouterResult.Unreachable -> res5
                is RouterResult.BadResponse -> res5
                is RouterResult.Ok -> error("unreachable")
            }
        }

        // Best-effort forbid lists from cmd 80 without failing Wi-Fi load if unavailable.
        val initRes = session.execute(80, "GET", timeoutSeconds = 3L)
        if (initRes is RouterResult.Ok) {
            cachedForbiddenSsids = initRes.data.optString("wifi_ssid_forbid", "")
                .split(',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            cachedForbiddenKeys = initRes.data.optString("wifi_pwd_forbid", "")
                .split(',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        val band24 = parseBandDetail(WifiBand.BAND_24G, res24.data)
        val band5 = parseBandDetail(WifiBand.BAND_5G, res5.data)
        val details = WifiBandDetails(band24g = band24, band5g = band5)
        _bandDetails.value = details
        _config.value = WifiRadioConfig(
            enabled24g = band24.enabled,
            ssid24g = band24.ssid,
            channel24g = band24.channel,
            enabled5g = band5.enabled,
            ssid5g = band5.ssid,
            channel5g = band5.channel
        )
        return RouterResult.Ok(details)
    }

    /**
     * Updates SSID, password, security mode, hidden broadcast flag, and optional `wifiSames`
     * for [band] (and mirrors to the companion band when [applySameToBothBands] is true).
     */
    suspend fun saveWifiBandConfig(
        band: WifiBand,
        ssid: String,
        key: String,
        authenticationType: String,
        visibleBroadcast: Boolean,
        wifiSames: Boolean? = null,
        applySameToBothBands: Boolean = false
    ): RouterResult<WifiBandDetails> {
        WifiAndLanValidators.validateSsid(ssid, cachedForbiddenSsids)?.let { err ->
            return RouterResult.BadResponse(err, "")
        }
        WifiAndLanValidators.validateWifiPassword(key, authenticationType, cachedForbiddenKeys)?.let { err ->
            return RouterResult.BadResponse(err, "")
        }
        when (val ready = preflightWifiReady()) {
            is RouterResult.Ok -> Unit
            is RouterResult.NotLoggedIn -> return ready
            is RouterResult.LimitedAccess -> return ready
            is RouterResult.Unreachable -> return ready
            is RouterResult.BadResponse -> return ready
        }

        val primaryResult = writeSingleBand(
            band = band,
            ssid = ssid,
            key = key,
            authenticationType = authenticationType,
            visibleBroadcast = visibleBroadcast,
            wifiSames = wifiSames
        )
        if (primaryResult !is RouterResult.Ok) {
            return when (primaryResult) {
                is RouterResult.NotLoggedIn -> primaryResult
                is RouterResult.LimitedAccess -> primaryResult
                is RouterResult.Unreachable -> primaryResult
                is RouterResult.BadResponse -> primaryResult
                is RouterResult.Ok -> error("unreachable")
            }
        }

        var updatedDetails = mergeBandUpdate(band, primaryResult.data)
        if (applySameToBothBands) {
            val peerBand = if (band == WifiBand.BAND_24G) WifiBand.BAND_5G else WifiBand.BAND_24G
            val peerResult = writeSingleBand(
                band = peerBand,
                ssid = ssid,
                key = key,
                authenticationType = authenticationType,
                visibleBroadcast = visibleBroadcast,
                wifiSames = wifiSames
            )
            if (peerResult !is RouterResult.Ok) {
                return when (peerResult) {
                    is RouterResult.NotLoggedIn -> peerResult
                    is RouterResult.LimitedAccess -> peerResult
                    is RouterResult.Unreachable -> peerResult
                    is RouterResult.BadResponse -> peerResult
                    is RouterResult.Ok -> error("unreachable")
                }
            }
            updatedDetails = mergeBandUpdate(peerBand, peerResult.data)
        }
        return RouterResult.Ok(updatedDetails)
    }

    private suspend fun writeSingleBand(
        band: WifiBand,
        ssid: String,
        key: String,
        authenticationType: String,
        visibleBroadcast: Boolean,
        wifiSames: Boolean?
    ): RouterResult<WifiBandDetail> {
        val encodedSsid = encodeBase64Utf8(ssid)
        val expectedKey = if (authenticationType == "0") "" else key
        val expectedBroadcast = if (visibleBroadcast) "1" else "0"

        val writeRes = writer.write(
            WriteSpec(
                cmd = band.cmd,
                readExtra = mapOf("subcmd" to 0),
                preflight = { cur ->
                    if (cur.optString("wifiMode") == "1") {
                        RouterResult.BadResponse(
                            "Wi-Fi settings are currently locked by EasyMesh / router mode",
                            cur.toString()
                        )
                    } else null
                },
                buildPayload = { cur ->
                    buildMap {
                        put("subcmd", 0)
                        put("wifiOpen", cur.optString("wifiOpen", "1"))
                        put("broadcast", expectedBroadcast)
                        put("ssid", encodedSsid)
                        put("key", expectedKey)
                        put("authenticationType", authenticationType)
                        if (wifiSames != null) {
                            put("wifiSames", if (wifiSames) "1" else "0")
                        } else if (cur.has("wifiSames")) {
                            put("wifiSames", cur.optString("wifiSames", "0"))
                        }
                    }
                },
                verify = { readBack ->
                    val actualSsid = decodeBase64Utf8(readBack.optString("ssid", ""))
                    val actualAuth = readBack.optString("authenticationType", "")
                    val actualBroadcast = readBack.optString("broadcast", "1")
                    val keyMatches = authenticationType == "0" || readBack.optString("key", "") == expectedKey
                    actualSsid == ssid &&
                        actualAuth == authenticationType &&
                        actualBroadcast == expectedBroadcast &&
                        keyMatches
                },
                parseResult = { readBack -> parseBandDetail(band, readBack) },
                writeTimeoutSeconds = 20L,
                verifyRetries = 10,
                verifyDelayMs = 2000L,
                allowEmptyWriteReply = true
            )
        )

        return when (writeRes) {
            is RouterResult.Ok -> writeRes
            is RouterResult.BadResponse -> {
                if (writeRes.rawBody.isEmpty() || writeRes.message.contains("did not answer")) {
                    RouterResult.BadResponse(
                        "Sent, but the router did not answer the check. If you changed the active ${band.label} network, reconnect and refresh.",
                        writeRes.rawBody
                    )
                } else {
                    writeRes
                }
            }
            is RouterResult.LimitedAccess -> RouterResult.LimitedAccess(band.cmd, writeRes.message)
            else -> writeRes
        }
    }

    private fun mergeBandUpdate(band: WifiBand, detail: WifiBandDetail): WifiBandDetails {
        val prev = _bandDetails.value ?: WifiBandDetails()
        val updated = if (band == WifiBand.BAND_24G) {
            prev.copy(band24g = detail)
        } else {
            prev.copy(band5g = detail)
        }
        _bandDetails.value = updated
        _config.value = WifiRadioConfig(
            enabled24g = updated.band24g.enabled,
            ssid24g = updated.band24g.ssid,
            channel24g = updated.band24g.channel,
            enabled5g = updated.band5g.enabled,
            ssid5g = updated.band5g.ssid,
            channel5g = updated.band5g.channel
        )
        return updated
    }

    private fun parseBandDetail(band: WifiBand, json: JSONObject): WifiBandDetail {
        val primaryChannelKey = if (band == WifiBand.BAND_24G) "wifi24Channel" else "wifi5Channel"
        val channel = json.optString(primaryChannelKey, "")
            .ifBlank { json.optString("channel", "") }
            .ifBlank { "Auto" }
        return WifiBandDetail(
            enabled = json.optString("wifiOpen") == "1",
            ssid = decodeBase64Utf8(json.optString("ssid", "")),
            key = json.optString("key", ""),
            visibleBroadcast = json.optString("broadcast", "1") != "0",
            authenticationType = json.optString("authenticationType", "2").ifBlank { "2" },
            channel = channel,
            hasWifiSames = json.has("wifiSames"),
            wifiSames = json.optString("wifiSames") == "1"
        )
    }

    /**
     * Preflights Wi-Fi driver readiness (`cmd 417`). The X17M reports `wifiStatus == "1"` when ready; the
     * X20 leaves it empty, so there only an explicit `"0"` means the radio is still initializing.
     */
    fun preflightWifiReady(): RouterResult<Unit> {
        val res = session.execute(cmd = 417, method = "GET", timeoutSeconds = 5L)
        return when (res) {
            is RouterResult.Ok -> {
                if (isWifiReady(res.data.optString("wifiStatus", ""), routerModel())) {
                    RouterResult.Ok(Unit)
                } else {
                    RouterResult.BadResponse("Wi-Fi is still initializing on the router. Please wait a moment and try again.")
                }
            }
            is RouterResult.NotLoggedIn -> res
            is RouterResult.LimitedAccess -> res
            is RouterResult.Unreachable -> res
            is RouterResult.BadResponse -> res
        }
    }

    /** Loads advanced parameters (`cmd 230` for 2.4G, `cmd 231` for 5G). */
    fun loadWifiAdvanced(band: WifiBand): RouterResult<WifiAdvancedBandConfig> {
        val cmd = if (band == WifiBand.BAND_24G) 230 else 231
        val res = session.execute(cmd = cmd, method = "GET", timeoutSeconds = 5L)
        return when (res) {
            is RouterResult.Ok -> {
                val cfg = parseWifiAdvanced(band, res.data)
                if (band == WifiBand.BAND_24G) _adv24g.value = cfg else _adv5g.value = cfg
                RouterResult.Ok(cfg)
            }
            is RouterResult.NotLoggedIn -> res
            is RouterResult.LimitedAccess -> res
            is RouterResult.Unreachable -> res
            is RouterResult.BadResponse -> res
        }
    }

    /** Saves advanced radio parameters (`cmd 230` / `cmd 231`) after `cmd 417` preflight. */
    suspend fun saveWifiAdvanced(band: WifiBand, config: WifiAdvancedBandConfig): RouterResult<WifiAdvancedBandConfig> {
        if (config.clientStaReadOnly) {
            return RouterResult.BadResponse("Advanced Wi-Fi settings are read-only while operating in client/station mode")
        }
        val limit = config.maxNumLimit.coerceIn(1, 128)
        if (config.maxNum !in 1..limit) {
            return RouterResult.BadResponse("Max client stations must be between 1 and $limit")
        }
        if (config.connectNum !in -99..0 || config.eliminateNum !in -99..0) {
            return RouterResult.BadResponse("RSSI thresholds must be between -99 and 0 dBm")
        }
        if (config.connectNum < config.eliminateNum) {
            return RouterResult.BadResponse("Connect RSSI threshold must be >= kickout RSSI threshold")
        }
        when (val ready = preflightWifiReady()) {
            is RouterResult.Ok -> Unit
            is RouterResult.NotLoggedIn -> return ready
            is RouterResult.LimitedAccess -> return ready
            is RouterResult.Unreachable -> return ready
            is RouterResult.BadResponse -> return ready
        }

        val cmd = if (band == WifiBand.BAND_24G) 230 else 231
        val allow160Mhz = routerModel().supports160Mhz5g && config.dfsSwitch
        val effectiveBw = if (band == WifiBand.BAND_5G && !allow160Mhz && config.bandWidth == "4") {
            "3"
        } else {
            config.bandWidth
        }
        val openFlag = if (config.wifiOpen) "1" else "0"
        val wmmFlag = if (config.wifiWmm) "1" else "0"
        val perfFlag = if (config.performance) "1" else "0"
        val dfsFlag = if (config.dfsSwitch) "0" else "1"

        var expectedCountry = config.countryCode
        var expectedWorkMode = config.wifiWorkMode

        val writeRes = writer.write(
            WriteSpec(
                cmd = cmd,
                readCmd = cmd,
                preflight = { cur ->
                    if (cur.optString("wifiMode", "0") == "1") {
                        RouterResult.BadResponse("Advanced Wi-Fi settings are read-only while operating in client/station mode")
                    } else null
                },
                buildPayload = { cur ->
                    expectedCountry = config.countryCode.ifBlank { cur.optString("countryCode", "") }
                    expectedWorkMode = config.wifiWorkMode.ifBlank { cur.optString("wifiWorkMode", "") }
                    buildMap {
                        put("wifiOpen", openFlag)
                        put("wifiwmm", wmmFlag)
                        put("txPower", config.txPower)
                        put("countryCode", expectedCountry)
                        put("channel", config.channel)
                        put("wifiWorkMode", expectedWorkMode)
                        put("bandWidth", effectiveBw)
                        put("maxNum", config.maxNum.toString())
                        put("connectNum", config.connectNum.toString())
                        put("eliminateNum", config.eliminateNum.toString())
                        put("performance", perfFlag)
                        if (band == WifiBand.BAND_5G) {
                            put("dfsSwitch", dfsFlag)
                        }
                    }
                },
                verify = { readBack ->
                    val countryOk = expectedCountry.isBlank() ||
                        readBack.optString("countryCode", "") == expectedCountry
                    val workModeOk = expectedWorkMode.isBlank() ||
                        readBack.optString("wifiWorkMode", "") == expectedWorkMode
                    val dfsOk = band != WifiBand.BAND_5G ||
                        !readBack.has("dfsSwitch") ||
                        readBack.optString("dfsSwitch", "") == dfsFlag
                    readBack.optString("bandWidth", "") == effectiveBw &&
                        readBack.optString("maxNum", "") == config.maxNum.toString() &&
                        readBack.optString("wifiOpen", "") == openFlag &&
                        readBack.optString("channel", "") == config.channel &&
                        readBack.optString("txPower", "") == config.txPower &&
                        readBack.optString("connectNum", "").toIntOrNull() == config.connectNum &&
                        readBack.optString("eliminateNum", "").toIntOrNull() == config.eliminateNum &&
                        readBack.optString("wifiwmm", "") == wmmFlag &&
                        readBack.optString("performance", "") == perfFlag &&
                        countryOk &&
                        workModeOk &&
                        dfsOk
                },
                parseResult = { readBack -> parseWifiAdvanced(band, readBack) },
                writeTimeoutSeconds = 20L,
                verifyRetries = 6,
                verifyDelayMs = 1500L,
                allowEmptyWriteReply = true
            )
        )
        if (writeRes is RouterResult.Ok) {
            if (band == WifiBand.BAND_24G) _adv24g.value = writeRes.data else _adv5g.value = writeRes.data
        }
        return writeRes
    }

    /** Loads legacy/coverage TX power (`cmd 411`, shown when `aeraId == "NG0131"`). */
    fun loadWifiPower411(): RouterResult<WifiPower411Config> {
        val res = session.execute(cmd = 411, method = "GET", timeoutSeconds = 5L)
        return when (res) {
            is RouterResult.Ok -> {
                val cfg = WifiPower411Config(
                    txPower24g = res.data.optString("txPower", "50").ifBlank { "50" },
                    txPower5g = res.data.optString("txPower5g", res.data.optString("txPower", "50")).ifBlank { "50" }
                )
                _power411.value = cfg
                RouterResult.Ok(cfg)
            }
            is RouterResult.NotLoggedIn -> res
            is RouterResult.LimitedAccess -> res
            is RouterResult.Unreachable -> res
            is RouterResult.BadResponse -> res
        }
    }

    /** Saves TX power level (`"15"` Short / `"50"` Medium / `"100"` Long) on `cmd 411`. */
    suspend fun saveWifiPower411(txPower: String): RouterResult<WifiPower411Config> {
        if (txPower !in setOf("15", "50", "100")) {
            return RouterResult.BadResponse("Invalid TX power option: $txPower")
        }
        when (val ready = preflightWifiReady()) {
            is RouterResult.Ok -> Unit
            is RouterResult.NotLoggedIn -> return ready
            is RouterResult.LimitedAccess -> return ready
            is RouterResult.Unreachable -> return ready
            is RouterResult.BadResponse -> return ready
        }
        val writeRes = writer.write(
            WriteSpec(
                cmd = 411,
                readCmd = 411,
                skipPreRead = true,
                buildPayload = {
                    mapOf("txPower" to txPower, "txPower5g" to txPower)
                },
                verify = { readBack ->
                    readBack.optString("txPower", "") == txPower &&
                        (!readBack.has("txPower5g") || readBack.optString("txPower5g", "") == txPower)
                },
                parseResult = { readBack ->
                    WifiPower411Config(
                        txPower24g = readBack.optString("txPower", txPower),
                        txPower5g = readBack.optString("txPower5g", txPower)
                    )
                },
                writeTimeoutSeconds = 20L,
                verifyRetries = 5,
                verifyDelayMs = 1500L,
                allowEmptyWriteReply = true
            )
        )
        if (writeRes is RouterResult.Ok) {
            _power411.value = writeRes.data
        }
        return writeRes
    }

    private fun parseWifiAdvanced(band: WifiBand, json: JSONObject): WifiAdvancedBandConfig {
        val limitKey = if (band == WifiBand.BAND_24G) "maxNum24Limit" else "maxNumLimit"
        val limit = json.optString(limitKey, "32").toIntOrNull()?.coerceIn(1, 128) ?: 32
        val maxNum = (json.optString("maxNum", "32").toIntOrNull() ?: 32).coerceIn(1, limit)
        val bw = json.optString("bandWidth", "0").ifBlank { "0" }
        val dfs = if (band == WifiBand.BAND_5G) {
            bw == "4" || json.optString("dfsSwitch", "1") == "0"
        } else {
            false
        }
        return WifiAdvancedBandConfig(
            wifiOpen = json.optString("wifiOpen", "1") == "1",
            clientStaReadOnly = json.optString("wifiMode", "0") == "1",
            txPower = json.optString("txPower", "100").ifBlank { "100" },
            countryCode = json.optString("countryCode", ""),
            channel = json.optString("channel", "auto").ifBlank { "auto" },
            wifiWorkMode = json.optString("wifiWorkMode", ""),
            bandWidth = bw,
            maxNum = maxNum,
            maxNumLimit = limit,
            connectNum = json.optString("connectNum", "0").toIntOrNull()?.coerceIn(-99, 0) ?: 0,
            eliminateNum = json.optString("eliminateNum", "0").toIntOrNull()?.coerceIn(-99, 0) ?: 0,
            wifiWmm = json.optString("wifiwmm", "1") == "1",
            performance = json.optString("performance", "0") == "1",
            dfsSwitch = dfs
        )
    }

}

/** `cmd 417` readiness rule per model; see [WifiRepository.preflightWifiReady]. */
internal fun isWifiReady(wifiStatus: String, model: RouterModel): Boolean {
    val status = wifiStatus.trim()
    return if (model.requiresWifiReadyFlag) status == "1" else status != "0"
}
