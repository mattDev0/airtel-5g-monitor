package com.airtel.monitor.core.network

import com.airtel.monitor.data.model.RouterModel
import org.json.JSONObject

/**
 * Asks a router which model it is without logging in. ZLT firmware answers `cmd 80` (INIT_PAGE) and
 * `cmd 113` before login with `real_device` / `board_type`, which tells apart two routers that share a
 * gateway IP (the MTN X20 and X17U both use 192.168.0.1). Read-only; never sends credentials.
 */
class RouterIdentityProbe(private val transport: RouterTransport) {

    fun identify(host: String): RouterModel {
        val clean = RouterProfileResolver.cleanHost(host)
        if (clean.isEmpty()) return RouterModel.UNKNOWN
        for (cmd in listOf(80, 113)) {
            val model = runCatching { modelFrom(query(clean, cmd)) }.getOrDefault(RouterModel.UNKNOWN)
            if (model != RouterModel.UNKNOWN) return model
        }
        return RouterModel.UNKNOWN
    }

    private fun query(host: String, cmd: Int): JSONObject {
        val body = JSONObject().put("cmd", cmd).put("method", "GET").put("sessionId", "").toString()
        return JSONObject(transport.post("http://$host/cgi-bin/http.cgi", body, 3))
    }

    companion object {
        internal fun modelFrom(reply: JSONObject): RouterModel {
            if (reply.optString("message", "") == "NO_AUTH") return RouterModel.UNKNOWN
            val name = listOf("real_device", "REAL_DEVICE_5G", "board_type", "idu_dev_type")
                .map { reply.optString(it, "").trim() }
                .firstOrNull { it.isNotEmpty() }
            return RouterModel.fromDeviceName(name)
        }
    }
}
