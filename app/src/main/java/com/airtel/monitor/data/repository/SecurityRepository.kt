package com.airtel.monitor.data.repository


import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.SettingsWriter
import com.airtel.monitor.core.network.WriteSpec
import com.airtel.monitor.core.network.map
import com.airtel.monitor.core.util.Phase71Validators
import com.airtel.monitor.data.model.MacFilterRule
import com.airtel.monitor.data.model.MacFilterSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Security & firewall settings repository:
 * - `cmd 367` (`FW_SWITCH_SETTING`): firewall on/off + level (`low`/`medium`/`high`)
 * - `cmd 504` (`ALG_SETTING`): 7 ALG protocol toggles
 * - `cmd 23` + `cmd 28` + `cmd 30` + `cmd 20`: MAC filtering & default filter policy
 */
class SecurityRepository(
    private val session: RouterSession,
    private val writer: SettingsWriter
) {
    private val _macFilter = MutableStateFlow(MacFilterSnapshot())
    val macFilter: StateFlow<MacFilterSnapshot> = _macFilter.asStateFlow()

    fun reset() {
        _macFilter.value = MacFilterSnapshot()
    }

    /** Loads MAC filter rules (`cmd 23`) and default policy (`cmd 28` / `cmd 30`). */
    fun loadMacFilter(): RouterResult<MacFilterSnapshot> {
        val rulesRes = session.execute(cmd = 23, method = "GET", extra = mapOf("getfun" to true))
        val rulesJson = when (rulesRes) {
            is RouterResult.Ok -> rulesRes.data
            is RouterResult.NotLoggedIn -> return rulesRes
            is RouterResult.LimitedAccess -> return rulesRes
            is RouterResult.Unreachable -> return rulesRes
            is RouterResult.BadResponse -> return rulesRes
        }
        val def28 = session.execute(cmd = 28, method = "GET").getOrNull()
        val has28 = (def28?.optJSONArray("datas")?.length() ?: 0) > 0
        val def30 = if (!has28) session.execute(cmd = 30, method = "GET").getOrNull() else null
        val defJson = if (has28) def28 else def30
        val acceptV4 = parseAcceptAll(defJson, index = 0, defaultVal = true)
        val acceptV6 = parseAcceptAll(defJson, index = 1, defaultVal = acceptV4)
        val snapshot = MacFilterSnapshot(
            rules = parseMacRules(rulesJson, defaultEnableLink = !acceptV4),
            acceptAllIpv4 = acceptV4,
            acceptAllIpv6 = acceptV6
        )
        _macFilter.value = snapshot
        return RouterResult.Ok(snapshot)
    }

    /** Saves MAC filter table (`cmd 23`) and commits via `cmd 20`. */
    suspend fun saveMacFilterRules(
        rules: List<MacFilterRule>,
        acceptAllOverride: Boolean? = null
    ): RouterResult<MacFilterSnapshot> {
        if (rules.size > 32) {
            return RouterResult.BadResponse("Maximum 32 MAC filter rules allowed")
        }
        val effectiveAcceptV4 = acceptAllOverride ?: _macFilter.value.acceptAllIpv4
        val effectiveAcceptV6 = acceptAllOverride ?: _macFilter.value.acceptAllIpv6
        val seenKeys = HashSet<Pair<String, String>>()
        val normalized = ArrayList<MacFilterRule>(rules.size)
        for (rule in rules) {
            Phase71Validators.validateUnicastMac(rule.mac)?.let { return RouterResult.BadResponse(it) }
            val mac = Phase71Validators.normalizeMac(rule.mac)
                ?: return RouterResult.BadResponse("Invalid MAC address: ${rule.mac}")
            val ippro = rule.ippro.uppercase().let { if (it == "IPV6") "IPV6" else "IPV4" }
            if (!seenKeys.add(mac to ippro)) {
                return RouterResult.BadResponse("Duplicate MAC filter rule for $mac ($ippro)")
            }
            val ruleAcceptAll = if (ippro == "IPV6") effectiveAcceptV6 else effectiveAcceptV4
            normalized.add(
                MacFilterRule(
                    mac = mac,
                    remark = rule.remark.trim().take(32),
                    ippro = ippro,
                    enableRule = rule.enableRule,
                    enableLink = if (acceptAllOverride != null) !ruleAcceptAll else rule.enableLink
                )
            )
        }
        val arr = JSONArray()
        normalized.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("enableRule", r.enableRule)
                    put("enableLink", r.enableLink)
                    put("remark", r.remark)
                    put("ippro", r.ippro)
                    put("mac", r.mac)
                }
            )
        }
        val expectedTriples = normalized.map { Triple(it.mac, it.ippro, it.enableRule) }.toSet()
        val writeRes = writer.write(
            WriteSpec(
                cmd = 23,
                readCmd = 23,
                readExtra = mapOf("getfun" to true),
                buildPayload = { mapOf("success" to true, "datas" to arr) },
                verify = { readBack ->
                    parseMacRules(readBack, defaultEnableLink = !effectiveAcceptV4)
                        .map { Triple(it.mac, it.ippro, it.enableRule) }
                        .toSet() == expectedTriples
                },
                parseResult = { readBack -> parseMacRules(readBack, defaultEnableLink = !effectiveAcceptV4) },
                verifyRetries = 3,
                verifyDelayMs = 400L
            )
        )
        if (writeRes !is RouterResult.Ok) {
            @Suppress("UNCHECKED_CAST")
            return writeRes as RouterResult<MacFilterSnapshot>
        }
        val applyRes = writer.applyFilter()
        if (applyRes !is RouterResult.Ok) {
            @Suppress("UNCHECKED_CAST")
            return applyRes as RouterResult<MacFilterSnapshot>
        }
        val next = _macFilter.value.copy(
            rules = writeRes.data,
            acceptAllIpv4 = effectiveAcceptV4,
            acceptAllIpv6 = effectiveAcceptV6
        )
        _macFilter.value = next
        return RouterResult.Ok(next)
    }

    private fun parseAcceptAll(json: JSONObject?, index: Int, defaultVal: Boolean): Boolean {
        val arr = json?.optJSONArray("datas") ?: return defaultVal
        val obj = arr.optJSONObject(index) ?: arr.optJSONObject(0) ?: return defaultVal
        val raw = obj.opt("acceptAll") ?: return defaultVal
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("true", ignoreCase = true) || raw == "1"
            else -> defaultVal
        }
    }

    private fun parseMacRules(json: JSONObject, defaultEnableLink: Boolean): List<MacFilterRule> {
        val arr = json.optJSONArray("datas") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawMac = obj.optString("mac", "").trim()
                val normMac = Phase71Validators.normalizeMac(rawMac) ?: rawMac
                if (normMac.isNotEmpty()) {
                    add(
                        MacFilterRule(
                            mac = normMac,
                            remark = obj.optString("remark", "").trim(),
                            ippro = obj.optString("ippro", "IPV4").ifBlank { "IPV4" },
                            enableRule = obj.optBoolean("enableRule", true),
                            enableLink = obj.optBoolean("enableLink", defaultEnableLink)
                        )
                    )
                }
            }
        }
    }

}
