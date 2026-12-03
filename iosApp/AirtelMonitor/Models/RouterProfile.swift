import Foundation

/// Mobile operator behind a router, detected from `cmd 80` (`PLMN`, `user_web_theme`, `web_logo_path`).
public enum RouterOperator: String, CaseIterable, Codable, Sendable, Equatable {
    case airtel = "AIRTEL"
    case mtn = "MTN"
    case unknown = "UNKNOWN"

    public var displayName: String {
        switch self {
        case .airtel: return "Airtel"
        case .mtn: return "MTN"
        case .unknown: return "Router"
        }
    }

    public var brandTitle: String {
        switch self {
        case .airtel: return "Airtel 5G"
        case .mtn: return "MTN 5G"
        case .unknown: return "5G Router"
        }
    }

    public var routerName: String {
        switch self {
        case .airtel: return "Airtel router"
        case .mtn: return "MTN router"
        case .unknown: return "router"
        }
    }

    public static func fromCmd80(plmn: String, webTheme: String, webLogoPath: String = "") -> RouterOperator {
        let theme = webTheme.lowercased()
        let logo = webLogoPath.lowercased()
        if plmn.hasPrefix("62130") || theme.contains("mtn") || logo.contains("mtn") {
            return .mtn
        }
        if plmn.hasPrefix("62120") || theme.contains("airtel") || logo.contains("airtel") {
            return .airtel
        }
        return .unknown
    }

    public static func fromName(_ name: String?) -> RouterOperator {
        guard let name else { return .unknown }
        return RouterOperator(rawValue: name) ?? .unknown
    }
}

/// ZLT hardware family. Firmware quirks are keyed by this; `.unknown` keeps the original X17M behaviour
/// so a router that hasn't reported its model yet acts exactly as before.
public enum RouterModel: String, CaseIterable, Codable, Sendable, Equatable {
    case x17m = "X17M"
    /// MTN outdoor unit (with a ZLT W154R PLUS indoor unit); web login is `admin`, which can't use locks.
    case x17u = "X17U"
    case x20 = "X20"
    case unknown = "UNKNOWN"

    public var displayName: String {
        switch self {
        case .x17m: return "ZLT X17M"
        case .x17u: return "ZLT X17U"
        case .x20: return "ZLT X20"
        case .unknown: return ""
        }
    }

    /// X17M swaps `cmd 337`'s per-direction monthly fields. The X20 and X17U report them the right way round.
    public var swapsMonthlyDirections: Bool {
        self == .x17m || self == .unknown
    }

    /// X17M reports `cmd 417` `wifiStatus == "1"` when ready; the X20 leaves it empty.
    public var requiresWifiReadyFlag: Bool {
        self != .x20
    }

    /// X20 WAN byte counters (`cmd 18`/`133`) don't count mobile data; speed comes from `cmd 205` `flow_dl`/`flow_ul`.
    public var speedFromFlowCounters: Bool {
        self == .x20
    }

    /// X17U's indoor unit (ZLT W154R PLUS) caps 5 GHz Wi-Fi channel width at 80 MHz (no 160 MHz).
    public var supports160Mhz5g: Bool {
        self != .x17u
    }

    /// Vue-UI firmware (MTN X17U / X20) reads ping/traceroute output via `cmd 204` with `url: "1"` / `"2"`
    /// instead of `/tmp/tzwww/pingrt` / `/tmp/tzwww/tracepathrt`.
    public var usesNumericDiagUrl: Bool {
        self == .x17u || self == .x20
    }

    public static func fromDeviceName(_ raw: String?) -> RouterModel {
        let name = (raw ?? "").uppercased()
        if name.contains("X20") { return .x20 }
        if name.contains("X17U") || name.contains("W154") { return .x17u }
        if name.contains("X17") || name.contains("W304") { return .x17m }
        return .unknown
    }

    public static func fromName(_ name: String?) -> RouterModel {
        guard let name else { return .unknown }
        return RouterModel(rawValue: name) ?? .unknown
    }

    /// Whether a saved router of model `saved` can be the router that reported `live`.
    public static func compatible(_ saved: RouterModel, _ live: RouterModel) -> Bool {
        saved == .unknown || live == .unknown || saved == live
    }
}

/// One saved router login. Passwords are stored per-profile in Keychain, never in JSON.
public struct RouterProfile: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public var routerOperator: RouterOperator
    public var model: RouterModel
    public var host: String
    public var username: String
    public var hasPassword: Bool

    public init(
        id: String,
        routerOperator: RouterOperator = .unknown,
        model: RouterModel = .unknown,
        host: String,
        username: String,
        hasPassword: Bool = false
    ) {
        self.id = id
        self.routerOperator = routerOperator
        self.model = model
        self.host = host
        self.username = username
        self.hasPassword = hasPassword
    }

    /// "MTN · ZLT X20", "Airtel", or the host when nothing has been detected yet.
    public var label: String {
        switch (routerOperator, model) {
        case (.unknown, .unknown): return host
        case (_, .unknown): return routerOperator.displayName
        case (.unknown, _): return model.displayName
        default: return "\(routerOperator.displayName) · \(model.displayName)"
        }
    }
}

/// Pure helpers for storing and editing the profile list.
public enum RouterProfiles {
    /// Id given to the profile migrated from the pre-profiles single router, so its stored data keeps its keys.
    public static let legacyId = "default"

    public static func encode(_ profiles: [RouterProfile]) -> String {
        guard let data = try? JSONEncoder().encode(profiles),
              let str = String(data: data, encoding: .utf8) else {
            return "[]"
        }
        return str
    }

    public static func decode(_ raw: String?) -> [RouterProfile] {
        guard let raw, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let data = raw.data(using: .utf8),
              let decoded = try? JSONDecoder().decode([RouterProfile].self, from: data) else {
            return []
        }
        return decoded.filter {
            !$0.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                !$0.host.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }
    }

    /// Where a login saved from onboarding goes: the profile with the same host and compatible model,
    /// else the active profile if it was never set up, else a new profile.
    public static func upsertLogin(
        profiles: [RouterProfile],
        activeId: String,
        activeIsSetUp: Bool,
        host: String,
        username: String,
        model: RouterModel = .unknown,
        newId: () -> String = { UUID().uuidString }
    ) -> (profiles: [RouterProfile], activeId: String) {
        let sameHost = profiles.first {
            $0.host.caseInsensitiveCompare(host) == .orderedSame && RouterModel.compatible($0.model, model)
        }
        let targetId: String?
        if let sameHost {
            targetId = sameHost.id
        } else if !activeIsSetUp && profiles.contains(where: { $0.id == activeId }) {
            targetId = activeId
        } else {
            targetId = nil
        }

        if let targetId {
            let updated = profiles.map { p -> RouterProfile in
                guard p.id == targetId else { return p }
                let hostChanged = p.host.caseInsensitiveCompare(host) != .orderedSame
                var copy = p
                copy.host = host
                copy.username = username
                copy.hasPassword = true
                if hostChanged {
                    copy.routerOperator = .unknown
                }
                if model != .unknown {
                    copy.model = model
                } else if hostChanged {
                    copy.model = .unknown
                }
                return copy
            }
            return (updated, targetId)
        }

        let id = newId()
        let added = RouterProfile(
            id: id,
            routerOperator: .unknown,
            model: model,
            host: host,
            username: username,
            hasPassword: true
        )
        return (profiles + [added], id)
    }
}

/// Picks the saved router that owns the Wi-Fi network the phone is on.
public enum RouterProfileResolver {
    public static func resolve(gatewayIp: String?, profiles: [RouterProfile]) -> RouterProfile? {
        let gw = (gatewayIp ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !gw.isEmpty else { return nil }
        if let exact = profiles.first(where: { cleanHost($0.host) == gw }) {
            return exact
        }
        guard let gwPrefix = ipv4Prefix24(gw) else { return nil }
        return profiles.first { ipv4Prefix24(cleanHost($0.host)) == gwPrefix }
    }

    /// Every saved router that could own `gatewayIp`: exact host matches, else same-/24 matches.
    public static func candidates(gatewayIp: String?, profiles: [RouterProfile]) -> [RouterProfile] {
        let gw = (gatewayIp ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !gw.isEmpty else { return [] }
        let exact = profiles.filter { cleanHost($0.host) == gw }
        if !exact.isEmpty { return exact }
        guard let gwPrefix = ipv4Prefix24(gw) else { return [] }
        return profiles.filter { ipv4Prefix24(cleanHost($0.host)) == gwPrefix }
    }

    /// Picks among `candidates` using the model the router reported (`live`).
    public static func pickByModel(
        candidates: [RouterProfile],
        live: RouterModel,
        activeId: String?
    ) -> RouterProfile? {
        guard !candidates.isEmpty else { return nil }
        if live == .unknown {
            return candidates.first(where: { $0.id == activeId }) ?? candidates.first
        }
        return candidates.first(where: { $0.model == live })
            ?? candidates.first(where: { $0.model == .unknown })
    }

    public static func cleanHost(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.lowercased().hasPrefix("http://") {
            s = String(s.dropFirst(7))
        } else if s.lowercased().hasPrefix("https://") {
            s = String(s.dropFirst(8))
        }
        if let slash = s.firstIndex(of: "/") {
            s = String(s[..<slash])
        }
        if let colon = s.firstIndex(of: ":") {
            s = String(s[..<colon])
        }
        return s
    }

    public static func ipv4Prefix24(_ ip: String) -> String? {
        let parts = ip.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        for part in parts {
            guard let n = Int(part), (0...255).contains(n) else { return nil }
        }
        return "\(parts[0]).\(parts[1]).\(parts[2])"
    }
}

/// Speed from cumulative MB counters that only move in coarse steps (used on ZLT X20).
public final class FlowRateWindow: @unchecked Sendable {
    private struct Sample {
        let timeMs: Int64
        let dlMb: Double
        let ulMb: Double
    }

    private let lock = NSLock()
    private let windowMs: Int64
    private var samples: [Sample] = []

    public init(windowMs: Int64 = 10_000) {
        self.windowMs = windowMs
    }

    public func reset() {
        lock.lock()
        defer { lock.unlock() }
        samples.removeAll()
    }

    /// Adds a reading and returns `(downloadKBps, uploadKBps)`.
    public func add(nowMs: Int64, dlMb: Double, ulMb: Double) -> (dlKbps: Double, ulKbps: Double) {
        lock.lock()
        defer { lock.unlock() }
        guard dlMb.isFinite, ulMb.isFinite else { return (0.0, 0.0) }
        if let last = samples.last, dlMb < last.dlMb || ulMb < last.ulMb || nowMs <= last.timeMs {
            samples.removeAll()
        }
        samples.append(Sample(timeMs: nowMs, dlMb: dlMb, ulMb: ulMb))
        while samples.count > 2 && nowMs - samples[1].timeMs >= windowMs {
            samples.removeFirst()
        }
        guard let first = samples.first, samples.count >= 2 else { return (0.0, 0.0) }
        let dt = Double(nowMs - first.timeMs) / 1000.0
        guard dt >= 1.0 else { return (0.0, 0.0) }
        let dl = max(0.0, (dlMb - first.dlMb) * 1024.0 / dt)
        let ul = max(0.0, (ulMb - first.ulMb) * 1024.0 / dt)
        return (dl, ul)
    }
}
