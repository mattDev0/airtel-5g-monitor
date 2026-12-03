package com.airtel.monitor.data.repository

import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.RouterSettings
import com.airtel.monitor.core.network.RouterTransport
import com.airtel.monitor.core.network.SettingsWriter
import com.airtel.monitor.data.dto.encodeBase64Utf8
import com.airtel.monitor.data.model.RouterFeatureFlags
import com.airtel.monitor.data.model.StaticDhcpLease
import com.airtel.monitor.data.model.WifiAdvancedBandConfig
import com.airtel.monitor.data.repository.WifiRepository.WifiBand
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase71SchemasAndReposTest {

    private class FakeTransport : RouterTransport {
        val sent = mutableListOf<JSONObject>()
        val handlers = mutableMapOf<String, (JSONObject) -> String>()
        private var tokenSeq = 0

        init {
            on(232) { """{"success":true,"token":"CHALLENGE"}""" }
            on(100) { """{"success":true,"sessionId":"SID","level":"2"}""" }
            on(233) { """{"success":true,"token":"TOK-${++tokenSeq}"}""" }
            on(20) { """{"success":true}""" }
            on(417) { """{"success":true,"wifiStatus":"1"}""" }
        }

        fun on(cmd: Int, method: String? = null, handler: (JSONObject) -> String) {
            handlers[if (method == null) "$cmd" else "$cmd:$method"] = handler
        }

        override fun post(url: String, body: String, timeoutSeconds: Long): String {
            val req = JSONObject(body)
            sent.add(req)
            val key = "${req.getInt("cmd")}:${req.optString("method")}"
            val handler = handlers[key] ?: handlers["${req.getInt("cmd")}"]
            return handler?.invoke(req) ?: """{"success":true}"""
        }

        fun posts(cmd: Int): List<JSONObject> =
            sent.filter { it.getInt("cmd") == cmd && it.optString("method") == "POST" }
    }

    private val settings = object : RouterSettings {
        override val routerHost = "192.168.1.1"
        override val username = "admin"
        override val password = "Password!1"
    }

    private lateinit var transport: FakeTransport
    private lateinit var session: RouterSession
    private lateinit var writer: SettingsWriter

    @Before
    fun setUp() {
        transport = FakeTransport()
        session = RouterSession(settings, transport)
        writer = SettingsWriter(session, delayFn = {})
    }

    @Test
    fun `Batch A - USSD session send, decode UTF-16BE, cancel, and timeout error`() = runTest {
        val ussdRepo = UssdRepository(session, writer)
        transport.on(350, "GET") {
            """{"success":true,"message":"00480069","need_reply":"1"}"""
        }
        val res = ussdRepo.sendUssd("*123#")
        assertTrue(res is RouterResult.Ok)
        val ok = (res as RouterResult.Ok).data
        assertEquals("Hi", ok.text)
        assertTrue(ok.needReply)
        assertEquals("0", transport.posts(350).single().getString("subcmd"))
        assertEquals("*123#", transport.posts(350).single().getString("ussd_code"))

        val cancelRes = ussdRepo.cancelSession()
        assertTrue(cancelRes is RouterResult.Ok && cancelRes.data.cancelled)
        assertEquals("1", transport.posts(350).last().getString("subcmd"))

        transport.on(350, "POST") { """{"success":false,"message":"507"}""" }
        val timeoutRes = ussdRepo.sendUssd("*123#")
        assertTrue(timeoutRes is RouterResult.BadResponse)
    }

    @Test
    fun `Batch A - Mobile networkMode PLMN lock guard and traffic quota`() = runTest {
        val mobileRepo = MobileRepository(session, writer)

        val lockedFlags = RouterFeatureFlags(isLoaded = true, lockPlmnFlag = true)
        val blocked = mobileRepo.setNetworkMode("1C", lockedFlags)
        assertTrue(blocked is RouterResult.BadResponse)
        assertTrue(transport.posts(256).isEmpty())

        var traffic = JSONObject("""{"success":true,"limitSwitch":"0","limitSize":"0","flow_limit_unit":"1","startDate":"1","dl_mon_flow":"2","ul_mon_flow":"10"}""")
        transport.on(337, "GET") { traffic.toString() }
        transport.on(337, "POST") { req ->
            if (req.has("statisticsReset")) {
                if (req.has("usedFlow")) {
                    traffic.put("ul_mon_flow", req.getString("usedFlow"))
                    traffic.put("dl_mon_flow", "0")
                } else {
                    traffic.put("ul_mon_flow", "0")
                    traffic.put("dl_mon_flow", "0")
                }
            } else {
                traffic.put("limitSwitch", req.getString("limitSwitch"))
                traffic.put("limitSize", req.getString("limitSize"))
                traffic.put("flow_limit_unit", req.getString("flow_limit_unit"))
                traffic.put("startDate", req.getString("startDate"))
            }
            """{"success":true}"""
        }
        val quotaRes = mobileRepo.saveTrafficLimit(true, "500", "1", 5)
        assertTrue(quotaRes is RouterResult.Ok)
        assertEquals(10.0, (quotaRes as RouterResult.Ok).data.dlMonthMb, 0.01)
        assertEquals(2.0, quotaRes.data.ulMonthMb, 0.01)

        val calRes = mobileRepo.calibrateTrafficStatistics(12.5)
        assertTrue(calRes is RouterResult.Ok)
        val calPost = transport.posts(337).last()
        assertEquals("1", calPost.getString("statisticsReset"))
        assertEquals("12.5", calPost.getString("usedFlow"))

        val clearRes = mobileRepo.clearTrafficStatistics()
        assertTrue(clearRes is RouterResult.Ok)
        val clearPost = transport.posts(337).last()
        assertEquals("1", clearPost.getString("statisticsReset"))
        assertFalse(clearPost.has("usedFlow"))
    }

    @Test
    fun `Batch B - Static DHCP leases sync ip-mac binding`() = runTest {
        val lanRepo = LanRepository(session, writer)
        var leaseArr = JSONArray()
        var bindArr = JSONArray()
        transport.on(115, "GET") { JSONObject().put("success", true).put("datas", leaseArr).toString() }
        transport.on(115, "POST") { req -> leaseArr = req.getJSONArray("datas"); """{"success":true}""" }
        transport.on(24, "GET") { JSONObject().put("success", true).put("datas", bindArr).toString() }
        transport.on(24, "POST") { req -> bindArr = req.getJSONArray("datas"); """{"success":true}""" }

        val leaseRes = lanRepo.saveStaticLeases(
            listOf(StaticDhcpLease("192.168.1.50", "aa-bb-cc-dd-ee-ff")),
            syncIpMacBinding = true
        )
        assertTrue(leaseRes is RouterResult.Ok)
        assertEquals("AA:BB:CC:DD:EE:FF", (leaseRes as RouterResult.Ok).data.single().mac)
        assertEquals(1, transport.posts(24).size)
        assertEquals(1, transport.posts(20).size)
    }

    @Test
    fun `Batch C - Wi-Fi STA guard, DFS bandwidth clamp, and TX power`() = runTest {
        val wifiRepo = WifiRepository(session, writer)

        transport.on(417, "GET") { """{"success":true,"wifiStatus":"1"}""" }

        // STA read-only guard and 5G DFS=false clamping bandWidth="4" to "3"
        val staRejected = wifiRepo.saveWifiAdvanced(
            WifiBand.BAND_5G,
            WifiAdvancedBandConfig(clientStaReadOnly = true)
        )
        assertTrue(staRejected is RouterResult.BadResponse)

        var adv5 = JSONObject().put("success", true).put("wifiOpen", "1").put("bandWidth", "0").put("maxNum", "32")
        transport.on(231, "GET") { adv5.toString() }
        transport.on(231, "POST") { req ->
            adv5.put("bandWidth", req.getString("bandWidth"))
            adv5.put("maxNum", req.getString("maxNum"))
            adv5.put("wifiOpen", req.getString("wifiOpen"))
            adv5.put("channel", req.getString("channel"))
            adv5.put("txPower", req.getString("txPower"))
            adv5.put("connectNum", req.getString("connectNum"))
            adv5.put("eliminateNum", req.getString("eliminateNum"))
            adv5.put("wifiwmm", req.getString("wifiwmm"))
            adv5.put("performance", req.getString("performance"))
            if (req.has("countryCode")) adv5.put("countryCode", req.getString("countryCode"))
            if (req.has("wifiWorkMode")) adv5.put("wifiWorkMode", req.getString("wifiWorkMode"))
            if (req.has("dfsSwitch")) adv5.put("dfsSwitch", req.getString("dfsSwitch"))
            """{"success":true}"""
        }
        val advOk = wifiRepo.saveWifiAdvanced(
            WifiBand.BAND_5G,
            WifiAdvancedBandConfig(wifiOpen = true, bandWidth = "4", dfsSwitch = false, maxNum = 16)
        )
        assertTrue(advOk is RouterResult.Ok)
        assertEquals("3", transport.posts(231).single().getString("bandWidth"))

        // TX Power 411
        var pwr411 = JSONObject().put("success", true).put("txPower", "50").put("txPower5g", "50")
        transport.on(411, "GET") { pwr411.toString() }
        transport.on(411, "POST") { req ->
            pwr411.put("txPower", req.getString("txPower"))
            pwr411.put("txPower5g", req.getString("txPower5g"))
            """{"success":true}"""
        }
        assertTrue(wifiRepo.saveWifiPower411("15") is RouterResult.Ok)
    }
}
