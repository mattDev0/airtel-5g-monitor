import Foundation
import XCTest
@testable import AirtelMonitor

@MainActor
final class WifiLanSimWriteTests: XCTestCase {

    func testWifiTogglePreReadGuardVerifyAndExactPayloadKeys() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var open24 = false
        var open5 = true
        env.transport.on(2) { req in
            if req.method == "POST" {
                open24 = (req.payload["wifiOpen"] as? String) == "1"
                return ["success": true, "message": "0"]
            }
            return RouterFixtures.wifiRecord(cmd: 2, on: open24, ssidPlain: "Home_24G", key: "secret24")
        }
        env.transport.on(211) { req in
            if req.method == "POST" {
                open5 = (req.payload["wifiOpen"] as? String) == "1"
                return ["success": true, "message": "0"]
            }
            return RouterFixtures.wifiRecord(cmd: 211, on: open5, ssidPlain: "Home_5G", key: "secret5g")
        }

        let repo = WifiRepository(session: env.session, writer: env.writer)

        // Turning off 5 GHz while 2.4 GHz is off must block locally with zero POSTs.
        let blocked = await repo.setWifiEnabled(band: .band5g, enabled: false)
        XCTAssertFalse(blocked.isOk)
        XCTAssertTrue((blocked.errorMessage ?? "").contains("2.4 GHz"))
        XCTAssertEqual(env.transport.sent(211, method: "POST").count, 0)

        // Already on -> no-op without POST
        let noop = await repo.setWifiEnabled(band: .band5g, enabled: true)
        XCTAssertTrue(noop.isOk)
        XCTAssertEqual(env.transport.sent(211, method: "POST").count, 0)

        // Turn 2.4 GHz on, then turn 5 GHz off.
        open24 = true
        let offRes = await repo.setWifiEnabled(band: .band5g, enabled: false)
        XCTAssertTrue(offRes.isOk, "Expected 5 GHz toggle off to succeed, got \(offRes)")

        let post = try XCTUnwrap(env.transport.sent(211, method: "POST").first)
        assertPayloadKeys(post, exactDataKeys: [
            "subcmd", "wifiOpen", "broadcast", "ssid", "key",
            "authenticationType", "wifiSames", "maxStaNum"
        ])
        XCTAssertEqual(post.payload["subcmd"] as? Int, 0)
        XCTAssertEqual(post.payload["wifiOpen"] as? String, "0")
        XCTAssertEqual(post.payload["ssid"] as? String, CodecHelpers.encodeBase64Utf8("Home_5G"))
        XCTAssertEqual(post.payload["key"] as? String, "secret5g")
        XCTAssertFalse(repo.config.enabled5g)
    }

    func testWifiBandSaveValidationForbidListsAndSameToBothBands() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var band24 = RouterFixtures.wifiRecord(cmd: 2, on: true, ssidPlain: "Airtel_24G", key: "pass1234", wifiSames: "0", maxStaNum: "32")
        var band5 = RouterFixtures.wifiRecord(cmd: 211, on: true, ssidPlain: "Airtel_5G", key: "pass5678", wifiSames: "0", maxStaNum: "64")

        env.transport.on(80, method: "GET") { _ in
            [
                "success": true,
                "aeraId": "NG0131",
                "account_level": "1",
                "wifi_ssid_forbid": "ForbiddenSsid",
                "wifi_pwd_forbid": "ForbiddenPass1"
            ]
        }
        env.transport.on(2) { req in
            if req.method == "POST" {
                for key in ["wifiOpen", "ssid", "key", "authenticationType", "broadcast", "wifiSames", "maxStaNum"] {
                    if let val = req.payload[key] { band24[key] = val }
                }
                return ["success": true, "message": "0"]
            }
            return band24
        }
        env.transport.on(211) { req in
            if req.method == "POST" {
                for key in ["wifiOpen", "ssid", "key", "authenticationType", "broadcast", "wifiSames", "maxStaNum"] {
                    if let val = req.payload[key] { band5[key] = val }
                }
                return ["success": true, "message": "0"]
            }
            return band5
        }

        let repo = WifiRepository(session: env.session, writer: env.writer)
        let loaded = await repo.loadWifiBandDetails()
        XCTAssertTrue(loaded.isOk)

        // Forbidden SSID, forbidden key, and short key rejected locally before any POST.
        let badForbidSsid = await repo.saveWifiBandConfig(
            band: .band24g,
            ssid: "ForbiddenSsid",
            key: "ValidPass99",
            authenticationType: "2",
            visibleBroadcast: true
        )
        XCTAssertFalse(badForbidSsid.isOk)

        let badForbidKey = await repo.saveWifiBandConfig(
            band: .band24g,
            ssid: "CleanSsid",
            key: "ForbiddenPass1",
            authenticationType: "2",
            visibleBroadcast: true
        )
        XCTAssertFalse(badForbidKey.isOk)

        let shortKey = await repo.saveWifiBandConfig(
            band: .band24g,
            ssid: "CleanSsid",
            key: "short",
            authenticationType: "2",
            visibleBroadcast: true
        )
        XCTAssertFalse(shortKey.isOk)
        XCTAssertEqual(env.transport.sent(2, method: "POST").count, 0)

        // Single-band write with hidden broadcast + Base64 SSID
        let singleRes = await repo.saveWifiBandConfig(
            band: .band24g,
            ssid: "Matt Lab 2.4",
            key: "NewSecret24!",
            authenticationType: "3",
            visibleBroadcast: false,
            wifiSames: false,
            applySameToBothBands: false
        )
        XCTAssertTrue(singleRes.isOk)
        XCTAssertEqual(env.transport.sent(211, method: "POST").count, 0)
        let p2 = try XCTUnwrap(env.transport.sent(2, method: "POST").first)
        assertPayloadKeys(p2, exactDataKeys: [
            "subcmd", "wifiOpen", "ssid", "key", "authenticationType", "broadcast", "wifiSames", "maxStaNum"
        ])
        XCTAssertEqual(p2.payload["ssid"] as? String, CodecHelpers.encodeBase64Utf8("Matt Lab 2.4"))
        XCTAssertEqual(p2.payload["broadcast"] as? String, "0")
        XCTAssertEqual(p2.payload["wifiSames"] as? String, "0")
        XCTAssertEqual(p2.payload["authenticationType"] as? String, "3")
        XCTAssertEqual(p2.payload["key"] as? String, "NewSecret24!")

        // Open auth ("0") preserves existing router key
        env.transport.clearRequests()
        let openRes = await repo.saveWifiBandConfig(
            band: .band5g,
            ssid: "OpenCafe",
            key: "",
            authenticationType: "0",
            visibleBroadcast: true
        )
        XCTAssertTrue(openRes.isOk)
        let openPost = try XCTUnwrap(env.transport.sent(211, method: "POST").first)
        XCTAssertEqual(openPost.payload["key"] as? String, "pass5678")

        // applySameToBothBands: true updates BOTH 2.4G and 5G with wifiSames == "1"
        env.transport.clearRequests()
        let bothRes = await repo.saveWifiBandConfig(
            band: .band24g,
            ssid: "UnifiedWiFi",
            key: "UnifiedKey88",
            authenticationType: "2",
            visibleBroadcast: true,
            applySameToBothBands: true
        )
        XCTAssertTrue(bothRes.isOk)
        let u2 = try XCTUnwrap(env.transport.sent(2, method: "POST").first)
        let u5 = try XCTUnwrap(env.transport.sent(211, method: "POST").first)
        XCTAssertEqual(u2.payload["wifiSames"] as? String, "1")
        XCTAssertEqual(u5.payload["wifiSames"] as? String, "1")
        XCTAssertEqual(u2.payload["ssid"] as? String, CodecHelpers.encodeBase64Utf8("UnifiedWiFi"))
        XCTAssertEqual(u5.payload["ssid"] as? String, CodecHelpers.encodeBase64Utf8("UnifiedWiFi"))
    }

    func testWifiAdvancedStaGuardRangeCheckDfs160ClampAndPayloadKeys() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var state5: [String: Any] = [
            "success": true,
            "wifiOpen": "1",
            "countryCode": "NG",
            "wifi_workMode": "1",
            "channel": "36",
            "bandWidth": "3",
            "txPower": "100",
            "maxNum": "32",
            "maxNumLimit": "64",
            "apIsolate": "0",
            "dfs_switch": "0"
        ]
        var state24: [String: Any] = [
            "success": true,
            "wifiOpen": "1",
            "countryCode": "NG",
            "wifi_workMode": "0",
            "channel": "6",
            "bandWidth": "1",
            "txPower": "50",
            "maxNum": "16",
            "maxNum24Limit": "32",
            "apIsolate": "0"
        ]

        env.transport.on(231) { req in
            if req.method == "POST" {
                for key in ["wifiOpen", "channel", "bandWidth", "maxNum", "apIsolate", "txPower", "dfs_switch", "countryCode", "wifi_workMode"] {
                    if let val = req.payload[key] { state5[key] = val }
                }
                return ["success": true, "message": "0"]
            }
            return state5
        }
        env.transport.on(208) { req in
            if req.method == "POST" {
                for key in ["wifiOpen", "channel", "bandWidth", "maxNum", "apIsolate", "txPower", "countryCode", "wifi_workMode"] {
                    if let val = req.payload[key] { state24[key] = val }
                }
                return ["success": true, "message": "0"]
            }
            return state24
        }

        let repo = WifiRepository(session: env.session, writer: env.writer)

        // clientStaReadOnly and out-of-range maxNum rejected locally
        let roErr = await repo.saveWifiAdvanced(
            band: .band5g,
            config: WifiAdvancedBandConfig(clientStaReadOnly: true, staLimitPrompt: "Locked by ISP")
        )
        XCTAssertEqual(roErr.errorMessage, "Locked by ISP")

        let rangeErr = await repo.saveWifiAdvanced(
            band: .band5g,
            config: WifiAdvancedBandConfig(maxNum: 65, maxNumLimit: 64)
        )
        XCTAssertFalse(rangeErr.isOk)
        XCTAssertEqual(env.transport.sent(231, method: "POST").count, 0)

        // 5 GHz with bandWidth == "4" (160 MHz) & dfsSwitch == false clamps to "3" (80 MHz)
        let clampedRes = await repo.saveWifiAdvanced(
            band: .band5g,
            config: WifiAdvancedBandConfig(
                wifiOpen: true,
                channel: "149",
                bandWidth: "4",
                txPower: "50",
                maxNum: 24,
                maxNumLimit: 64,
                apIsolate: true,
                dfsSwitch: false
            )
        )
        XCTAssertTrue(clampedRes.isOk)
        let post5 = try XCTUnwrap(env.transport.sent(231, method: "POST").first)
        assertPayloadKeys(post5, exactDataKeys: [
            "wifiOpen", "channel", "bandWidth", "maxNum", "apIsolate",
            "txPower", "dfs_switch", "countryCode", "wifi_workMode"
        ])
        XCTAssertEqual(post5.payload["bandWidth"] as? String, "3")
        XCTAssertEqual(post5.payload["dfs_switch"] as? String, "0")
        XCTAssertEqual(post5.payload["countryCode"] as? String, "NG")
        XCTAssertEqual(post5.payload["wifi_workMode"] as? String, "1")
        XCTAssertEqual(post5.payload["apIsolate"] as? String, "1")

        // 5 GHz with dfsSwitch == true keeps bandWidth == "4"
        env.transport.clearRequests()
        let dfsRes = await repo.saveWifiAdvanced(
            band: .band5g,
            config: WifiAdvancedBandConfig(bandWidth: "4", maxNum: 32, maxNumLimit: 64, dfsSwitch: true)
        )
        XCTAssertTrue(dfsRes.isOk)
        let postDfs = try XCTUnwrap(env.transport.sent(231, method: "POST").first)
        XCTAssertEqual(postDfs.payload["bandWidth"] as? String, "4")
        XCTAssertEqual(postDfs.payload["dfs_switch"] as? String, "1")

        // 2.4 GHz omits dfs_switch
        let res24 = await repo.saveWifiAdvanced(
            band: .band24g,
            config: WifiAdvancedBandConfig(channel: "11", bandWidth: "1", txPower: "100", maxNum: 20, maxNumLimit: 32)
        )
        XCTAssertTrue(res24.isOk)
        let post24 = try XCTUnwrap(env.transport.sent(208, method: "POST").first)
        assertPayloadKeys(post24, exactDataKeys: [
            "wifiOpen", "channel", "bandWidth", "maxNum", "apIsolate",
            "txPower", "countryCode", "wifi_workMode"
        ])
    }

    func testWifiPower411ValidationAndPayloadKeys() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var curPower = "15"
        env.transport.on(411) { req in
            if req.method == "POST" {
                curPower = req.payload["txPower"] as? String ?? curPower
                return ["success": true, "message": "0"]
            }
            return ["success": true, "txPower": curPower, "txPower5g": curPower]
        }

        let repo = WifiRepository(session: env.session, writer: env.writer)
        let invalid = await repo.saveWifiPower411("75")
        XCTAssertFalse(invalid.isOk)
        XCTAssertEqual(env.transport.sent(411, method: "POST").count, 0)

        let saved = await repo.saveWifiPower411("50")
        XCTAssertEqual(saved.value, WifiPower411Config(txPower24g: "50", txPower5g: "50"))
        let post = try XCTUnwrap(env.transport.sent(411, method: "POST").first)
        assertPayloadKeys(post, exactDataKeys: ["txPower", "txPower5g"])
        XCTAssertEqual(post.payload["txPower"] as? String, "50")
        XCTAssertEqual(post.payload["txPower5g"] as? String, "50")
    }

    func testLanSaveDnsPreservesAll19Cmd3KeysAndRejectsInvalidIpv4() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var current3 = RouterFixtures.json3()
        env.transport.on(3) { req in
            if req.method == "POST" {
                for (k, v) in req.payload where !["cmd", "method", "sessionId", "token"].contains(k) {
                    current3[k] = v
                }
                return ["success": true, "message": "0"]
            }
            return current3
        }

        let repo = LanRepository(session: env.session, writer: env.writer)

        let writeRes1 = await repo.saveDns(primary: "999.1.1.1", secondary: "")
        XCTAssertFalse(writeRes1.isOk)
        let writeRes2 = await repo.saveDns(primary: "1.1.1.1", secondary: "not-an-ip")
        XCTAssertFalse(writeRes2.isOk)
        XCTAssertEqual(env.transport.sent(3, method: "POST").count, 0)

        let res = await repo.saveDns(primary: "9.9.9.9", secondary: "149.112.112.112")
        XCTAssertEqual(res.value, DnsConfig(primary: "9.9.9.9", secondary: "149.112.112.112"))

        let post = try XCTUnwrap(env.transport.sent(3, method: "POST").first)
        assertPayloadKeys(post, exactDataKeys: [
            "lanIp", "netMask", "dhcpServer", "ipBegin", "ipEnd", "expireTime",
            "main_dns", "vice_dns",
            "bindPort0", "ipv6_mode", "ipv6_startIp", "ipv6_endIp",
            "ipv6_main_dns", "ipv6_vice_dns", "relay_sw", "mtu", "domain", "supportList", "lanMark"
        ])
        XCTAssertEqual(post.payload["main_dns"] as? String, "9.9.9.9")
        XCTAssertEqual(post.payload["vice_dns"] as? String, "149.112.112.112")
        XCTAssertEqual(post.payload["bindPort0"] as? String, "f0f0f")
        XCTAssertEqual(post.payload["domain"] as? String, "m.home")
        XCTAssertEqual(post.payload["mtu"] as? String, "1500")
        XCTAssertEqual(post.payload["lanMark"] as? String, "1")
    }

    func testLanSaveDhcpSettingsValidationDisabledAndEnabledPayloads() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var current3 = RouterFixtures.json3()
        env.transport.on(3) { req in
            if req.method == "POST" {
                for (k, v) in req.payload where !["cmd", "method", "sessionId", "token"].contains(k) {
                    current3[k] = v
                }
                return ["success": true, "message": "0"]
            }
            return current3
        }

        let repo = LanRepository(session: env.session, writer: env.writer)

        // Invalid pool outside LAN subnet & reversed range must be blocked locally.
        let badSubnet = await repo.saveLanDhcpSettings(
            lanIp: "192.168.1.1",
            netMask: "255.255.255.0",
            dhcpEnabled: true,
            ipBegin: "192.168.2.100",
            ipEnd: "192.168.2.200",
            expireTime: "24h",
            primaryDns: "1.1.1.1",
            secondaryDns: "8.8.8.8"
        )
        XCTAssertFalse(badSubnet.isOk)

        let badRange = await repo.saveLanDhcpSettings(
            lanIp: "192.168.1.1",
            netMask: "255.255.255.0",
            dhcpEnabled: true,
            ipBegin: "192.168.1.200",
            ipEnd: "192.168.1.100",
            expireTime: "24h",
            primaryDns: "",
            secondaryDns: ""
        )
        XCTAssertFalse(badRange.isOk)
        XCTAssertEqual(env.transport.sent(3, method: "POST").count, 0)

        let okRes = await repo.saveLanDhcpSettings(
            lanIp: "10.0.0.1",
            netMask: "255.255.255.0",
            dhcpEnabled: true,
            ipBegin: "10.0.0.50",
            ipEnd: "10.0.0.150",
            expireTime: "12h",
            primaryDns: "1.1.1.1",
            secondaryDns: "8.8.8.8"
        )
        XCTAssertEqual(okRes.value?.lanIp, "10.0.0.1")
        XCTAssertEqual(okRes.value?.ipBegin, "10.0.0.50")
        let post = try XCTUnwrap(env.transport.sent(3, method: "POST").first)
        assertPayloadKeys(post, exactDataKeys: [
            "lanIp", "netMask", "dhcpServer", "ipBegin", "ipEnd", "expireTime",
            "main_dns", "vice_dns",
            "bindPort0", "ipv6_mode", "ipv6_startIp", "ipv6_endIp",
            "ipv6_main_dns", "ipv6_vice_dns", "relay_sw", "mtu", "domain", "supportList", "lanMark"
        ])
        XCTAssertEqual(post.payload["dhcpServer"] as? String, "1")
        XCTAssertEqual(post.payload["expireTime"] as? String, "12h")
    }

    func testLanStaticLeasesValidationMacNormalizationBindingSyncAndApplyFilter() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var storedDatas: [[String: Any]] = []
        env.transport.on(115) { req in
            if req.method == "POST" {
                storedDatas = req.payload["datas"] as? [[String: Any]] ?? []
                return ["success": true, "message": "0"]
            }
            return ["success": true, "datas": storedDatas]
        }

        let repo = LanRepository(session: env.session, writer: env.writer)

        // Multicast MAC, duplicate IP, duplicate MAC all rejected locally
        let writeRes1 = await repo.saveStaticLeases([StaticDhcpLease(ip: "192.168.1.50", mac: "01:11:22:33:44:55")])
        XCTAssertFalse(writeRes1.isOk)
        let writeRes2 = await repo.saveStaticLeases([
            StaticDhcpLease(ip: "192.168.1.50", mac: "AA:BB:CC:11:22:33"),
            StaticDhcpLease(ip: "192.168.1.50", mac: "AA:BB:CC:11:22:44")
        ])
        XCTAssertFalse(writeRes2.isOk)
        let writeRes3 = await repo.saveStaticLeases([
            StaticDhcpLease(ip: "192.168.1.50", mac: "AA:BB:CC:11:22:33"),
            StaticDhcpLease(ip: "192.168.1.51", mac: "aa:bb:cc:11:22:33")
        ])
        XCTAssertFalse(writeRes3.isOk)
        XCTAssertEqual(env.transport.sent(115, method: "POST").count, 0)

        // Without syncIpMacBinding: writes 115 + 20 (no 24)
        let savedNoSync = await repo.saveStaticLeases(
            [StaticDhcpLease(ip: "192.168.1.50", mac: "aa:bb:cc:11:22:33")],
            syncIpMacBinding: false
        )
        XCTAssertEqual(savedNoSync.value, [StaticDhcpLease(ip: "192.168.1.50", mac: "AA:BB:CC:11:22:33")])
        let p115 = try XCTUnwrap(env.transport.sent(115, method: "POST").first)
        assertPayloadKeys(p115, exactDataKeys: ["datas"])
        let row115 = try XCTUnwrap((p115.payload["datas"] as? [[String: Any]])?.first)
        XCTAssertEqual(row115["mac"] as? String, "AA:BB:CC:11:22:33")
        XCTAssertEqual(env.transport.sent(24, method: "POST").count, 0)
        XCTAssertEqual(env.transport.sent(20, method: "POST").count, 1)

        // With syncIpMacBinding: writes 115 + 24 + 20
        env.transport.clearRequests()
        let savedSync = await repo.saveStaticLeases(
            [StaticDhcpLease(ip: "192.168.1.60", mac: "cc:dd:ee:44:55:66")],
            syncIpMacBinding: true
        )
        XCTAssertTrue(savedSync.isOk)
        let p24 = try XCTUnwrap(env.transport.sent(24, method: "POST").first)
        assertPayloadKeys(p24, exactDataKeys: ["datas"])
        let row24 = try XCTUnwrap((p24.payload["datas"] as? [[String: Any]])?.first)
        XCTAssertEqual(Set(row24.keys), ["ip", "mac", "ippro"])
        XCTAssertEqual(row24["mac"] as? String, "CC:DD:EE:44:55:66")
        XCTAssertEqual(row24["ippro"] as? String, "IPV4")
        XCTAssertEqual(env.transport.sent(20, method: "POST").count, 1)
    }
}
