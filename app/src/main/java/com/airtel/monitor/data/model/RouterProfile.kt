package com.airtel.monitor.data.model

import org.json.JSONArray
import org.json.JSONObject

/** Mobile operator behind a router, detected from `cmd 80` (`PLMN`, `user_web_theme`). */
enum class RouterOperator(val displayName: String, val brandTitle: String, val routerName: String) {
    AIRTEL("Airtel", "Airtel 5G", "Airtel router"),
    MTN("MTN", "MTN 5G", "MTN router"),
    UNKNOWN("Router", "5G Router", "router");

    companion object {
        fun fromCmd80(plmn: String, webTheme: String, webLogoPath: String = ""): RouterOperator {
            val theme = webTheme.lowercase()
            val logo = webLogoPath.lowercase()
            return when {
                plmn.startsWith("62130") || theme.contains("mtn") || logo.contains("mtn") -> MTN
                plmn.startsWith("62120") || theme.contains("airtel") || logo.contains("airtel") -> AIRTEL
                else -> UNKNOWN
            }
        }

        fun fromName(name: String?): RouterOperator =
            entries.firstOrNull { it.name == name } ?: UNKNOWN
    }
}

/**
 * ZLT hardware family. Firmware quirks are keyed by this; [UNKNOWN] keeps the original X17M behaviour
 * so a router that hasn't reported its model yet acts exactly as before.
 */
enum class RouterModel(val displayName: String) {
    X17M("ZLT X17M"),
    /** MTN outdoor unit (with a ZLT W154R PLUS indoor unit); web login is `admin`, which can't use locks. */
    X17U("ZLT X17U"),
    X20("ZLT X20"),
    UNKNOWN("");

    /**
     * X17M swaps `cmd 337`'s per-direction monthly fields (see `parseMonthlyUsage`). The X20 and X17U
     * report them the right way round (X17U `dl_mon_flow` matches `cmd 205` `flow_dl`).
     */
    val swapsMonthlyDirections: Boolean get() = this == X17M || this == UNKNOWN

    /** X17M reports `cmd 417` `wifiStatus == "1"` when ready; the X20 leaves it empty. */
    val requiresWifiReadyFlag: Boolean get() = this != X20

    /**
     * X20 WAN byte counters (cmd 18 / 133) don't count mobile data; speed comes from cmd 205
     * `flow_dl`/`flow_ul` instead (see `FlowRateWindow`).
     */
    val speedFromFlowCounters: Boolean get() = this == X20

    /** X20 firmware answers `cmd 504` (ALG) with "Parameters of the CMD can't identify". */
    val supportsAlg: Boolean get() = this != X20

    /** X17U's indoor unit (ZLT W154R PLUS) caps 5 GHz Wi-Fi channel width at 80 MHz (no 160 MHz). */
    val supports160Mhz5g: Boolean get() = this != X17U

    /**
     * Vue-UI firmware (MTN X17U / X20) reads ping/traceroute output via `cmd 204` with `url: "1"` / `"2"`
     * instead of `/tmp/tzwww/pingrt` / `/tmp/tzwww/tracepathrt`.
     */
    val usesNumericDiagUrl: Boolean get() = this == X17U || this == X20

    companion object {
        fun fromDeviceName(raw: String?): RouterModel {
            val name = raw.orEmpty().uppercase()
            return when {
                name.contains("X20") -> X20
                name.contains("X17U") || name.contains("W154") -> X17U
                name.contains("X17") || name.contains("W304") -> X17M
                else -> UNKNOWN
            }
        }

        fun fromName(name: String?): RouterModel =
            entries.firstOrNull { it.name == name } ?: UNKNOWN

        /** Whether a saved router of model [saved] can be the router that reported [live]. */
        fun compatible(saved: RouterModel, live: RouterModel): Boolean =
            saved == UNKNOWN || live == UNKNOWN || saved == live
    }
}

/** One saved router login. The password is never held here in plain text. */
data class RouterProfile(
    val id: String,
    val operator: RouterOperator = RouterOperator.UNKNOWN,
    val model: RouterModel = RouterModel.UNKNOWN,
    val host: String,
    val username: String,
    val encryptedPassword: String = "",
    val hasPassword: Boolean = false
) {
    /** "MTN · ZLT X20", "Airtel", or the host when nothing has been detected yet. */
    val label: String
        get() = when {
            operator == RouterOperator.UNKNOWN && model == RouterModel.UNKNOWN -> host
            model == RouterModel.UNKNOWN -> operator.displayName
            operator == RouterOperator.UNKNOWN -> model.displayName
            else -> "${operator.displayName} · ${model.displayName}"
        }
}

/** Pure helpers for storing and editing the profile list; kept free of Android types for unit tests. */
object RouterProfiles {
    /** Id given to the profile migrated from the pre-profiles single router, so its stored data keeps its keys. */
    const val LEGACY_ID = "default"

    fun encode(profiles: List<RouterProfile>): String {
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("operator", p.operator.name)
                    .put("model", p.model.name)
                    .put("host", p.host)
                    .put("username", p.username)
                    .put("encPassword", p.encryptedPassword)
                    .put("hasPassword", p.hasPassword)
            )
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<RouterProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val host = o.optString("host", "").trim()
                    if (id.isEmpty() || host.isEmpty()) continue
                    add(
                        RouterProfile(
                            id = id,
                            operator = RouterOperator.fromName(o.optString("operator", "")),
                            model = RouterModel.fromName(o.optString("model", "")),
                            host = host,
                            username = o.optString("username", "").trim(),
                            encryptedPassword = o.optString("encPassword", ""),
                            hasPassword = o.optBoolean("hasPassword", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Where a login saved from onboarding goes: the profile with the same host, else the active profile
     * if it was never set up, else a new profile. Returns the updated list and the id to make active.
     */
    fun upsertLogin(
        profiles: List<RouterProfile>,
        activeId: String,
        activeIsSetUp: Boolean,
        host: String,
        username: String,
        encryptedPassword: String,
        model: RouterModel = RouterModel.UNKNOWN,
        newId: () -> String
    ): Pair<List<RouterProfile>, String> {
        // Two routers can share a gateway IP (both MTN units use 192.168.0.1), so a known, different model
        // at the same host is a new router rather than a password change.
        val sameHost = profiles.firstOrNull {
            it.host.equals(host, ignoreCase = true) && RouterModel.compatible(it.model, model)
        }
        val targetId = when {
            sameHost != null -> sameHost.id
            !activeIsSetUp && profiles.any { it.id == activeId } -> activeId
            else -> null
        }
        if (targetId != null) {
            val updated = profiles.map { p ->
                if (p.id != targetId) p
                else {
                    val hostChanged = !p.host.equals(host, ignoreCase = true)
                    p.copy(
                        host = host,
                        username = username,
                        encryptedPassword = encryptedPassword,
                        hasPassword = true,
                        // A different host is a different router: forget what was detected before.
                        operator = if (hostChanged) RouterOperator.UNKNOWN else p.operator,
                        model = when {
                            model != RouterModel.UNKNOWN -> model
                            hostChanged -> RouterModel.UNKNOWN
                            else -> p.model
                        }
                    )
                }
            }
            return updated to targetId
        }
        val id = newId()
        return (profiles + RouterProfile(
            id = id,
            host = host,
            username = username,
            encryptedPassword = encryptedPassword,
            hasPassword = true,
            model = model
        )) to id
    }
}
