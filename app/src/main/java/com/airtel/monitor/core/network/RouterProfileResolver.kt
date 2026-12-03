package com.airtel.monitor.core.network

import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.data.model.RouterProfile

/** Picks the saved router that owns the Wi-Fi network the phone is on. */
object RouterProfileResolver {

    /**
     * Exact host match first, then the same /24 (the router's LAN). Returns null when the gateway is
     * unknown or belongs to no saved router.
     */
    fun resolve(gatewayIp: String?, profiles: List<RouterProfile>): RouterProfile? {
        val gw = gatewayIp?.trim().orEmpty()
        if (gw.isEmpty()) return null
        profiles.firstOrNull { cleanHost(it.host) == gw }?.let { return it }
        val gwPrefix = ipv4Prefix24(gw) ?: return null
        return profiles.firstOrNull { ipv4Prefix24(cleanHost(it.host)) == gwPrefix }
    }

    /** Every saved router that could own [gatewayIp]: exact host matches, else same-/24 matches. */
    fun candidates(gatewayIp: String?, profiles: List<RouterProfile>): List<RouterProfile> {
        val gw = gatewayIp?.trim().orEmpty()
        if (gw.isEmpty()) return emptyList()
        val exact = profiles.filter { cleanHost(it.host) == gw }
        if (exact.isNotEmpty()) return exact
        val gwPrefix = ipv4Prefix24(gw) ?: return emptyList()
        return profiles.filter { ipv4Prefix24(cleanHost(it.host)) == gwPrefix }
    }

    /**
     * Picks among [candidates] using the model the router reported ([live]). When the model is unknown
     * the active router wins, then the first match. Returns null when the router reported a model that no
     * candidate can be, i.e. a different router now answers at this address.
     */
    fun pickByModel(candidates: List<RouterProfile>, live: RouterModel, activeId: String?): RouterProfile? {
        if (candidates.isEmpty()) return null
        if (live == RouterModel.UNKNOWN) {
            return candidates.firstOrNull { it.id == activeId } ?: candidates.first()
        }
        return candidates.firstOrNull { it.model == live }
            ?: candidates.firstOrNull { it.model == RouterModel.UNKNOWN }
    }

    fun cleanHost(raw: String): String = raw.trim()
        .removePrefix("http://")
        .removePrefix("https://")
        .substringBefore('/')
        .substringBefore(':')

    fun ipv4Prefix24(ip: String): String? {
        val parts = ip.split(".")
        if (parts.size != 4) return null
        if (parts.any { it.toIntOrNull() !in 0..255 }) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}"
    }
}
