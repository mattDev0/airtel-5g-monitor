package com.airtel.monitor.core.util

import com.airtel.monitor.data.model.NetworkModeCatalog
import com.airtel.monitor.data.model.RouterFeatureFlags
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase71ValidatorsAndFlagsTest {

    @Test
    fun `cmd 80 parses hex page_hide into capability flags`() {
        val raw = JSONObject(
            """
            {
              "success": true,
              "web_page_hide": "ffffffffffffffffffffffffffffffffffffffffffffffffffff",
              "account_level": "1",
              "aeraId": "NG0131",
              "network_mode": "1",
              "fw_switch": "1",
              "parentControlSwitch": "1",
              "lock_plmn_flag": "0",
              "ip_passthrough_sw": "0",
              "smsSw": "1",
              "iad_ready_status": "1",
              "wifi_ssid_forbid": "Admin,Default",
              "wifi_pwd_forbid": "12345678"
            }
            """.trimIndent()
        )
        val flags = RouterFeatureFlags.fromJson80(raw)
        assertTrue(flags.isLoaded)
        assertTrue(flags.wifiPowerCmd411Available)
        assertTrue(flags.ussdAvailable)
        assertTrue(flags.networkSetAvailable)
        assertTrue(flags.trafficLimitAvailable)
        assertEquals(listOf("Admin", "Default"), flags.wifiSsidForbid)
        assertEquals(listOf("12345678"), flags.wifiPwdForbid)
    }

    @Test
    fun `pageHideCheck distinguishes hidden, visible, and restricted bits`() {
        val flagsZero = RouterFeatureFlags.fromJson80(
            JSONObject().put("web_page_hide", "0000")
        )
        // Standard pageHideCheck defaults to hidden when not level 1; inverted pageHideCheck2 defaults to visible.
        assertTrue(flagsZero.pageHideCheck2(61))
        assertFalse(flagsZero.pageHideCheck(39))

        val flagsAllFLevel3 = RouterFeatureFlags.fromJson80(
            JSONObject()
                .put("web_page_hide", "ffffffffffffffffffffffffffffffffffffffffffffffffffff")
                .put("account_level", "3")
        )
        assertTrue(flagsAllFLevel3.pageHideCheck(39))
        assertFalse(flagsAllFLevel3.pageHideCheck2(61))

        val flagsAllFLevel1 = RouterFeatureFlags.fromJson80(
            JSONObject()
                .put("web_page_hide", "ffffffffffffffffffffffffffffffffffffffffffffffffffff")
                .put("account_level", "1")
        )
        assertTrue(flagsAllFLevel1.pageHideCheck(39))
        assertTrue(flagsAllFLevel1.pageHideCheck2(61))
    }

    @Test
    fun `NetworkModeCatalog resolves area-specific and normalized bitmask options`() {
        val ng = NetworkModeCatalog.availableOptions("NG0002", "1F")
        assertEquals(listOf("C", "1C", "1E"), ng.map { it.code })
        assertEquals("Auto", ng.last().label)

        val tz = NetworkModeCatalog.availableOptions("TZ0355", "1E")
        assertEquals(listOf("C", "1C"), tz.map { it.code })

        val th = NetworkModeCatalog.availableOptions("TH0307", "C")
        assertTrue(th.any { it.code == "E" })
        assertEquals("5G NSA Only/4G", th.first { it.code == "C" }.label)
    }

    @Test
    fun `MAC normalization and unicast check reject multicast and malformed MACs`() {
        assertEquals("AA:BB:CC:DD:EE:FF", Phase71Validators.normalizeMac("aa-bb-cc-dd-ee-ff"))
        assertEquals("00:11:22:33:44:55", Phase71Validators.normalizeMac("001122334455"))
        assertNull(Phase71Validators.validateUnicastMac("aa-bb-cc-dd-ee-ff"))
        assertNotNull(Phase71Validators.validateUnicastMac("01:00:5E:00:00:01"))
        assertNotNull(Phase71Validators.validateUnicastMac("FF:FF:FF:FF:FF:FF"))
        assertNotNull(Phase71Validators.validateUnicastMac("not-a-mac"))
    }

    @Test
    fun `USSD input validation and UTF-16BE hex decoding`() {
        assertNull(Phase71Validators.validateUssdInput("*123#", isReply = false))
        assertNotNull(Phase71Validators.validateUssdInput("123", isReply = false))
        assertNull(Phase71Validators.validateUssdInput("1", isReply = true))

        val decodedHex = Phase71Validators.decodeUssdResponse("00420061006C")
        assertTrue(decodedHex is UssdDecodedMessage.Text && decodedHex.text == "Bal")

        val decodedAscii = Phase71Validators.decodeUssdResponse("Balance: NGN 500")
        assertTrue(decodedAscii is UssdDecodedMessage.Text && decodedAscii.text == "Balance: NGN 500")

        assertTrue(Phase71Validators.decodeUssdResponse("507") is UssdDecodedMessage.Timeout)
        assertTrue(Phase71Validators.decodeUssdResponse("506") is UssdDecodedMessage.CarrierError)
        assertTrue(Phase71Validators.decodeUssdResponse("") is UssdDecodedMessage.Empty)
    }
}
