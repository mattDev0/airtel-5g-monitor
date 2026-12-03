package com.airtel.monitor.data.model

import com.airtel.monitor.core.network.AliasLookup
import com.airtel.monitor.core.network.RouterIdentityProbe
import com.airtel.monitor.core.network.RouterProfileResolver
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.RouterSettings
import com.airtel.monitor.core.network.RouterTransport
import com.airtel.monitor.data.dto.parseMonthlyUsage
import com.airtel.monitor.data.repository.StatusRepository
import com.airtel.monitor.data.repository.SystemRepository
import com.airtel.monitor.data.repository.WifiRepository.WifiBand
import com.airtel.monitor.ui.feature.settings.wifiWorkModeLabel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MTN outdoor unit ZLT X17U (with a W154R PLUS indoor unit) at the same 192.168.0.1 as the MTN X20. */
class X17uSupportTest {

    private fun fixture(name: String): JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("fixtures/$name")!!.bufferedReader().readText()
    )

    private val x20 = RouterProfile(id = "mtn1", operator = RouterOperator.MTN, model = RouterModel.X20,
        host = "192.168.0.1", username = "root", encryptedPassword = "enc-x20", hasPassword = true)
    private val x17u = RouterProfile(id = "mtn2", operator = RouterOperator.MTN, model = RouterModel.X17U,
        host = "192.168.0.1", username = "admin", encryptedPassword = "enc-x17u", hasPassword = true)
    private val airtel = RouterProfile(id = "default", operator = RouterOperator.AIRTEL, model = RouterModel.X17M,
        host = "192.168.1.1", username = "root", encryptedPassword = "enc-a", hasPassword = true)

    // --- detection and quirks ---

    @Test
    fun `X17U cmd 80 is detected as MTN ZLT X17U, not the Airtel X17M`() {
        val flags = RouterFeatureFlags.fromJson80(fixture("x17u_80.json"))
        assertEquals(RouterModel.X17U, flags.model)
        assertEquals(RouterOperator.MTN, flags.operator)
        assertEquals(RouterModel.X17U, RouterModel.fromDeviceName("ZLT W154R PLUS"))
        assertEquals(RouterModel.X17M, RouterModel.fromDeviceName("ZLT X17M"))
    }

    @Test
    fun `X17U quirks keep live counters and the wifi ready flag but not the 337 swap`() {
        assertFalse(RouterModel.X17U.swapsMonthlyDirections)
        assertFalse(RouterModel.X17U.speedFromFlowCounters)
        assertTrue(RouterModel.X17U.requiresWifiReadyFlag)
        assertFalse(RouterModel.X17U.supports160Mhz5g)
        assertTrue(RouterModel.X17M.supports160Mhz5g)
        assertTrue(RouterModel.X20.supports160Mhz5g)
        assertTrue(RouterModel.X17M.swapsMonthlyDirections)
        assertTrue(RouterModel.UNKNOWN.swapsMonthlyDirections)
    }

    @Test
    fun `X17U operator falls back to web logo when PLMN is empty`() {
        val noSim = JSONObject(fixture("x17u_80.json").toString()).put("PLMN", "")
        val flags = RouterFeatureFlags.fromJson80(noSim)
        assertEquals(RouterModel.X17U, flags.model)
        assertEquals(RouterOperator.MTN, flags.operator)
    }

    @Test
    fun `X17U Wi-Fi standard codes map W154R PLUS modes accurately`() {
        assertEquals("802.11b/g/n", wifiWorkModeLabel(WifiBand.BAND_24G, "6", RouterModel.X17U))
        assertEquals("802.11g/n/ax", wifiWorkModeLabel(WifiBand.BAND_24G, "16", RouterModel.X17U))
        assertEquals("802.11n/ac/ax", wifiWorkModeLabel(WifiBand.BAND_5G, "17", RouterModel.X17U))
        assertEquals("802.11a/n/ac/ax", wifiWorkModeLabel(WifiBand.BAND_5G, "18", RouterModel.X17U))
        // X17M keeps its own mapping for mode 6.
        assertEquals("802.11n", wifiWorkModeLabel(WifiBand.BAND_24G, "6", RouterModel.X17M))
    }

    @Test
    fun `status repository stops re-polling 160 and 161 after LIMITED_ACCESS and clears state on reset`() {
        var lockReads = 0
        val transport = RouterTransport { _, body, _ ->
            val cmd = JSONObject(body).getInt("cmd")
            when (cmd) {
                232 -> """{"success":true,"token":"t"}"""
                100 -> """{"success":true,"sessionId":"s1","user_level":"3"}"""
                401 -> """{"success":true,"network_type_str":"5G NSA"}"""
                113 -> """{"success":true,"network_type_str":"5G NSA","signal_lvl":"4"}"""
                160, 161 -> { lockReads++; """{"success":false,"message":"LIMITED_ACCESS"}""" }
                else -> """{"success":true}"""
            }
        }
        val session = RouterSession(MutableSettings("192.168.0.1", "admin", "admin"), transport)
        val repo = StatusRepository(session, AliasLookup { _, fb -> fb }, routerModel = { RouterModel.X17U })

        assertTrue(repo.pollFast(forceSlow = true) is RouterResult.Ok)
        assertEquals(2, lockReads)
        assertTrue(repo.routerState.value != null)

        // Second slow poll skips 160/161 since this login doesn't have lock access.
        assertTrue(repo.pollFast(forceSlow = true) is RouterResult.Ok)
        assertEquals(2, lockReads)

        // Reset clears cached router state and re-enables lock probing for the next router.
        repo.resetState()
        assertNull(repo.routerState.value)
        assertTrue(repo.pollFast(forceSlow = true) is RouterResult.Ok)
        assertEquals(4, lockReads)
    }

    @Test
    fun `X17U ping, trace, and reboot send write token and read numeric cmd 204 diag URLs`() {
        val sent = mutableListOf<JSONObject>()
        var tokSeq = 0
        val transport = RouterTransport { _, body, _ ->
            val req = JSONObject(body)
            sent += req
            when (req.getInt("cmd")) {
                232 -> """{"success":true,"token":"ch"}"""
                100 -> """{"success":true,"sessionId":"s1"}"""
                233 -> """{"success":true,"token":"WT-${++tokSeq}"}"""
                204 -> when (req.optString("url")) {
                    "1" -> "PING 8.8.8.8 (8.8.8.8): 56 data bytes\n--- 8.8.8.8 ping statistics ---"
                    "2" -> "traceroute to 1.1.1.1, 30 hops max"
                    else -> """{"success":false,"message":"file not found"}"""
                }
                else -> """{"success":true}"""
            }
        }
        val session = RouterSession(MutableSettings("192.168.0.1", "admin", "admin"), transport)
        val sysX17u = SystemRepository(session, routerModel = { RouterModel.X17U })

        assertTrue(sysX17u.startPing("8.8.8.8", 4) is RouterResult.Ok)
        assertTrue(sysX17u.getPingOutput().contains("PING 8.8.8.8"))
        sysX17u.stopPing()
        assertTrue(sysX17u.startTrace("1.1.1.1") is RouterResult.Ok)
        assertTrue(sysX17u.getTraceOutput().startsWith("traceroute to 1.1.1.1"))
        sysX17u.stopTrace()
        assertTrue(sysX17u.reboot() is RouterResult.Ok)

        val posts = sent.filter { it.optString("method") == "POST" && it.getInt("cmd") in setOf(6, 168) }
        assertEquals(5, posts.size)
        assertTrue(posts.all { it.optString("token").startsWith("WT-") })

        val diagUrls = sent.filter { it.getInt("cmd") == 204 }.map { it.getString("url") }
        assertEquals(listOf("1", "2"), diagUrls)
        assertTrue(RouterModel.X20.usesNumericDiagUrl)
        assertFalse(RouterModel.X17M.usesNumericDiagUrl)
    }

    @Test
    fun `X17U monthly download stays download`() {
        val both = fixture("x17u_337_205.json")
        val usage = parseMonthlyUsage(
            both.getJSONObject("cmd205"), JSONObject(), both.getJSONObject("cmd337"),
            swapMonthlyDirections = RouterModel.X17U.swapsMonthlyDirections
        )
        assertEquals(1148.52, usage.dlMonthMb!!, 0.001)
        assertEquals(18.80, usage.ulMonthMb!!, 0.001)
    }

    @Test
    fun `identity probe reads the model from an unauthenticated reply`() {
        assertEquals(RouterModel.X17U, RouterIdentityProbe.modelFrom(fixture("x17u_80.json")))
        assertEquals(RouterModel.UNKNOWN, RouterIdentityProbe.modelFrom(JSONObject().put("message", "NO_AUTH")))
        val transport = RouterTransport { _, body, _ ->
            if (JSONObject(body).getInt("cmd") == 80) fixture("x17u_80.json").toString() else "{}"
        }
        assertEquals(RouterModel.X17U, RouterIdentityProbe(transport).identify("192.168.0.1"))
        val down = RouterTransport { _, _, _ -> throw java.io.IOException("offline") }
        assertEquals(RouterModel.UNKNOWN, RouterIdentityProbe(down).identify("192.168.0.1"))
    }

    // --- two routers on one IP ---

    @Test
    fun `routers sharing an IP are told apart by the model they report`() {
        val saved = listOf(airtel, x20, x17u)
        val candidates = RouterProfileResolver.candidates("192.168.0.1", saved)
        assertEquals(listOf("mtn1", "mtn2"), candidates.map { it.id })
        assertEquals("mtn2", RouterProfileResolver.pickByModel(candidates, RouterModel.X17U, "default")?.id)
        assertEquals("mtn1", RouterProfileResolver.pickByModel(candidates, RouterModel.X20, "mtn2")?.id)
        // Model unreadable: stay on whichever of them is active.
        assertEquals("mtn2", RouterProfileResolver.pickByModel(candidates, RouterModel.UNKNOWN, "mtn2")?.id)
    }

    @Test
    fun `a different model at a saved router's IP is a new router`() {
        val candidates = RouterProfileResolver.candidates("192.168.0.1", listOf(airtel, x20))
        assertNull(RouterProfileResolver.pickByModel(candidates, RouterModel.X17U, "mtn1"))
        val undetected = x20.copy(model = RouterModel.UNKNOWN)
        assertEquals("mtn1", RouterProfileResolver.pickByModel(listOf(undetected), RouterModel.X17U, null)?.id)
    }

    @Test
    fun `saving the X17U login next to the X20 adds a router instead of overwriting it`() {
        val (updated, activeId) = RouterProfiles.upsertLogin(
            profiles = listOf(airtel, x20),
            activeId = "mtn1",
            activeIsSetUp = true,
            host = "192.168.0.1",
            username = "admin",
            encryptedPassword = "enc-new",
            newId = { "new1" },
            model = RouterModel.X17U
        )
        assertEquals("new1", activeId)
        assertEquals(3, updated.size)
        assertEquals("enc-x20", updated.first { it.id == "mtn1" }.encryptedPassword)
        assertEquals(RouterModel.X17U, updated.first { it.id == "new1" }.model)

        // Re-saving the X17U updates its own profile.
        val (again, againId) = RouterProfiles.upsertLogin(updated, "new1", true, "192.168.0.1", "admin", "enc-2",
            newId = { "unused" }, model = RouterModel.X17U)
        assertEquals("new1", againId)
        assertEquals("enc-2", again.first { it.id == "new1" }.encryptedPassword)
        assertEquals(3, again.size)
    }

    // --- login replies ---

    private class FakeLoginTransport(var loginReply: String) : RouterTransport {
        var logins = 0
        override fun post(url: String, body: String, timeoutSeconds: Long): String {
            val cmd = JSONObject(body).getInt("cmd")
            return when (cmd) {
                232 -> """{"success":true,"token":"abc"}"""
                100 -> { logins++; loginReply }
                else -> """{"success":true,"cmd":$cmd}"""
            }
        }
    }

    private class MutableSettings(override var routerHost: String, override var username: String, override var password: String) : RouterSettings

    @Test
    fun `success true with login_fail is a wrong password, and login_fail2 explains the lock`() {
        assertEquals("Incorrect router username or password",
            RouterSession.loginFailure(JSONObject("""{"success":true,"login_times":"1","login_fail":"fail"}""")))
        assertTrue(RouterSession.loginFailure(JSONObject("""{"success":true,"login_times":"3","login_fail":"fail","login_time":"300"}"""))!!
            .contains("blocked for 300 s"))
        assertTrue(RouterSession.loginFailure(JSONObject("""{"success":true,"login_fail2":"fail","login_time":"86"}"""))!!
            .startsWith("Too many failed logins"))
        assertNull(RouterSession.loginFailure(JSONObject("""{"success":true,"sessionId":"s1","user_level":"3"}""")))
    }

    @Test
    fun `no login is sent while another router model answers at the saved address`() {
        val transport = FakeLoginTransport("""{"success":true,"sessionId":"s1"}""")
        var blocked: String? = "A ZLT X17U now answers at 192.168.0.1. Add it as a new router to sign in."
        val session = RouterSession(MutableSettings("192.168.0.1", "root", "pw"), transport, loginBlockReason = { blocked })

        val res = session.execute(113)
        assertTrue(res is RouterResult.NotLoggedIn)
        assertEquals(0, transport.logins)

        blocked = null
        assertTrue(session.execute(113) is RouterResult.Ok)
        assertEquals(1, transport.logins)
    }

    @Test
    fun `a rejected login is not retried with the same credentials until the cooldown ends`() {
        var now = 1_000_000L
        val transport = FakeLoginTransport("""{"success":true,"login_times":"1","login_fail":"fail"}""")
        val settings = MutableSettings("192.168.0.1", "root", "wrong")
        val session = RouterSession(settings, transport, clock = { now })

        assertTrue(session.execute(113) is RouterResult.NotLoggedIn)
        assertTrue(session.execute(113) is RouterResult.NotLoggedIn)
        assertEquals(1, transport.logins)

        // New credentials are tried at once.
        transport.loginReply = """{"success":true,"sessionId":"s1","user_level":"3"}"""
        settings.username = "admin"
        assertTrue(session.execute(113) is RouterResult.Ok)
        assertEquals(2, transport.logins)

        // After a fresh failure, the same credentials wait out the cooldown, then try again.
        session.resetSession()
        settings.password = "wrong2"
        transport.loginReply = """{"success":true,"login_fail":"fail"}"""
        session.execute(113)
        session.execute(113)
        assertEquals(3, transport.logins)
        now += 61_000
        session.execute(113)
        assertEquals(4, transport.logins)
    }
}
