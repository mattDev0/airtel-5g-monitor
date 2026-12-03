package com.airtel.monitor.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress

data class WifiGatewayInfo(
    val isWifiConnected: Boolean,
    val gatewayIp: String?
)

/**
 * Inspects Android ConnectivityManager state to locate the active Wi-Fi default gateway
 * and verify whether background checks are running on the router's Wi-Fi network.
 */
object GatewayDetector {

    fun detect(context: Context): WifiGatewayInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return WifiGatewayInfo(isWifiConnected = false, gatewayIp = null)

        // Prefer the underlying non-VPN Wi-Fi network so active VPN tunnels don't hide wlan0's gateway.
        @Suppress("DEPRECATION")
        val nonVpnWifi = cm.allNetworks.firstOrNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
        val activeNetwork = cm.activeNetwork
        val activeCaps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val wifiNetwork = nonVpnWifi ?: activeNetwork?.takeIf {
            activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } ?: return WifiGatewayInfo(isWifiConnected = false, gatewayIp = null)

        val linkProps = cm.getLinkProperties(wifiNetwork)
            ?: return WifiGatewayInfo(isWifiConnected = true, gatewayIp = null)
        val routeGateways = linkProps.routes
            .filter { it.isDefaultRoute }
            .mapNotNull { it.gateway }
        val dhcpServer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            linkProps.dhcpServerAddress
        } else {
            null
        }
        return WifiGatewayInfo(
            isWifiConnected = true,
            gatewayIp = extractGatewayIpv4(routeGateways, dhcpServer)
        )
    }

    fun extractGatewayIpv4(
        routeGateways: List<InetAddress>,
        dhcpServer: InetAddress?
    ): String? {
        val candidates = routeGateways + listOfNotNull(dhcpServer)
        return candidates
            .filterIsInstance<Inet4Address>()
            .mapNotNull { addr -> addr.hostAddress?.trim() }
            .firstOrNull { ip ->
                ip.isNotEmpty() && ip != "0.0.0.0" && !ip.startsWith("127.")
            }
    }

    fun isOnExpectedRouterWifi(
        wifiConnected: Boolean,
        gatewayIp: String?,
        configuredHost: String
    ): Boolean {
        if (!wifiConnected) return false
        val cleanHost = configuredHost.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
            .substringBefore(':')
        if (gatewayIp.isNullOrBlank() || cleanHost.isEmpty()) return true
        if (gatewayIp == cleanHost) return true
        val gwPrefix = ipv4Prefix24(gatewayIp)
        val hostPrefix = ipv4Prefix24(cleanHost)
        if (gwPrefix != null && hostPrefix != null) {
            return gwPrefix == hostPrefix
        }
        return true
    }

    private fun ipv4Prefix24(ip: String): String? {
        val parts = ip.split(".")
        if (parts.size != 4) return null
        if (parts.any { it.toIntOrNull() !in 0..255 }) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}"
    }
}
