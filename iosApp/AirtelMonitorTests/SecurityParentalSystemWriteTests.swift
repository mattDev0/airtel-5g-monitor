import Foundation
import XCTest
@testable import AirtelMonitor

@MainActor
final class SecurityParentalSystemWriteTests: XCTestCase {

    func testSecurityMacFilterCmd23ValidationNormalizationAndApplyFilter() async throws {
        let env = makeTestEnv()
        defer { env.cleanup() }

        var macDatas: [[String: Any]] = []
        env.transport.on(23) { req in
            if req.method == "POST" {
                macDatas = req.payload["datas"] as? [[String: Any]] ?? []
                return ["success": true, "message": "0"]
            }
            return ["success": true, "datas": macDatas]
        }
        env.transport.on(28, method: "GET") { _ in
            ["success": true, "datas": [["ippro": "IPV4", "acceptAll": true, "enableRule": true]]]
        }
        env.transport.on(20, method: "POST") { _ in ["success": true] }

        let repo = SecurityRepository(session: env.session, writer: env.writer)
        let loadRes = await repo.loadMacFilters()
        XCTAssertTrue(loadRes.isOk)
        XCTAssertTrue(repo.defaultPolicy.acceptAllV4)

        // Invalid & multicast MAC rejected locally
        let badMac = await repo.saveMacFilters([MacFilterRule(mac: "not-a-mac", remark: "Bad")])
        XCTAssertFalse(badMac.isOk)
        let multicast = await repo.saveMacFilters([MacFilterRule(mac: "01:11:22:33:44:55", remark: "Mcast")])
        XCTAssertFalse(multicast.isOk)
        XCTAssertEqual(env.transport.sent(23, method: "POST").count, 0)

        // Valid rule normalizes uppercase, sends cmd 23 + cmd 20 applyFilter
        let ok = await repo.saveMacFilters([MacFilterRule(mac: "aa:bb:cc:11:22:33", remark: "Phone")])
        XCTAssertTrue(ok.isOk)
        let p23 = try XCTUnwrap(env.transport.sent(23, method: "POST").first)
        assertPayloadKeys(p23, exactDataKeys: ["datas", "success"])
        let row = try XCTUnwrap((p23.payload["datas"] as? [[String: Any]])?.first)
        XCTAssertEqual(row["mac"] as? String, "AA:BB:CC:11:22:33")
        XCTAssertEqual(env.transport.sent(20, method: "POST").count, 1)

        // LIMITED_ACCESS on cmd 23 propagates cleanly
        env.transport.on(23, method: "GET") { _ in ["success": false, "message": "LIMITED_ACCESS"] }
        let denied = await repo.loadMacFilters()
        if case .limitedAccess(let cmd, _) = denied {
            XCTAssertEqual(cmd, 23)
        } else {
            XCTFail("Expected .limitedAccess for cmd 23, got \(denied)")
        }
    }

    func testSystemAboutLogsSchedRebootAndNetworkTools() async throws {
        let env = makeTestEnv(username: "root", password: "OldPassword1")
        defer { env.cleanup() }

        var logSettings322: [String: Any] = ["success": true, "logSize": "200000", "logGrade": "4"]
        var schedState263: [String: Any] = ["success": true, "timrRestartSwitch": "0"]

        env.transport.on(207, method: "GET") { _ in RouterFixtures.json207() }
        env.transport.on(133, method: "GET") { _ in RouterFixtures.json133() }
        env.transport.on(113, method: "GET") { _ in ["success": true] }
        env.transport.on(1018, method: "GET") { _ in RouterFixtures.json1018() }
        env.transport.on(17, method: "POST") { _ in ["success": true] }
        env.transport.onText(17, method: "GET") { _ in "2026-11-15 10:00:00 [info] Link up\n" }
        env.transport.on(322) { req in
            if req.method == "POST" {
                logSettings322["logSize"] = "\(req.payload["logSize"] ?? "200000")"
                logSettings322["logGrade"] = req.payload["logGrade"]
                return ["success": true]
            }
            return logSettings322
        }
        env.transport.on(263) { req in
            if req.method == "POST" {
                for (k, v) in req.payload where !["cmd", "method", "sessionId", "token"].contains(k) {
                    schedState263[k] = v
                }
                return ["success": true]
            }
            return schedState263
        }
        env.transport.on(168) { req in
            if req.method == "GET" {
                return ["success": true, "message": "1"]
            }
            return ["success": true]
        }
        env.transport.onText(204, method: "GET") { _ in "PING 8.8.8.8: 4 packets transmitted, 4 received" }

        let repo = SystemRepository(session: env.session, writer: env.writer, preferences: env.preferences)

        // About & logs
        let about = await repo.loadAboutInfo()
        XCTAssertEqual(about.value?.oduModel, "ZLT X17M")
        XCTAssertEqual(about.value?.iduModel, "ZLT W304VA PRO")
        XCTAssertEqual(about.value?.firmwareVersion, "V1.2.3")
        let logsLoaded = await repo.loadSystemLogs()
        XCTAssertEqual(logsLoaded.value?.count, 1)
        let writeRes1 = await repo.clearSystemLogs()
        XCTAssertTrue(writeRes1.isOk)
        let p17Clr = try XCTUnwrap(env.transport.sent(17, method: "POST").first)
        assertPayloadKeys(p17Clr, exactDataKeys: ["subcmd"])
        XCTAssertEqual(p17Clr.payload["subcmd"] as? Int, 1)
        XCTAssertTrue(repo.logs.isEmpty)

        // Log settings 322 (KB -> bytes * 1000)
        let writeRes2 = await repo.saveLogSettings(logSizeKb: 0, logGrade: .info)
        XCTAssertFalse(writeRes2.isOk)
        let logRes = await repo.saveLogSettings(logSizeKb: 150, logGrade: .warning)
        XCTAssertEqual(logRes.value?.logSizeKb, 150)
        let p322 = try XCTUnwrap(env.transport.sent(322, method: "POST").first)
        assertPayloadKeys(p322, exactDataKeys: ["logGrade", "logSize"])
        XCTAssertEqual(p322.payload["logSize"] as? Int, 150_000)

        // Scheduled reboot 263
        let badSched = await repo.saveScheduledReboot(enabled: true, hour: 3, minute: 30, weekDays: "")
        XCTAssertFalse(badSched.isOk)
        let schedOn = await repo.saveScheduledReboot(enabled: true, hour: 3, minute: 30, weekDays: "1,3,5")
        XCTAssertEqual(schedOn.value?.enabled, true)
        XCTAssertEqual(schedOn.value?.timeHhMm, "03:30")
        let p263 = try XCTUnwrap(env.transport.sent(263, method: "POST").first)
        assertPayloadKeys(p263, exactDataKeys: ["timrRestartSwitch", "restartHour", "restartMinute", "restartSecond", "restartWeek"])

        // Ping & Traceroute: cmd 168 POSTs attach cmd 233 write token; cmd 204 uses GET + subcmd 168
        env.transport.clearRequests()
        let pingStart = await repo.startNetworkTool(mode: .ping, target: "8.8.8.8", pingCount: 4)
        XCTAssertTrue(pingStart.isOk)
        let p168Ping = try XCTUnwrap(env.transport.sent(168, method: "POST").first)
        assertPayloadKeys(p168Ping, exactDataKeys: ["subcmd", "url", "wan_index", "pingTimes"], requireToken: true)
        XCTAssertEqual(p168Ping.payload["subcmd"] as? Int, 0)
        XCTAssertEqual(p168Ping.payload["pingTimes"] as? Int, 4)

        let pingOut = await repo.readNetworkToolOutput(mode: .ping)
        XCTAssertTrue((pingOut.value ?? "").contains("4 received"))
        let p204 = try XCTUnwrap(env.transport.sent(204, method: "GET").first)
        XCTAssertEqual(p204.payload["url"] as? String, "/tmp/tzwww/pingrt")
        XCTAssertEqual(p204.payload["subcmd"] as? Int, 168)

        let traceRunning = await repo.isTraceRunning()
        XCTAssertTrue(traceRunning)

        let pingStop = await repo.stopNetworkTool(mode: .ping)
        XCTAssertTrue(pingStop.isOk)
        let p168Stop = try XCTUnwrap(env.transport.sent(168, method: "POST").last)
        assertPayloadKeys(p168Stop, exactDataKeys: ["subcmd", "url", "wan_index", "pingTimes"], requireToken: true)
        XCTAssertEqual(p168Stop.payload["pingTimes"] as? Int, 0)
    }
}
