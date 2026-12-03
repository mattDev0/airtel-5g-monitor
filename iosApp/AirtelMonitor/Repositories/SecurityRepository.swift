import Foundation

/// MAC filter repository (`cmd 23` + `cmd 28`/`30` default policy + `cmd 20` applyFilter),
/// used by Devices to block and unblock clients cleanly.
@MainActor
public final class SecurityRepository: ObservableObject {
    private let session: RouterSession
    private let writer: SettingsWriter

    @Published public private(set) var macFilters: [MacFilterRule] = []
    @Published public private(set) var defaultPolicy = DefaultFilterPolicy()

    public init(session: RouterSession, writer: SettingsWriter) {
        self.session = session
        self.writer = writer
    }

    public func reset() {
        macFilters = []
        defaultPolicy = DefaultFilterPolicy()
    }

    @discardableResult
    public func loadMacFilters() async -> RouterResult<[MacFilterRule]> {
        let res = await session.execute(cmd: 23, method: "GET", extra: ["getfun": true])
        guard case .ok(let json) = res else { return res.castFailure() }

        let def28 = await session.execute(cmd: 28, method: "GET").getOrNull()
        let has28 = ((def28?["datas"] as? [[String: Any]])?.isEmpty == false)
        let def30 = has28 ? nil : await session.execute(cmd: 30, method: "GET").getOrNull()
        if let defJson = has28 ? def28 : def30 {
            defaultPolicy = Self.parseDefaultPolicy(defJson)
        }
        let parsed = Self.parseMacFilters(json)
        self.macFilters = parsed
        return .ok(parsed)
    }

    @discardableResult
    public func saveMacFilters(_ rules: [MacFilterRule]) async -> RouterResult<[MacFilterRule]> {
        if rules.count > 32 {
            return .badResponse(message: "Maximum 32 MAC filter rules allowed", rawBody: "")
        }
        var seen = Set<String>()
        var normalized: [MacFilterRule] = []
        for rule in rules {
            guard let mac = Phase71Validators.normalizeMac(rule.mac) else {
                return .badResponse(message: "Invalid MAC address: \(rule.mac)", rawBody: "")
            }
            if let err = Phase71Validators.validateUnicastMac(mac) {
                return .badResponse(message: "\(mac): \(err)", rawBody: "")
            }
            if !seen.insert(mac).inserted {
                return .badResponse(message: "Duplicate MAC rule for \(mac)", rawBody: "")
            }
            normalized.append(MacFilterRule(
                mac: mac,
                remark: rule.remark.trimmingCharacters(in: .whitespacesAndNewlines),
                ippro: rule.ippro,
                enableRule: rule.enableRule,
                enableLink: defaultPolicy.isWhitelistMode
            ))
        }

        let datas: [[String: Any]] = normalized.map {
            [
                "mac": $0.mac,
                "remark": $0.remark,
                "ippro": $0.ippro,
                "enableRule": $0.enableRule,
                "enableLink": $0.enableLink
            ]
        }

        let res = await writer.write(
            WriteSpec<[MacFilterRule]>(
                cmd: 23,
                readExtra: ["getfun": true],
                buildPayload: { _ in ["datas": datas, "success": true] },
                verify: { rb in Self.parseMacFilters(rb).count == normalized.count },
                parseResult: { Self.parseMacFilters($0) },
                writeTimeoutSeconds: 15.0,
                verifyRetries: 3,
                verifyDelaySeconds: 1.0,
                skipPreRead: true
            )
        )
        if case .ok(let saved) = res {
            self.macFilters = saved
            _ = await writer.applyFilter()
        }
        return res
    }

    public static func parseMacFilters(_ json: [String: Any]) -> [MacFilterRule] {
        guard let rows = json["datas"] as? [[String: Any]] else { return [] }
        return rows.compactMap { r in
            let mac = CodecHelpers.str(r, "mac").uppercased()
            guard !mac.isEmpty else { return nil }
            return MacFilterRule(
                mac: mac,
                remark: CodecHelpers.str(r, "remark"),
                ippro: CodecHelpers.str(r, "ippro", fallback: "IPV4"),
                enableRule: boolVal(r["enableRule"], defaultVal: true),
                enableLink: boolVal(r["enableLink"], defaultVal: false)
            )
        }
    }

    public static func parseDefaultPolicy(_ json: [String: Any]) -> DefaultFilterPolicy {
        guard let rows = json["datas"] as? [[String: Any]], !rows.isEmpty else {
            return DefaultFilterPolicy()
        }
        let v4 = rows.first { CodecHelpers.str($0, "ippro").uppercased() == "IPV4" } ?? rows[0]
        let v6 = rows.first { CodecHelpers.str($0, "ippro").uppercased() == "IPV6" } ?? rows[0]
        return DefaultFilterPolicy(
            acceptAllV4: boolVal(v4["acceptAll"], defaultVal: true),
            acceptAllV6: boolVal(v6["acceptAll"], defaultVal: true),
            enableRuleV4: boolVal(v4["enableRule"], defaultVal: true),
            enableRuleV6: boolVal(v6["enableRule"], defaultVal: true)
        )
    }

    private static func boolVal(_ raw: Any?, defaultVal: Bool) -> Bool {
        if let b = raw as? Bool { return b }
        guard let raw, !(raw is NSNull) else { return defaultVal }
        let s = "\(raw)".trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if s == "1" || s == "true" { return true }
        if s == "0" || s == "false" { return false }
        return defaultVal
    }
}
