import Foundation

@MainActor
public final class MobileRepository: ObservableObject {
    private let session: RouterSession
    private let writer: SettingsWriter
    private let routerModelProvider: () -> RouterModel

    @Published public private(set) var trafficLimit: TrafficLimitSettings?
    @Published public private(set) var mobileAdvanced = MobileAdvancedConfig()

    public init(
        session: RouterSession,
        writer: SettingsWriter,
        routerModelProvider: @escaping () -> RouterModel = { .unknown }
    ) {
        self.session = session
        self.writer = writer
        self.routerModelProvider = routerModelProvider
    }

    public func reset() {
        trafficLimit = nil
        mobileAdvanced = MobileAdvancedConfig()
    }

    public func setMobileDataEnabled(_ enabled: Bool) async -> RouterResult<Unit> {
        let target = enabled ? "1" : "0"
        return await writer.write(
            WriteSpec<Unit>(
                cmd: 222,
                readCmd: 218,
                buildPayload: { _ in ["dialMode": target] },
                verify: { rb in CodecHelpers.str(rb, "dialMode") == target },
                parseResult: { _ in Unit() },
                verifyRetries: 5,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
    }

    public func setFlightModeEnabled(_ enabled: Bool) async -> RouterResult<Unit> {
        let target = enabled ? "1" : "0"
        return await writer.write(
            WriteSpec<Unit>(
                cmd: 226,
                readCmd: 218,
                buildPayload: { _ in ["flightMode": target] },
                verify: { rb in CodecHelpers.str(rb, "flightMode") == target },
                parseResult: { _ in Unit() },
                verifyRetries: 5,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
    }

    @discardableResult
    public func loadTrafficLimit() async -> RouterResult<TrafficLimitSettings> {
        let res = await session.execute(cmd: 337, method: "GET")
        guard case .ok(let json) = res else { return res.castFailure() }
        let parsed = Self.parseTrafficLimit(json, swapDirections: routerModelProvider().swapsMonthlyDirections)
        self.trafficLimit = parsed
        return .ok(parsed)
    }

    @discardableResult
    public func saveTrafficLimit(enabled: Bool, size: String, unitCode: String, startDate: Int) async -> RouterResult<TrafficLimitSettings> {
        let cleanSize = size.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !enabled || (Int(cleanSize).map { (0...99999).contains($0) } == true) else {
            return .badResponse(message: "Limit size must be 0–99999", rawBody: "")
        }
        guard (1...28).contains(startDate) else {
            return .badResponse(message: "Billing start day must be 1–28", rawBody: "")
        }
        let swap = routerModelProvider().swapsMonthlyDirections
        let unitLabel = Self.normalizeUnitCode(unitCode)
        let res = await writer.write(
            WriteSpec<TrafficLimitSettings>(
                cmd: 337,
                buildPayload: { cur in
                    [
                        "limitSwitch": enabled ? "1" : "0",
                        "limitSize": enabled ? cleanSize : "0",
                        "flow_limit_unit": unitLabel,
                        "startDate": "\(startDate)",
                        "warn_percentage": CodecHelpers.firstNonBlank(cur, keys: ["warn_percentage"], defaultValue: "80")
                    ]
                },
                verify: { rb in
                    let parsed = Self.parseTrafficLimit(rb, swapDirections: swap)
                    return parsed.limitEnabled == enabled && parsed.startDate == startDate
                },
                parseResult: { Self.parseTrafficLimit($0, swapDirections: swap) },
                verifyRetries: 4,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true
            )
        )
        if case .ok(let saved) = res { self.trafficLimit = saved }
        return res
    }

    /// Writes `cmd 337` with `statisticsReset: "1"` and explicit `usedFlow` in MB.
    @discardableResult
    public func calibrateTrafficStatistics(targetUsedMb: Double) async -> RouterResult<TrafficLimitSettings> {
        guard targetUsedMb.isFinite, targetUsedMb >= 0 else {
            return .badResponse(message: "Calibration total cannot be negative", rawBody: "")
        }
        let swap = routerModelProvider().swapsMonthlyDirections
        let formatted = Self.formatDecimalMb(targetUsedMb)
        let res = await writer.write(
            WriteSpec<TrafficLimitSettings>(
                cmd: 337,
                buildPayload: { _ in
                    ["statisticsReset": "1", "usedFlow": formatted]
                },
                verify: { rb in
                    let p = Self.parseTrafficLimit(rb, swapDirections: swap)
                    return abs(p.totalUsedMb - targetUsedMb) <= max(1.0, targetUsedMb * 0.02)
                },
                parseResult: { Self.parseTrafficLimit($0, swapDirections: swap) },
                verifyRetries: 4,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
        if case .ok(let saved) = res { self.trafficLimit = saved }
        return res
    }

    /// Clears router monthly traffic counters (`cmd 337` POST `{ statisticsReset: "1" }`).
    @discardableResult
    public func clearTrafficStatistics() async -> RouterResult<TrafficLimitSettings> {
        let swap = routerModelProvider().swapsMonthlyDirections
        let res = await writer.write(
            WriteSpec<TrafficLimitSettings>(
                cmd: 337,
                buildPayload: { _ in ["statisticsReset": "1"] },
                verify: { rb in Self.parseTrafficLimit(rb, swapDirections: swap).totalUsedMb <= 1.0 },
                parseResult: { Self.parseTrafficLimit($0, swapDirections: swap) },
                verifyRetries: 4,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
        if case .ok(let saved) = res { self.trafficLimit = saved }
        return res
    }

    @discardableResult
    public func loadMobileAdvanced() async -> RouterResult<MobileAdvancedConfig> {
        let r218 = await session.execute(cmd: 218, method: "GET")
        let r256 = await session.execute(cmd: 256, method: "GET")
        if case .notLoggedIn(let msg) = r218 { return .notLoggedIn(msg) }
        guard case .ok(let j218) = r218 else { return r218.castFailure() }
        let j256 = r256.getOrNull() ?? [:]

        let cfg = MobileAdvancedConfig(
            networkMode: CodecHelpers.firstNonBlank(j256, keys: ["networkMode"], defaultValue: CodecHelpers.firstNonBlank(j218, keys: ["networkMode"], defaultValue: "1C")),
            displayMode: CodecHelpers.firstNonBlank(j256, keys: ["display_mode"], defaultValue: "1C"),
            mode5g: CodecHelpers.firstNonBlank(j218, keys: ["mode5g"], defaultValue: "0"),
            lteCa: CodecHelpers.str(j218, "lteCA", fallback: "1") == "1",
            nrCa: CodecHelpers.str(j218, "nrCA", fallback: "1") == "1",
            roamingEnable: CodecHelpers.str(j218, "roamingEnable") == "1",
            mobileDataOn: CodecHelpers.str(j218, "dialMode", fallback: "1") == "1",
            flightModeOn: CodecHelpers.str(j218, "flightMode", fallback: "0") == "1"
        )
        self.mobileAdvanced = cfg
        return .ok(cfg)
    }

    @discardableResult
    public func setNetworkMode(_ modeCode: String, flags: RouterFeatureFlags) async -> RouterResult<MobileAdvancedConfig> {
        if flags.lockPlmnFlag {
            return .badResponse(message: "Network mode is locked by carrier PLMN policy", rawBody: "")
        }
        let clean = modeCode.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard !clean.isEmpty else {
            return .badResponse(message: "Select a valid network mode", rawBody: "")
        }
        let res = await writer.write(
            WriteSpec<Unit>(
                cmd: 256,
                buildPayload: { _ in ["networkMode": clean] },
                verify: { rb in CodecHelpers.str(rb, "networkMode").uppercased() == clean },
                parseResult: { _ in Unit() },
                verifyRetries: 5,
                verifyDelaySeconds: 1.5,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
        if !res.isOk { return res.castFailure() }
        return await loadMobileAdvanced()
    }

    @discardableResult
    public func setLteCa(_ enabled: Bool) async -> RouterResult<MobileAdvancedConfig> {
        let target = enabled ? "1" : "0"
        let res = await writer.write(
            WriteSpec<Unit>(
                cmd: 226,
                readCmd: 218,
                buildPayload: { _ in ["lteCA": target] },
                verify: { rb in CodecHelpers.str(rb, "lteCA") == target },
                parseResult: { _ in Unit() },
                verifyRetries: 4,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
        if !res.isOk { return res.castFailure() }
        return await loadMobileAdvanced()
    }

    @discardableResult
    public func setNrCa(_ enabled: Bool) async -> RouterResult<MobileAdvancedConfig> {
        let target = enabled ? "1" : "0"
        let res = await writer.write(
            WriteSpec<Unit>(
                cmd: 226,
                readCmd: 218,
                buildPayload: { _ in ["nrCA": target] },
                verify: { rb in CodecHelpers.str(rb, "nrCA") == target },
                parseResult: { _ in Unit() },
                verifyRetries: 4,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
        if !res.isOk { return res.castFailure() }
        return await loadMobileAdvanced()
    }

    @discardableResult
    public func setRoaming(_ enabled: Bool) async -> RouterResult<MobileAdvancedConfig> {
        let target = enabled ? "1" : "0"
        let res = await writer.write(
            WriteSpec<Unit>(
                cmd: 220,
                readCmd: 218,
                buildPayload: { _ in ["roamingEnable": target] },
                verify: { rb in CodecHelpers.str(rb, "roamingEnable") == target },
                parseResult: { _ in Unit() },
                verifyRetries: 4,
                verifyDelaySeconds: 1.0,
                allowEmptyWriteReply: true,
                skipPreRead: true
            )
        )
        if !res.isOk { return res.castFailure() }
        return await loadMobileAdvanced()
    }

    private static func parseTrafficLimit(_ json: [String: Any], swapDirections: Bool) -> TrafficLimitSettings {
        let dlKey = swapDirections ? "ul_mon_flow" : "dl_mon_flow"
        let ulKey = swapDirections ? "dl_mon_flow" : "ul_mon_flow"
        let dlMb = CodecHelpers.doubleVal(CodecHelpers.str(json, dlKey)) ?? 0.0
        let ulMb = CodecHelpers.doubleVal(CodecHelpers.str(json, ulKey)) ?? 0.0
        return TrafficLimitSettings(
            limitEnabled: CodecHelpers.str(json, "limitSwitch") == "1",
            limitSize: CodecHelpers.str(json, "limitSize", fallback: "0"),
            unitCode: unitToCode(CodecHelpers.str(json, "flow_limit_unit")),
            startDate: min(max(Int(CodecHelpers.str(json, "startDate")) ?? 1, 1), 28),
            dlMonthMb: dlMb,
            ulMonthMb: ulMb
        )
    }

    private static func unitToCode(_ raw: String) -> String {
        let up = raw.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        switch up {
        case "0", "MB": return "0"
        case "2", "TB": return "2"
        default: return "1"
        }
    }

    private static func normalizeUnitCode(_ code: String) -> String {
        switch code.uppercased() {
        case "0", "MB": return "0"
        case "2", "TB": return "2"
        default: return "1"
        }
    }

    private static func formatDecimalMb(_ value: Double) -> String {
        if value.truncatingRemainder(dividingBy: 1.0) == 0 {
            return String(format: "%.0f", value)
        }
        return String(format: "%.2f", value)
            .replacingOccurrences(of: #"0+$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\.$"#, with: "", options: .regularExpression)
    }
}
