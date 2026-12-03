import Foundation
import XCTest
@testable import AirtelMonitor

@MainActor
final class RouterProfilesAndX17uTests: XCTestCase {

    func testOperatorAndModelDetectionAndQuirks() {
        XCTAssertEqual(RouterOperator.fromCmd80(plmn: "62130", webTheme: ""), .mtn)
        XCTAssertEqual(RouterOperator.fromCmd80(plmn: "62120", webTheme: ""), .airtel)
        XCTAssertEqual(RouterOperator.fromCmd80(plmn: "", webTheme: "", webLogoPath: "/img/mtn_logo.png"), .mtn)
        XCTAssertEqual(RouterOperator.fromCmd80(plmn: "", webTheme: "airtel_ng"), .airtel)
        XCTAssertEqual(RouterOperator.fromCmd80(plmn: "", webTheme: ""), .unknown)

        XCTAssertEqual(RouterModel.fromDeviceName("ZLT X17M"), .x17m)
        XCTAssertEqual(RouterModel.fromDeviceName("ZLT W304VA PRO"), .x17m)
        XCTAssertEqual(RouterModel.fromDeviceName("ZLT X17U"), .x17u)
        XCTAssertEqual(RouterModel.fromDeviceName("ZLT W154R PLUS"), .x17u)
        XCTAssertEqual(RouterModel.fromDeviceName("ZLT X20"), .x20)
        XCTAssertEqual(RouterModel.fromDeviceName(""), .unknown)

        // Model quirks
        XCTAssertTrue(RouterModel.x17m.swapsMonthlyDirections)
        XCTAssertFalse(RouterModel.x20.swapsMonthlyDirections)
        XCTAssertFalse(RouterModel.x17u.swapsMonthlyDirections)

        XCTAssertTrue(RouterModel.x17m.requiresWifiReadyFlag)
        XCTAssertFalse(RouterModel.x20.requiresWifiReadyFlag)
        XCTAssertTrue(RouterModel.x17u.requiresWifiReadyFlag)

        XCTAssertFalse(RouterModel.x17m.speedFromFlowCounters)
        XCTAssertTrue(RouterModel.x20.speedFromFlowCounters)
        XCTAssertFalse(RouterModel.x17u.speedFromFlowCounters)

        XCTAssertTrue(RouterModel.x17m.supports160Mhz5g)
        XCTAssertTrue(RouterModel.x20.supports160Mhz5g)
        XCTAssertFalse(RouterModel.x17u.supports160Mhz5g)

        XCTAssertFalse(RouterModel.x17m.usesNumericDiagUrl)
        XCTAssertTrue(RouterModel.x20.usesNumericDiagUrl)
        XCTAssertTrue(RouterModel.x17u.usesNumericDiagUrl)
    }

    func testSharedGatewayIpProfilesDisambiguateByModel() {
        let initial = [
            RouterProfile(id: "default", routerOperator: .airtel, model: .x17m, host: "192.168.1.1", username: "root", hasPassword: true),
            RouterProfile(id: "x20", routerOperator: .mtn, model: .x20, host: "192.168.0.1", username: "root", hasPassword: true)
        ]

        // Saving an X17U at the same 192.168.0.1 creates a distinct profile rather than overwriting X20
        let added = RouterProfiles.upsertLogin(
            profiles: initial,
            activeId: "x20",
            activeIsSetUp: true,
            host: "192.168.0.1",
            username: "admin",
            model: .x17u,
            newId: { "x17u" }
        )
        XCTAssertEqual(added.profiles.count, 3)
        XCTAssertEqual(added.activeId, "x17u")

        let candidates = RouterProfileResolver.candidates(gatewayIp: "192.168.0.1", profiles: added.profiles)
        XCTAssertEqual(candidates.count, 2)
        XCTAssertEqual(RouterProfileResolver.pickByModel(candidates: candidates, live: .x20, activeId: "x17u")?.id, "x20")
        XCTAssertEqual(RouterProfileResolver.pickByModel(candidates: candidates, live: .x17u, activeId: "x20")?.id, "x17u")

        // Unknown live model keeps active candidate
        XCTAssertEqual(RouterProfileResolver.pickByModel(candidates: candidates, live: .unknown, activeId: "x17u")?.id, "x17u")
    }

    func testIdentityProbeAndCoordinatorLoginBlockAndPerProfileStorage() async {
        let suite = "RouterProfilesTests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let keychain = InMemoryKeychainStore()
        let prefs = AppPreferencesStore(defaults: defaults, keychain: keychain)

        prefs.saveRouterLogin(host: "192.168.1.1", username: "root", password: "pw1", model: .x17m)
        prefs.recordDailyUsageSample(monthlyUsedMb: 500)
        prefs.saveRouterLogin(host: "192.168.0.1", username: "root", password: "pw2", model: .x20)
        prefs.recordDailyUsageSample(monthlyUsedMb: 900)

        XCTAssertEqual(prefs.profiles.count, 2)
        XCTAssertEqual(prefs.routerHost, "192.168.0.1")
        XCTAssertEqual(prefs.password, "pw2")
        XCTAssertEqual(prefs.dailyUsageEntries.first?.endTotalMb, 900)

        let transport = TestRouterTransport()
        transport.on(80, method: "GET") { _ in ["success": true, "real_device": "ZLT X17U"] }
        let probe = RouterIdentityProbe(transport: transport)
        let probed = await probe.identify(host: "192.168.0.1")
        XCTAssertEqual(probed, .x17u)

        var routerChangedCount = 0
        let coord = RouterProfileCoordinator(
            preferences: prefs,
            featureFlagsProvider: { RouterFeatureFlags() },
            onActiveRouterChanged: { routerChangedCount += 1 },
            identify: { host in await probe.identify(host: host) }
        )

        // X17U answers at 192.168.0.1 while only X20 is saved -> mismatch blocks login and surfaces unknownGateway
        let matched = await coord.syncToGateway("192.168.0.1")
        XCTAssertNil(matched)
        XCTAssertEqual(coord.unknownGateway, "192.168.0.1")
        XCTAssertNotNil(coord.loginBlockReason())
        XCTAssertTrue(coord.loginBlockReason()?.contains("ZLT X17U") == true)

        // Saving X17U login clears mismatch and keeps X20 intact
        let x17uId = prefs.saveRouterLogin(host: "192.168.0.1", username: "admin", password: "pw3", model: .x17u)
        coord.onRouterLoginSaved()
        XCTAssertNil(coord.unknownGateway)
        XCTAssertNil(coord.loginBlockReason())
        XCTAssertEqual(prefs.profiles.count, 3)

        // Switching back to legacy profile restores its password & daily usage
        coord.switchTo(id: RouterProfiles.legacyId)
        XCTAssertEqual(prefs.password, "pw1")
        XCTAssertEqual(prefs.dailyUsageEntries.first?.endTotalMb, 500)
        XCTAssertGreaterThanOrEqual(routerChangedCount, 1)

        // Deleting X17U removes its profile cleanly
        XCTAssertTrue(coord.delete(id: x17uId))
        XCTAssertEqual(prefs.profiles.count, 2)
    }

    func testRouterSessionX17uLoginFailAndCooldown() async {
        let transport = TestRouterTransport()
        let nowBox = TestBox<TimeInterval>(1_000.0)
        transport.on(100, method: "POST") { _ in
            // X17U returns success: true with login_fail: "fail" and login_time: "300"
            ["success": true, "login_fail": "fail", "login_time": "300"]
        }

        let session = RouterSession(
            transport: transport,
            credentialsProvider: { RouterCredentials(host: "192.168.0.1", username: "root", password: "wrong") },
            clock: { nowBox.get() }
        )

        let r1 = await session.execute(cmd: 18, method: "GET")
        if case .notLoggedIn(let msg) = r1 {
            XCTAssertTrue(msg.contains("300 s"))
        } else {
            return XCTFail("Expected .notLoggedIn on login_fail, got \(r1)")
        }
        XCTAssertEqual(transport.sent(100, method: "POST").count, 1)

        // Implicit poll within cooldown (305s) must NOT hit cmd 100 again!
        nowBox.withLock { $0 += 120.0 }
        let r2 = await session.execute(cmd: 18, method: "GET")
        if case .notLoggedIn = r2 {
            // expected cached rejection
        } else {
            return XCTFail("Expected cached .notLoggedIn during cooldown")
        }
        XCTAssertEqual(transport.sent(100, method: "POST").count, 1)

        // Explicit login() bypasses cooldown and reaches router
        _ = await session.login()
        XCTAssertEqual(transport.sent(100, method: "POST").count, 2)
    }

    func testFlowRateWindowAndX20AndX17uRepositoryQuirks() async throws {
        // FlowRateWindow coarse steps
        let win = FlowRateWindow(windowMs: 10_000)
        XCTAssertEqual(win.add(nowMs: 0, dlMb: 100.0, ulMb: 10.0).dlKbps, 0.0, accuracy: 0.01)
        let r1 = win.add(nowMs: 2_000, dlMb: 104.0, ulMb: 11.0)
        XCTAssertEqual(r1.dlKbps, 2048.0, accuracy: 0.1)
        XCTAssertEqual(r1.ulKbps, 512.0, accuracy: 0.1)
        // Counter drop resets window instead of reporting negative rate
        let reset = win.add(nowMs: 4_000, dlMb: 1.0, ulMb: 0.5)
        XCTAssertEqual(reset.dlKbps, 0.0, accuracy: 0.01)

        // X17U: 160/161 LIMITED_ACCESS stops re-polling until resetState(), non-swapped monthly usage, numeric diag URL
        let env = makeTestEnv(host: "192.168.0.1", username: "admin", password: "admin")
        defer { env.cleanup() }

        env.transport.on(18, method: "GET") { _ in ["success": true, "rxBytes": "1000", "txBytes": "500"] }
        env.transport.on(205, method: "GET") { _ in RouterFixtures.json205Nsa() }
        env.transport.on(160, method: "GET") { _ in ["success": false, "message": "LIMITED_ACCESS"] }
        env.transport.on(161, method: "GET") { _ in ["success": false, "message": "LIMITED_ACCESS"] }
        env.transport.on(337, method: "GET") { _ in
            ["success": true, "limitSwitch": "0", "dl_mon_flow": "5000", "ul_mon_flow": "1000"]
        }
        env.transport.on(223, method: "GET") { _ in
            ["success": true, "dhcp_list_info": [
                ["mac": "AA:BB:CC:00:00:01", "ip": "192.168.0.1", "hostname": "*", "interface": "lan", "expires": "3600"]
            ]]
        }

        let statusRepo = StatusRepository(
            session: env.session,
            preferences: env.preferences,
            routerModelProvider: { .x17u },
            routerHostProvider: { "192.168.0.1" }
        )

        let first = await statusRepo.pollFast(forceSlow: true)
        XCTAssertTrue(first.isOk)
        // X17U does NOT swap monthly directions
        XCTAssertEqual(first.value?.monthlyUsage.dlMonthMb ?? -1, 5000.0, accuracy: 0.01)
        XCTAssertEqual(first.value?.monthlyUsage.ulMonthMb ?? -1, 1000.0, accuracy: 0.01)
        // Hostname "*" -> "Unknown Device" and active gateway IP tagged as router
        XCTAssertEqual(first.value?.devices.first?.hostname, "Unknown Device")
        XCTAssertEqual(first.value?.devices.first?.isRouter, true)

        XCTAssertEqual(env.transport.sent(160, method: "GET").count, 1)
        XCTAssertEqual(env.transport.sent(161, method: "GET").count, 1)

        // Second slow poll skips 160/161 after LIMITED_ACCESS
        _ = await statusRepo.pollFast(forceSlow: true)
        XCTAssertEqual(env.transport.sent(160, method: "GET").count, 1)
        XCTAssertEqual(env.transport.sent(161, method: "GET").count, 1)

        // X17U Wi-Fi 5G clamps 160 MHz ("4") to 80 MHz ("3") even when DFS is enabled
        var advState5: [String: Any] = ["success": true, "wifiOpen": "1", "channel": "36", "bandWidth": "3", "txPower": "100", "maxNum": "32", "maxNumLimit": "64", "apIsolate": "0", "dfs_switch": "1"]
        env.transport.on(231) { req in
            if req.method == "POST" {
                for k in ["bandWidth", "maxNum", "dfs_switch"] {
                    if let v = req.payload[k] { advState5[k] = v }
                }
                return ["success": true]
            }
            return advState5
        }
        let wifiRepo = WifiRepository(session: env.session, writer: env.writer, routerModelProvider: { .x17u })
        let advRes = await wifiRepo.saveWifiAdvanced(
            band: .band5g,
            config: WifiAdvancedBandConfig(bandWidth: "4", maxNum: 32, maxNumLimit: 64, dfsSwitch: true)
        )
        XCTAssertTrue(advRes.isOk)
        let p231 = try XCTUnwrap(env.transport.sent(231, method: "POST").first)
        XCTAssertEqual(p231.payload["bandWidth"] as? String, "3")
        XCTAssertTrue(WifiRepository.isWifiReady(status: "", model: .x20))
        XCTAssertFalse(WifiRepository.isWifiReady(status: "", model: .x17m))

        // X17U SystemRepository uses numeric diag URLs ("1"/"2") on cmd 204 GET
        env.transport.onText(204, method: "GET") { _ in "PING 8.8.8.8: 64 bytes" }
        let sysRepo = SystemRepository(session: env.session, writer: env.writer, preferences: env.preferences, routerModelProvider: { .x17u })
        _ = await sysRepo.readNetworkToolOutput(mode: .ping)
        _ = await sysRepo.readNetworkToolOutput(mode: .traceroute)
        let diagReqs = env.transport.sent(204, method: "GET")
        XCTAssertEqual(diagReqs.count, 2)
        XCTAssertEqual(diagReqs[0].payload["url"] as? String, "1")
        XCTAssertEqual(diagReqs[1].payload["url"] as? String, "2")
    }
}
