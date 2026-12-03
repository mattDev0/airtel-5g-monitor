package com.airtel.monitor

import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.RouterSettings
import com.airtel.monitor.core.network.RouterTransport
import com.airtel.monitor.core.network.SettingsWriter
import com.airtel.monitor.core.network.WifiGatewayInfo
import com.airtel.monitor.core.util.Phase71Validators
import com.airtel.monitor.core.util.QrCodeGenerator
import com.airtel.monitor.core.util.UssdDecodedMessage
import com.airtel.monitor.core.util.WifiAndLanValidators
import com.airtel.monitor.data.dto.decodeBase64Utf8
import com.airtel.monitor.data.dto.parseCarriers
import com.airtel.monitor.data.local.InMemoryDailyUsageStore
import com.airtel.monitor.data.model.StaticDhcpLease
import com.airtel.monitor.data.repository.LanRepository
import com.airtel.monitor.data.repository.MobileRepository
import com.airtel.monitor.data.repository.SecurityRepository
import com.airtel.monitor.data.repository.SmsRepository
import com.airtel.monitor.data.repository.SystemRepository
import com.airtel.monitor.data.repository.UssdRepository
import com.airtel.monitor.data.repository.WifiRepository
import com.airtel.monitor.domain.MonthlyUsageSummary
import com.airtel.monitor.ui.feature.onboarding.OnboardingViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class AuditRegressionFixesTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeTransport : RouterTransport {
        val sent = mutableListOf<JSONObject>()
        val handlers = mutableMapOf<String, (JSONObject) -> String>()
        private var tokenSeq = 0

        init {
            on(232) { """{"success":true,"token":"CHALLENGE"}""" }
            on(100) { """{"success":true,"sessionId":"SID1"}""" }
            on(233) { """{"success":true,"token":"WTOK${++tokenSeq}"}""" }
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
    }

    private val defaultSettings = object : RouterSettings {
        override val routerHost = "192.168.1.1"
        override val username = "root"
        override val password = "admin"
    }

    private fun newSessionAndWriter(transport: FakeTransport): Pair<RouterSession, SettingsWriter> {
        val session = RouterSession(defaultSettings, transport)
        assertTrue(session.login() is RouterResult.Ok)
        val writer = SettingsWriter(session, delayFn = {})
        return session to writer
    }

    @Test
    fun `ussd repository skips pre-read, polls cmd 350 GET, and cancels without verify GET`() = runTest {
        var pollCount = 0
        val transport = FakeTransport().apply {
            on(350, "POST") { """{"success":true,"message":"0"}""" }
            on(350, "GET") {
                pollCount++
                when (pollCount) {
                    1 -> """{"success":true,"message":""}"""
                    else -> """{"success":true,"message":"004F004B","need_reply":"0"}"""
                }
            }
        }
        val (session, writer) = newSessionAndWriter(transport)
        val repo = UssdRepository(session, writer)

        transport.sent.clear()
        val res = repo.sendUssd("*123#")
        assertTrue(res is RouterResult.Ok)
        assertEquals("OK", (res as RouterResult.Ok).data.text)
        assertEquals(listOf("POST", "GET", "GET"), transport.sent.filter { it.getInt("cmd") == 350 }.map { it.getString("method") })

        transport.sent.clear()
        val cancel = repo.cancelSession()
        assertTrue(cancel is RouterResult.Ok)
        assertTrue((cancel as RouterResult.Ok).data.cancelled)
        assertEquals(listOf("POST"), transport.sent.filter { it.getInt("cmd") == 350 }.map { it.getString("method") })
    }

    @Test
    fun `security repository reads cmd 30 default policy fallback for mac filter`() = runTest {
        val transport = FakeTransport().apply {
            on(23, "GET") { """{"success":true,"datas":[]}""" }
            on(28, "GET") { """{"success":true,"datas":[]}""" }
            on(30, "GET") {
                """{"success":true,"datas":[{"acceptAll":true},{"acceptAll":false}]}"""
            }
        }
        val (session, writer) = newSessionAndWriter(transport)
        val repo = SecurityRepository(session, writer)

        val mac = repo.loadMacFilter()
        assertTrue(mac is RouterResult.Ok)
        assertTrue((mac as RouterResult.Ok).data.acceptAllIpv4)
        assertFalse(mac.data.acceptAllIpv6)
    }

    @Test
    fun `wifi repository sends option A 7-field whitelist and prefers wifi24Channel`() = runTest {
        val currentJson = """{
            "success":true,
            "wifiOpen":"1",
            "broadcast":"1",
            "ssid":"T2xkU1NJRA==",
            "key":"OldPass12",
            "authenticationType":"2",
            "wifiSames":"0",
            "channel":"1",
            "wifi24Channel":"6",
            "countryCode":"NG",
            "band":"20MHz"
        }"""
        val updatedJson = """{
            "success":true,
            "wifiOpen":"1",
            "broadcast":"1",
            "ssid":"TmV3U1NJRA==",
            "key":"NewPass12",
            "authenticationType":"2",
            "wifiSames":"0",
            "channel":"1",
            "wifi24Channel":"6"
        }"""
        var saved = false
        var wifiStatusReady = "1"
        val transport = FakeTransport().apply {
            on(417, "GET") { """{"success":true,"wifiStatus":"$wifiStatusReady"}""" }
            on(2, "GET") { if (saved) updatedJson else currentJson }
            on(2, "POST") {
                saved = true
                """{"success":true}"""
            }
            on(211, "GET") {
                """{"success":true,"wifiOpen":"1","broadcast":"1","ssid":"NUdTU0lE","key":"FiveG123","authenticationType":"2","channel":"Auto","wifi5Channel":"36"}"""
            }
        }
        val (session, writer) = newSessionAndWriter(transport)
        val repo = WifiRepository(session, writer)

        val details = repo.loadWifiBandDetails()
        assertTrue(details is RouterResult.Ok)
        assertEquals("6", (details as RouterResult.Ok).data.band24g.channel)
        assertEquals("36", details.data.band5g.channel)

        wifiStatusReady = "0"
        assertTrue(repo.preflightWifiReady() is RouterResult.BadResponse)
        wifiStatusReady = "1"

        val write = repo.saveWifiBandConfig(
            band = WifiRepository.WifiBand.BAND_24G,
            ssid = "NewSSID",
            key = "NewPass12",
            authenticationType = "2",
            visibleBroadcast = true
        )
        assertTrue(write is RouterResult.Ok)
        val post2 = transport.sent.last { it.getInt("cmd") == 2 && it.optString("method") == "POST" }
        val expectedKeys = setOf(
            "cmd", "method", "sessionId", "token", "language",
            "subcmd", "wifiOpen", "broadcast", "ssid", "key", "authenticationType", "wifiSames"
        )
        assertTrue(post2.keys().asSequence().toSet().all { it in expectedKeys })
        assertFalse(post2.has("channel"))
        assertFalse(post2.has("countryCode"))
    }

    @Test
    fun `lan repository commits cmd 115 before cmd 20 when syncing ip mac binding`() = runTest {
        var staticJson = """{"success":true,"datas":[]}"""
        var bindingJson = """{"success":true,"datas":[]}"""
        val transport = FakeTransport().apply {
            on(115, "GET") { staticJson }
            on(115, "POST") { req ->
                staticJson = JSONObject().apply {
                    put("success", true)
                    put("datas", req.getJSONArray("datas"))
                }.toString()
                """{"success":true}"""
            }
            on(24, "GET") { bindingJson }
            on(24, "POST") { req ->
                bindingJson = JSONObject().apply {
                    put("success", true)
                    put("datas", req.getJSONArray("datas"))
                }.toString()
                """{"success":true}"""
            }
            on(20, "POST") { """{"success":true}""" }
        }
        val (session, writer) = newSessionAndWriter(transport)
        val repo = LanRepository(session, writer)

        transport.sent.clear()
        val res = repo.saveStaticLeases(
            leases = listOf(StaticDhcpLease(ip = "192.168.1.50", mac = "AA:BB:CC:DD:EE:FF")),
            syncIpMacBinding = true
        )
        assertTrue(res is RouterResult.Ok)
        val writeOrder = transport.sent
            .filter { it.optString("method") == "POST" && it.getInt("cmd") in setOf(115, 24, 20) }
            .map { it.getInt("cmd") }
        assertEquals(listOf(115, 24, 20), writeOrder)
    }

    @Test
    fun `mobile repository accepts empty message on 226 while sms rejects error codes`() = runTest {
        val transport = FakeTransport().apply {
            on(218, "GET") { """{"success":true,"lteCA":"1","nrCA":"0"}""" }
            on(226, "POST") { """{"message":""}""" }
            on(14, "POST") { """{"success":true,"message":"502"}""" }
        }
        val (session, writer) = newSessionAndWriter(transport)
        val mobileRepo = MobileRepository(session, writer)
        val smsRepo = SmsRepository(session, writer)

        assertTrue(mobileRepo.setCarrierAggregation(lteCa = true) is RouterResult.Ok)
        val smsRes = smsRepo.sendSms("+2348011122233", "Hello")
        assertTrue(smsRes is RouterResult.BadResponse)
    }

    @Test
    fun `router session rejects blank sessionId without success flag and aborts POST on token failure`() {
        val blankSidTransport = FakeTransport().apply {
            on(100, "POST") { """{"sessionId":""}""" }
        }
        val session1 = RouterSession(defaultSettings, blankSidTransport)
        assertTrue(session1.login() is RouterResult.NotLoggedIn)

        var loginCount = 0
        val tokenFailTransport = FakeTransport().apply {
            on(100, "POST") {
                loginCount++
                """{"success":true,"sessionId":"SID$loginCount"}"""
            }
            on(233) { """{"success":false,"message":"NO_TOKEN"}""" }
        }
        val session2 = RouterSession(defaultSettings, tokenFailTransport)
        assertTrue(session2.login() is RouterResult.Ok)
        tokenFailTransport.sent.clear()
        val postRes = session2.executePostWithFreshToken(cmd = 2, extra = mapOf("wifiOpen" to "1"))
        assertFalse(postRes is RouterResult.Ok)
        assertFalse(tokenFailTransport.sent.any { it.getInt("cmd") == 2 && it.optString("method") == "POST" })

        var retriedAfterNoAuth = false
        val reloginTokenFailTransport = FakeTransport().apply {
            on(100, "POST") {
                loginCount++
                """{"success":true,"sessionId":"SID$loginCount"}"""
            }
            var tokCalls = 0
            on(233) {
                tokCalls++
                if (tokCalls == 1) """{"success":true,"token":"WTOK_INIT"}""" else """{"success":true,"token":""}"""
            }
            on(2, "POST") { req ->
                if (!retriedAfterNoAuth && req.optString("token") == "WTOK_INIT") {
                    retriedAfterNoAuth = true
                    """{"success":false,"message":"NO_AUTH"}"""
                } else {
                    """{"success":true}"""
                }
            }
        }
        val session3 = RouterSession(defaultSettings, reloginTokenFailTransport)
        assertTrue(session3.login() is RouterResult.Ok)
        val reloginRes = session3.executePostWithFreshToken(cmd = 2, extra = mapOf("wifiOpen" to "1"))
        assertTrue(reloginRes is RouterResult.Unreachable)
        assertEquals(1, reloginTokenFailTransport.sent.count { it.getInt("cmd") == 2 && it.optString("method") == "POST" })
    }

    @Test
    fun `daily usage store ignores non-finite values and handles overnight plus mid-day resets`() {
        val store = InMemoryDailyUsageStore()
        val zone = ZoneId.systemDefault()
        val day1Night = ZonedDateTime.of(2026, 6, 1, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        val day2Morning = ZonedDateTime.of(2026, 6, 2, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        val day2Noon = ZonedDateTime.of(2026, 6, 2, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val day2Afternoon = ZonedDateTime.of(2026, 6, 2, 15, 0, 0, 0, zone).toInstant().toEpochMilli()

        store.recordSample(day1Night, MonthlyUsageSummary(usedMb = Double.NaN))
        store.recordSample(day1Night, MonthlyUsageSummary(usedMb = Double.POSITIVE_INFINITY))
        assertTrue(store.history.value.isEmpty())

        store.recordSample(day1Night, MonthlyUsageSummary(usedMb = 1000.0))
        // Overnight counter reset (1000 -> 80): must preserve 80 MB morning traffic.
        store.recordSample(day2Morning, MonthlyUsageSummary(usedMb = 80.0))
        // Mid-day monotonic rise + another reset (80 -> 300 -> 50 -> 120 => 80 + 220 + 50 + 70 = 420.0).
        store.recordSample(day2Noon, MonthlyUsageSummary(usedMb = 300.0))
        store.recordSample(day2Afternoon, MonthlyUsageSummary(usedMb = 50.0))
        store.recordSample(day2Afternoon + 60_000L, MonthlyUsageSummary(usedMb = 120.0))

        val day2 = store.history.value.last()
        assertEquals("2026-06-02", day2.dateIso)
        assertEquals(420.0, day2.dailyMb, 0.001)
    }

    @Test
    fun `onboarding skipForNow calls onSkip without wiping credentials`() {
        var skippedCount = 0
        var doneCalled = false
        var wiped = false
        val vm = OnboardingViewModel(
            initialHost = "192.168.1.1",
            initialUsername = "root",
            initialPassword = "saved-secret",
            gatewayInfo = WifiGatewayInfo(isWifiConnected = false, gatewayIp = null),
            testProbe = { _, _, _ -> RouterResult.Ok("W304VA PRO") },
            onApplySettings = { _, _, _, _ -> wiped = true },
            ioDispatcher = testDispatcher,
            onSkip = { skippedCount++ }
        )

        vm.skipForNow { doneCalled = true }
        assertEquals(1, skippedCount)
        assertTrue(doneCalled)
        assertFalse(wiped)
    }

    @Test
    fun `qr fallback, ussd strict hex, ipv4 broadcast, base64 strict utf8, and carrier spaces`() {
        val longPayload = QrCodeGenerator.formatWifiQrPayload(
            ssid = "A".repeat(165),
            key = "B".repeat(55),
            authenticationType = "2"
        )
        val matrix = QrCodeGenerator.encodeWithFallback(longPayload)
        assertEquals(57, matrix.size)

        val plain404 = Phase71Validators.decodeUssdResponse("404")
        assertTrue(plain404 is UssdDecodedMessage.Text)
        assertEquals("404", (plain404 as UssdDecodedMessage.Text).text)

        assertNotNull(WifiAndLanValidators.validateDhcpSettings("192.168.1.0", "255.255.255.0", true, "192.168.1.100", "192.168.1.200"))
        assertNotNull(WifiAndLanValidators.validateDhcpSettings("192.168.1.1", "255.255.255.0", true, "192.168.1.0", "192.168.1.200"))
        assertNotNull(WifiAndLanValidators.validateDhcpSettings("192.168.1.1", "255.255.255.0", true, "192.168.1.100", "192.168.1.255"))
        assertNull(WifiAndLanValidators.validateDhcpSettings("192.168.1.1", "255.255.255.0", true, "192.168.1.100", "192.168.1.200"))

        assertEquals("Test", decodeBase64Utf8("Test"))

        val carriers = parseCarriers(
            JSONObject("""{"currentband":"3 7","FREQ":"1850 2600","PCI":"10","bandwidth":"20 MHz"}""")
        )
        assertEquals(1, carriers.size)
        assertEquals("B3 7", carriers.first().band)
    }
}
