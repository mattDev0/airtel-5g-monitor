import Foundation

public enum NetworkToolMode: String, CaseIterable, Identifiable, Sendable {
    case ping
    case traceroute

    public var id: String { rawValue }
    public var subcmd: Int { self == .ping ? 0 : 2 }
    public var label: String { self == .ping ? "Ping" : "Traceroute" }
}

@MainActor
public final class SystemRepository: ObservableObject {
    private let session: RouterSession
    private let writer: SettingsWriter
    private let preferences: AppPreferencesStore
    private let routerModelProvider: () -> RouterModel

    @Published public private(set) var aboutInfo = RouterAboutInfo()
    @Published public private(set) var logs: [LogEntry] = []
    @Published public private(set) var logSettings = LogSettings()
    @Published public private(set) var scheduledReboot = ScheduledRebootConfig()

    public init(
        session: RouterSession,
        writer: SettingsWriter,
        preferences: AppPreferencesStore,
        routerModelProvider: @escaping () -> RouterModel = { .unknown }
    ) {
        self.session = session
        self.writer = writer
        self.preferences = preferences
        self.routerModelProvider = routerModelProvider
    }

    public func reset() {
        aboutInfo = RouterAboutInfo()
        logs = []
        logSettings = LogSettings()
        scheduledReboot = ScheduledRebootConfig()
    }

    @discardableResult
    public func loadAboutInfo() async -> RouterResult<RouterAboutInfo> {
        let r207 = await session.execute(cmd: 207, method: "GET")
        let r133 = await session.execute(cmd: 133, method: "GET")
        let r113 = await session.execute(cmd: 113, method: "GET")
        let r1018 = await session.execute(cmd: 1018, method: "GET")
        if case .notLoggedIn(let msg) = r207 { return .notLoggedIn(msg) }
        guard r207.isOk || r133.isOk || r113.isOk else { return r207.castFailure() }

        let j207 = r207.getOrNull() ?? [:]
        let j133 = r133.getOrNull() ?? [:]
        let j113 = r113.getOrNull() ?? [:]
        let row1018 = r1018.getOrNull().flatMap { RouterParsers.parseLatestChartRow($0) } ?? [:]

        func pick(_ keys: [String], defaultValue: String = "-") -> String {
            for key in keys {
                if let v = CodecHelpers.nonBlankStr(j207, key) { return v }
                if let v = CodecHelpers.nonBlankStr(j133, key) { return v }
                if let v = CodecHelpers.nonBlankStr(j113, key) { return v }
            }
            return defaultValue
        }

        let hw = RouterParsers.parseHardwareMetrics(chartRow: row1018, deviceInfo207: j207)
        let rawUptime = pick(["uptime", "up_time", "sys_uptime"], defaultValue: "")
        let formattedUptime = rawUptime.isEmpty
            ? "-"
            : Phase1Parsers.formatDurationText(rawUptime)

        let rawRates = CodecHelpers.firstNonBlank(j207, keys: ["negotiatton_rate", "negotiation_rate", "lan_rate"], defaultValue: "")
        let rates = Self.parseLinkRates(rawRates)

        let parsed = RouterAboutInfo(
            oduModel: pick(["board_type", "real_device", "REAL_DEVICE_5G", "device_model", "model"], defaultValue: "ZLT Router"),
            iduModel: pick(["idu_dev_type", "idu_model", "product_model"]),
            hardwareVersion: pick(["hwversion", "hw_version"]),
            firmwareVersion: pick(["real_fwversion", "fake_version", "version", "swversion", "firmware_version"]),
            buildDate: pick(["build_date", "build_time"]),
            uptimeText: formattedUptime,
            cpuUsage: "\(Int(hw.cpuUsage.rounded()))%",
            temperature: hw.temperature,
            memoryText: hw.memory,
            imei: pick(["module_imei", "imei", "IMEI"]),
            imsi: pick(["IMSI", "imsi"]),
            iccid: pick(["ICCID", "iccid"]),
            serialNumber: pick(["device_sn", "sn", "serial_number"]),
            msisdn: pick(["device_msisdn", "msisdn", "phone_num"]),
            eid: pick(["eid", "EID"]),
            iduMac: pick(["idu_device_mac", "idu_mac", "wan_mac"]),
            lanMac: pick(["lan_mac", "mac"]),
            linkRates: rates
        )
        self.aboutInfo = parsed
        return .ok(parsed)
    }

    @discardableResult
    public func loadSystemLogs() async -> RouterResult<[LogEntry]> {
        let res = await session.executeRaw(cmd: 17, method: "GET", timeoutSeconds: 10.0)
        guard case .ok(let raw) = res else { return res.castFailure() }
        let entries = Self.parseSystemLogEntries(raw)
        self.logs = entries
        return .ok(entries)
    }

    @discardableResult
    public func clearSystemLogs() async -> RouterResult<Unit> {
        let res = await writer.write(
            WriteSpec<Unit>(
                cmd: 17,
                buildPayload: { _ in ["subcmd": 1] },
                verify: { _ in true },
                parseResult: { _ in Unit() },
                skipPreRead: true,
                skipVerifyRead: true,
                postAccepted: { _ in true }
            )
        )
        if res.isOk {
            self.logs = []
        }
        return res
    }

    @discardableResult
    public func loadLogSettings() async -> RouterResult<LogSettings> {
        let r322 = await session.execute(cmd: 322, method: "GET")
        if case .notLoggedIn(let msg) = r322 { return .notLoggedIn(msg) }
        guard case .ok(let j322) = r322 else { return r322.castFailure() }

        let sizeBytes = Int(CodecHelpers.str(j322, "logSize", fallback: "200000")) ?? 200_000
        let parsed = LogSettings(
            saveLogEnabled: sizeBytes > 0,
            logSizeKb: max(1, sizeBytes / 1000),
            logGrade: LogGrade.fromRaw(CodecHelpers.str(j322, "logGrade", fallback: "0"))
        )
        self.logSettings = parsed
        return .ok(parsed)
    }

    @discardableResult
    public func saveLogSettings(logSizeKb: Int, logGrade: LogGrade) async -> RouterResult<LogSettings> {
        if let err = SensitiveFormatters.validateLogSizeKb("\(logSizeKb)") {
            return .badResponse(message: err, rawBody: "")
        }
        let targetSizeBytes = logSizeKb * 1000
        let res = await writer.write(
            WriteSpec<LogSettings>(
                cmd: 322,
                buildPayload: { _ in
                    ["logGrade": logGrade.rawValue, "logSize": targetSizeBytes]
                },
                verify: { rb in
                    let pSize = Int(CodecHelpers.str(rb, "logSize", fallback: "0")) ?? 0
                    let pGrade = LogGrade.fromRaw(CodecHelpers.str(rb, "logGrade", fallback: "0"))
                    return pSize == targetSizeBytes && pGrade == logGrade
                },
                parseResult: { rb in
                    let pSize = Int(CodecHelpers.str(rb, "logSize", fallback: "200000")) ?? 200_000
                    return LogSettings(
                        saveLogEnabled: pSize > 0,
                        logSizeKb: max(1, pSize / 1000),
                        logGrade: LogGrade.fromRaw(CodecHelpers.str(rb, "logGrade", fallback: "0"))
                    )
                },
                verifyRetries: 3,
                verifyDelaySeconds: 1.0,
                skipPreRead: true
            )
        )
        if case .ok(let saved) = res { self.logSettings = saved }
        return res
    }

    @discardableResult
    public func loadScheduledReboot() async -> RouterResult<ScheduledRebootConfig> {
        let res = await session.execute(cmd: 263, method: "GET")
        guard case .ok(let json) = res else { return res.castFailure() }
        let parsed = Self.parseScheduledReboot(json)
        self.scheduledReboot = parsed
        return .ok(parsed)
    }

    @discardableResult
    public func saveScheduledReboot(
        enabled: Bool,
        hour: Int,
        minute: Int,
        weekDays: String
    ) async -> RouterResult<ScheduledRebootConfig> {
        let cleanDays = weekDays.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        if enabled && cleanDays.isEmpty {
            return .badResponse(message: "Select at least one day of the week", rawBody: "")
        }
        let hh = String(format: "%02d", max(0, min(23, hour)))
        let mm = String(format: "%02d", max(0, min(59, minute)))
        let daysStr = enabled ? cleanDays.joined(separator: ",") : "0"

        let res = await writer.write(
            WriteSpec<ScheduledRebootConfig>(
                cmd: 263,
                buildPayload: { _ in
                    if enabled {
                        return [
                            "timrRestartSwitch": "1",
                            "restartHour": hh,
                            "restartMinute": mm,
                            "restartSecond": "00",
                            "restartWeek": daysStr
                        ]
                    } else {
                        return ["timrRestartSwitch": "0"]
                    }
                },
                verify: { rb in
                    let p = Self.parseScheduledReboot(rb)
                    return p.enabled == enabled && (!enabled || (p.timeHhMm == "\(hh):\(mm)" && p.weekDays == daysStr))
                },
                parseResult: { Self.parseScheduledReboot($0) },
                verifyRetries: 3,
                verifyDelaySeconds: 1.0,
                skipPreRead: true
            )
        )
        if case .ok(let saved) = res { self.scheduledReboot = saved }
        return res
    }

    @discardableResult
    public func rebootRouter() async -> RouterResult<Unit> {
        let res = await session.executePostWithFreshToken(
            cmd: 6,
            extra: ["rebootType": 1],
            timeoutSeconds: 10.0,
            allowEmptyReply: true
        )
        switch res {
        case .ok(let json):
            if json.isEmpty || (json["success"] as? Bool == true) || CodecHelpers.str(json, "message") == "success" {
                await session.resetSession()
                return .ok(Unit())
            }
            let msg = CodecHelpers.str(json, "message")
            return .badResponse(message: msg.isEmpty ? "Reboot rejected by router" : msg, rawBody: "")
        default:
            return res.castFailure()
        }
    }

    @discardableResult
    public func startNetworkTool(
        mode: NetworkToolMode,
        target: String,
        pingCount: Int = 4,
        tracePort: Int? = nil
    ) async -> RouterResult<Unit> {
        let cleanTarget = target.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTarget.isEmpty else {
            return .badResponse(message: "Enter a hostname or IP address", rawBody: "")
        }
        if let err = Phase71Validators.validateFilterUrl(cleanTarget), !NetworkFormatters.isIpv4(cleanTarget) {
            return .badResponse(message: err, rawBody: "")
        }

        var extra: [String: Any] = [
            "subcmd": mode.subcmd,
            "url": cleanTarget,
            "wan_index": ""
        ]
        if mode == .ping {
            extra["pingTimes"] = max(1, min(100, pingCount))
        } else {
            extra["stopped"] = "0"
            extra["port"] = tracePort ?? -1
        }

        let res = await session.executePostWithFreshToken(
            cmd: 168,
            extra: extra,
            timeoutSeconds: 10.0,
            allowEmptyReply: true
        )
        switch res {
        case .ok(let json):
            if json.isEmpty || (json["success"] as? Bool != false) {
                return .ok(Unit())
            }
            let msg = CodecHelpers.str(json, "message")
            return .badResponse(message: msg.isEmpty ? "Failed to start \(mode.label.lowercased())" : msg, rawBody: "")
        default:
            return res.castFailure()
        }
    }

    public func readNetworkToolOutput(mode: NetworkToolMode) async -> RouterResult<String> {
        let numeric = routerModelProvider().usesNumericDiagUrl
        let path: String
        if mode == .ping {
            path = numeric ? "1" : "/tmp/tzwww/pingrt"
        } else {
            path = numeric ? "2" : "/tmp/tzwww/tracepathrt"
        }
        let res = await session.executeRaw(
            cmd: 204,
            method: "GET",
            extra: ["url": path, "subcmd": 168],
            timeoutSeconds: 5.0
        )
        guard case .ok(let raw) = res else { return res }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || (trimmed.hasPrefix("{") && trimmed.contains("\"success\"")) {
            return .ok("")
        }
        return .ok(trimmed)
    }

    public func isTraceRunning() async -> Bool {
        let res = await session.execute(cmd: 168, method: "GET", extra: ["subcmd": 2], timeoutSeconds: 5.0)
        guard case .ok(let json) = res else { return false }
        return CodecHelpers.str(json, "message", fallback: "0") == "1"
    }

    @discardableResult
    public func stopNetworkTool(mode: NetworkToolMode) async -> RouterResult<Unit> {
        var extra: [String: Any] = ["subcmd": mode.subcmd, "url": "", "wan_index": ""]
        if mode == .ping {
            extra["pingTimes"] = 0
        } else {
            extra["stopped"] = "1"
            extra["port"] = -1
        }
        let res = await session.executePostWithFreshToken(
            cmd: 168,
            extra: extra,
            timeoutSeconds: 5.0,
            allowEmptyReply: true
        )
        return res.isOk ? .ok(Unit()) : res.castFailure()
    }

    // MARK: - Parsers

    public static func parseLinkRates(_ raw: String) -> [String] {
        let clean = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, clean != "-" else { return [] }
        return clean
            .split(whereSeparator: { $0 == ";" || $0 == "," || $0 == "\n" })
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    public static func parseSystemLogEntries(_ raw: String) -> [LogEntry] {
        let lines = raw
            .split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        let parsed: [LogEntry] = lines.compactMap { line in
            if line.hasPrefix("{") || line.hasPrefix("{\"cmd\"") {
                return nil
            }
            let parts = line.split(separator: " ", maxSplits: 3, omittingEmptySubsequences: true).map(String.init)
            if parts.count >= 4, parts[0].contains("-") && parts[1].contains(":") {
                return LogEntry(
                    time: "\(parts[0]) \(parts[1])",
                    type: parts[2].trimmingCharacters(in: CharacterSet(charactersIn: "[]")),
                    level: "",
                    message: parts[3]
                )
            }
            return LogEntry(message: line)
        }
        return parsed.reversed()
    }

    public static func parseScheduledReboot(_ json: [String: Any]) -> ScheduledRebootConfig {
        let enabled = CodecHelpers.str(json, "timrRestartSwitch") == "1"
        let hh = CodecHelpers.str(json, "restartHour", fallback: "03")
        let mm = CodecHelpers.str(json, "restartMinute", fallback: "00")
        let hPadded = hh.count == 1 ? "0\(hh)" : hh
        let mPadded = mm.count == 1 ? "0\(mm)" : mm
        let week = CodecHelpers.str(json, "restartWeek", fallback: "0")
        return ScheduledRebootConfig(
            enabled: enabled,
            timeHhMm: "\(hPadded):\(mPadded)",
            weekDays: week.isEmpty ? "0" : week
        )
    }
}
