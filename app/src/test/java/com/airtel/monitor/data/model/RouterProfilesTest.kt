package com.airtel.monitor.data.model

import com.airtel.monitor.core.network.AliasLookup
import com.airtel.monitor.core.network.RouterProfileResolver
import com.airtel.monitor.core.network.WifiGatewayInfo
import com.airtel.monitor.data.dto.parseDevices
import com.airtel.monitor.data.dto.parseMonthlyUsage
import com.airtel.monitor.data.local.profilePrefsName
import com.airtel.monitor.ui.feature.onboarding.preferredHost
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Router profiles and MTN ZLT X20 support. */
class RouterProfilesTest {

    private fun fixture(name: String): JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("fixtures/$name")!!.bufferedReader().readText()
    )

    private val airtel = RouterProfile(id = "default", operator = RouterOperator.AIRTEL, model = RouterModel.X17M,
        host = "192.168.1.1", username = "root", encryptedPassword = "enc-a", hasPassword = true)
    private val mtn = RouterProfile(id = "mtn1", operator = RouterOperator.MTN, model = RouterModel.X20,
        host = "192.168.0.1", username = "root", encryptedPassword = "enc-m", hasPassword = true)

    // --- detection ---

    @Test
    fun `X20 cmd 80 is detected as MTN ZLT X20`() {
        val flags = RouterFeatureFlags.fromJson80(fixture("x20_80.json"))
        assertEquals(RouterModel.X20, flags.model)
        assertEquals(RouterOperator.MTN, flags.operator)
        assertEquals("NG0131", flags.aeraId)
    }

    @Test
    fun `cmd 80 without device fields stays unknown so X17M behaviour is kept`() {
        val flags = RouterFeatureFlags.fromJson80(JSONObject().put("account_level", "2"))
        assertEquals(RouterModel.UNKNOWN, flags.model)
        assertEquals(RouterOperator.UNKNOWN, flags.operator)
        assertTrue(flags.model.swapsMonthlyDirections)
        assertTrue(flags.model.requiresWifiReadyFlag)
    }

    @Test
    fun `model and operator names map as expected`() {
        assertEquals(RouterModel.X17M, RouterModel.fromDeviceName("ZLT X17M"))
        assertEquals(RouterModel.X17M, RouterModel.fromDeviceName("W304VA PRO"))
        assertEquals(RouterModel.X20, RouterModel.fromDeviceName("zlt x20"))
        assertEquals(RouterModel.UNKNOWN, RouterModel.fromDeviceName(""))
        assertEquals(RouterOperator.AIRTEL, RouterOperator.fromCmd80("62120", ""))
        assertEquals(RouterOperator.MTN, RouterOperator.fromCmd80("", "main.mtn.css"))
        assertEquals(RouterOperator.UNKNOWN, RouterOperator.fromCmd80("62150", "main.css"))
    }

    // --- X20 quirks ---

    @Test
    fun `wifi ready rule differs per model`() {
        val x20Status = fixture("x20_417.json").optString("wifiStatus")
        assertTrue(com.airtel.monitor.data.repository.isWifiReady(x20Status, RouterModel.X20))
        assertFalse(com.airtel.monitor.data.repository.isWifiReady("0", RouterModel.X20))
        assertFalse(com.airtel.monitor.data.repository.isWifiReady(x20Status, RouterModel.X17M))
        assertFalse(com.airtel.monitor.data.repository.isWifiReady("", RouterModel.UNKNOWN))
        assertTrue(com.airtel.monitor.data.repository.isWifiReady("1", RouterModel.X17M))
    }

    @Test
    fun `X20 monthly usage comes from cmd 205 total`() {
        val usage = parseMonthlyUsage(
            fixture("x20_205.json"), JSONObject(), fixture("x20_337.json"),
            swapMonthlyDirections = RouterModel.X20.swapsMonthlyDirections
        )
        assertEquals(58753.58, usage.usedMb!!, 0.001)
        assertEquals(1, usage.cycleStartDay)
        assertFalse(usage.limitEnabled)
    }

    @Test
    fun `monthly direction swap applies only when asked`() {
        val t337 = JSONObject().put("dl_mon_flow", "100").put("ul_mon_flow", "900")
        val swapped = parseMonthlyUsage(JSONObject(), JSONObject(), t337, swapMonthlyDirections = true)
        assertEquals(900.0, swapped.dlMonthMb!!, 0.0)
        assertEquals(100.0, swapped.ulMonthMb!!, 0.0)
        val asLabelled = parseMonthlyUsage(JSONObject(), JSONObject(), t337, swapMonthlyDirections = false)
        assertEquals(100.0, asLabelled.dlMonthMb!!, 0.0)
        assertEquals(900.0, asLabelled.ulMonthMb!!, 0.0)
    }

    @Test
    fun `active router host is marked as the router in the device list`() {
        val dhcp = JSONObject().put(
            "dhcp_list_info",
            JSONArray()
                .put(JSONObject().put("mac", "aa:bb:cc:00:00:01").put("ip", "192.168.0.1").put("hostname", "gateway"))
                .put(JSONObject().put("mac", "aa:bb:cc:00:00:02").put("ip", "192.168.0.128").put("hostname", "matt-PC"))
        )
        val devices = parseDevices(dhcp, JSONObject(), JSONObject(), JSONObject(),
            AliasLookup { _, fallback -> fallback }, routerHost = "192.168.0.1")
        assertTrue(devices.first { it.ip == "192.168.0.1" }.isRouter)
        assertFalse(devices.first { it.ip == "192.168.0.128" }.isRouter)
    }

    @Test
    fun `X20 speed window averages coarse flow steps to the real rate`() {
        // cmd 205 flow_dl (MB) sampled every ~0.6 s on the X20 during a 1967 KB/s throttled download.
        val series = listOf(
            670L to 564.75, 1280L to 564.75, 1860L to 573.19, 2430L to 573.19, 3060L to 573.19,
            4410L to 573.19, 4990L to 581.42, 5560L to 581.42, 6140L to 585.53, 6710L to 585.53,
            7280L to 585.53, 7860L to 585.54, 8430L to 585.54, 9020L to 585.54, 9870L to 585.54,
            10470L to 589.65, 11060L to 589.65, 11640L to 589.65, 12210L to 593.83
        )
        val window = com.airtel.monitor.data.dto.FlowRateWindow()
        var last = 0.0 to 0.0
        series.forEach { (t, mb) -> last = window.add(t, mb, 10.0) }
        assertEquals(1967.0, last.first, 1967.0 * 0.15)
        assertEquals(0.0, last.second, 0.0)
        // A counter reset (reconnect) restarts the window instead of going negative.
        assertEquals(0.0 to 0.0, window.add(13_000L, 1.0, 1.0))
        assertTrue(RouterModel.X20.speedFromFlowCounters)
        assertFalse(RouterModel.X17M.speedFromFlowCounters)
    }

    // --- resolver ---

    @Test
    fun `resolver matches exact host then subnet`() {
        val profiles = listOf(airtel, mtn)
        assertEquals("mtn1", RouterProfileResolver.resolve("192.168.0.1", profiles)?.id)
        assertEquals("default", RouterProfileResolver.resolve("192.168.1.254", profiles)?.id)
        assertNull(RouterProfileResolver.resolve("10.0.0.1", profiles))
        assertNull(RouterProfileResolver.resolve(null, profiles))
        assertNull(RouterProfileResolver.resolve("", profiles))
        assertEquals("default", RouterProfileResolver.resolve("192.168.1.1",
            listOf(airtel.copy(host = "http://192.168.1.1/")))?.id)
    }

    // --- storage ---

    @Test
    fun `profiles round trip through json and bad rows are dropped`() {
        val decoded = RouterProfiles.decode(RouterProfiles.encode(listOf(airtel, mtn)))
        assertEquals(listOf(airtel, mtn), decoded)
        val messy = """[{"id":"","host":"1.1.1.1"},{"id":"x","host":""},{"id":"ok","host":"192.168.8.1","operator":"NOPE"}]"""
        val clean = RouterProfiles.decode(messy)
        assertEquals(1, clean.size)
        assertEquals(RouterOperator.UNKNOWN, clean.single().operator)
        assertTrue(RouterProfiles.decode("not json").isEmpty())
        assertTrue(RouterProfiles.decode(null).isEmpty())
    }

    @Test
    fun `saving a login for a new host adds a router once the first is set up`() {
        val (list, id) = RouterProfiles.upsertLogin(listOf(airtel), "default", activeIsSetUp = true,
            host = "192.168.0.1", username = "root", encryptedPassword = "enc-new") { "new1" }
        assertEquals("new1", id)
        assertEquals(2, list.size)
        assertEquals(airtel, list.first())
        assertTrue(list.last().hasPassword)
    }

    @Test
    fun `saving a login for a known host updates that router`() {
        val (list, id) = RouterProfiles.upsertLogin(listOf(airtel, mtn), "default", activeIsSetUp = true,
            host = "192.168.0.1", username = "admin", encryptedPassword = "enc-2") { error("no new id") }
        assertEquals("mtn1", id)
        assertEquals(2, list.size)
        val updated = list.first { it.id == "mtn1" }
        assertEquals("admin", updated.username)
        assertEquals("enc-2", updated.encryptedPassword)
        assertEquals(RouterModel.X20, updated.model)
    }

    @Test
    fun `first run setup reuses the unused default router and forgets stale detection`() {
        val fresh = airtel.copy(hasPassword = false)
        val (list, id) = RouterProfiles.upsertLogin(listOf(fresh), "default", activeIsSetUp = false,
            host = "192.168.0.1", username = "root", encryptedPassword = "enc") { error("no new id") }
        assertEquals("default", id)
        assertEquals(1, list.size)
        assertEquals("192.168.0.1", list.single().host)
        assertEquals(RouterOperator.UNKNOWN, list.single().operator)
        assertEquals(RouterModel.UNKNOWN, list.single().model)
    }

    @Test
    fun `labels read well`() {
        assertEquals("MTN · ZLT X20", mtn.label)
        assertEquals("Airtel", airtel.copy(model = RouterModel.UNKNOWN).label)
        assertEquals("192.168.8.1", RouterProfile(id = "x", host = "192.168.8.1", username = "root").label)
    }

    @Test
    fun `first router keeps its original store file names`() {
        assertEquals("airtel_daily_usage_history", profilePrefsName("airtel_daily_usage_history", RouterProfiles.LEGACY_ID))
        assertEquals("airtel_daily_usage_history__mtn1", profilePrefsName("airtel_daily_usage_history", "mtn1"))
    }

    // --- onboarding prefill ---

    @Test
    fun `onboarding prefills the gateway of a router that isn't set up`() {
        val onMtn = WifiGatewayInfo(isWifiConnected = true, gatewayIp = "192.168.0.1")
        assertEquals("192.168.0.1", preferredHost("192.168.1.1", onMtn))
        assertEquals("192.168.1.1", preferredHost("192.168.1.1",
            WifiGatewayInfo(isWifiConnected = true, gatewayIp = "192.168.1.1")))
        assertEquals("192.168.1.1", preferredHost("192.168.1.1", WifiGatewayInfo(isWifiConnected = false, gatewayIp = null)))
        assertEquals("192.168.0.1", preferredHost("", onMtn))
    }
}
