import Foundation

@MainActor
public final class WifiRepository: ObservableObject {
    private let session: RouterSession
    private let writer: SettingsWriter
    private let routerModelProvider: () -> RouterModel

    @Published public private(set) var config = WifiRadioConfig()
    @Published public private(set) var bandDetails = WifiBandDetails()
    @Published public private(set) var adv24g: WifiAdvancedBandConfig?
    @Published public private(set) var adv5g: WifiAdvancedBandConfig?
    @Published public private(set) var power411: WifiPower411Config?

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
        config = WifiRadioConfig()
        bandDetails = WifiBandDetails()
        adv24g = nil
        adv5g = nil
        power411 = nil
    }

    public static func isWifiReady(status: String, model: RouterModel) -> Bool {
        if status == "1" { return true }
        return !model.requiresWifiReadyFlag && status.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    @discardableResult
    public func loadWifiConfig() async -> RouterResult<WifiRadioConfig> {
        let res24 = await session.execute(cmd: 2, method: "GET", extra: ["subcmd": 0])
        let res5 = await session.execute(cmd: 211, method: "GET", extra: ["subcmd": 0])
        if case .notLoggedIn(let msg) = res24 { return .notLoggedIn(msg) }
        if case .notLoggedIn(let msg) = res5 { return .notLoggedIn(msg) }
        guard case .ok(let j24) = res24 else { return res24.castFailure() }
        guard case .ok(let j5) = res5 else { return res5.castFailure() }
        let parsed = RouterParsers.parseWifiConfig(json24g: j24, json5g: j5)
        self.config = parsed
        return .ok(parsed)
    }

    @discardableResult
    public func loadWifiBandDetails() async -> RouterResult<WifiBandDetails> {
        let res80 = await session.execute(cmd: 80, method: "GET")
        let j80 = res80.getOrNull() ?? [:]
        let forbidSsids = Self.splitForbidList(CodecHelpers.str(j80, "wifi_ssid_forbid"))
        let forbidKeys = Self.splitForbidList(CodecHelpers.str(j80, "wifi_pwd_forbid"))

        let res24 = await session.execute(cmd: 2, method: "GET", extra: ["subcmd": 0])
        let res5 = await session.execute(cmd: 211, method: "GET", extra: ["subcmd": 0])
        if case .notLoggedIn(let msg) = res24 { return .notLoggedIn(msg) }
        if case .notLoggedIn(let msg) = res5 { return .notLoggedIn(msg) }
        guard case .ok(let j24) = res24 else { return res24.castFailure() }
        guard case .ok(let j5) = res5 else { return res5.castFailure() }

        let b24 = RouterParsers.parseWifiBandStatus(j24)
        let b5 = RouterParsers.parseWifiBandStatus(j5)
        let details = WifiBandDetails(band24g: b24, band5g: b5, forbidSsids: forbidSsids, forbidKeys: forbidKeys)
        self.bandDetails = details
        self.config = RouterParsers.parseWifiConfig(json24g: j24, json5g: j5)
        return .ok(details)
    }

    /// Toggles 2.4 GHz or 5 GHz Wi-Fi while guarding against shutting off the last active radio.
    public func setWifiEnabled(band: WifiBand, enabled: Bool) async -> RouterResult<String> {
        let stateWord = enabled ? "on" : "off"
        let other: WifiBand = (band == .band24g) ? .band5g : .band24g

        let curRes = await session.execute(cmd: band.cmd, method: "GET", extra: ["subcmd": 0])
        guard case .ok(let current) = curRes else { return curRes.castFailure() }
        if current["wifiOpen"] == nil {
            let msg = CodecHelpers.nonBlankStr(current, "message") ?? "Could not read \(band.label) Wi-Fi settings"
            return .badResponse(message: msg, rawBody: "")
        }
        if (CodecHelpers.str(current, "wifiOpen") == "1") == enabled {
            return .ok("\(band.label) Wi-Fi is already \(stateWord)")
        }

        if !enabled {
            let otherRes = await session.execute(cmd: other.cmd, method: "GET", extra: ["subcmd": 0])
            guard case .ok(let otherJson) = otherRes, otherJson["wifiOpen"] != nil else {
                return .badResponse(message: "Could not confirm \(other.label) is on, so \(band.label) was left on.", rawBody: "")
            }
            if CodecHelpers.str(otherJson, "wifiOpen") != "1" {
                return .badResponse(
                    message: "\(other.label) is off. Turning off \(band.label) too would disconnect every wireless device, including this phone. Turn on \(other.label) first.",
                    rawBody: ""
                )
            }
        }

        let res = await writer.write(
            WriteSpec<String>(
                cmd: band.cmd,
                readExtra: ["subcmd": 0],
                buildPayload: { cur in
                    var payload: [String: Any] = [
                        "subcmd": 0,
                        "wifiOpen": enabled ? "1" : "0",
                        "broadcast": CodecHelpers.str(cur, "broadcast", fallback: "1"),
                        "ssid": CodecHelpers.str(cur, "ssid"),
                        "key": CodecHelpers.str(cur, "key"),
                        "authenticationType": CodecHelpers.str(cur, "authenticationType", fallback: "2")
                    ]
                    if cur["wifiSames"] != nil {
                        payload["wifiSames"] = CodecHelpers.str(cur, "wifiSames", fallback: "0")
                    }
                    if cur["maxStaNum"] != nil {
                        payload["maxStaNum"] = CodecHelpers.str(cur, "maxStaNum")
                    }
                    return payload
                },
                verify: { rb in
                    rb["wifiOpen"] != nil && (CodecHelpers.str(rb, "wifiOpen") == "1") == enabled
                },
                parseResult: { _ in "\(band.label) Wi-Fi turned \(stateWord), confirmed by router" },
                writeTimeoutSeconds: 20.0,
                verifyRetries: 10,
                verifyDelaySeconds: 2.0,
                allowEmptyWriteReply: true
            )
        )
        if case .ok = res {
            config = WifiRadioConfig(
                enabled24g: band == .band24g ? enabled : config.enabled24g,
                ssid24g: config.ssid24g,
                channel24g: config.channel24g,
                enabled5g: band == .band5g ? enabled : config.enabled5g,
                ssid5g: config.ssid5g,
                channel5g: config.channel5g
            )
        }
        return res
    }

    @discardableResult
    public func saveWifiBandConfig(
        band: WifiBand,
        ssid: String,
        key: String,
        authenticationType: String,
        visibleBroadcast: Bool,
        wifiSames: Bool = false,
        applySameToBothBands: Bool = false
    ) async -> RouterResult<WifiBandDetails> {
        let cleanSsid = ssid.trimmingCharacters(in: .whitespacesAndNewlines)
        if let ssidErr = WifiAndLanValidators.validateSsid(cleanSsid, forbiddenSsids: bandDetails.forbidSsids) {
            return .badResponse(message: ssidErr, rawBody: "")
        }
        if let keyErr = WifiAndLanValidators.validateWifiPassword(key, authenticationType: authenticationType, forbiddenKeys: bandDetails.forbidKeys) {
            return .badResponse(message: keyErr, rawBody: "")
        }

        let encodedSsid = CodecHelpers.encodeBase64Utf8(cleanSsid)
        let targets: [WifiBand] = applySameToBothBands ? [.band24g, .band5g] : [band]

        for target in targets {
            let writeRes = await writer.write(
                WriteSpec<WifiBandStatus>(
                    cmd: target.cmd,
                    readExtra: ["subcmd": 0],
                    buildPayload: { cur in
                        var payload: [String: Any] = [
                            "subcmd": 0,
                            "wifiOpen": CodecHelpers.str(cur, "wifiOpen", fallback: "1"),
                            "ssid": encodedSsid,
                            "key": authenticationType == "0" ? CodecHelpers.str(cur, "key") : key,
                            "authenticationType": authenticationType,
                            "broadcast": visibleBroadcast ? "1" : "0",
                            "wifiSames": (applySameToBothBands || wifiSames) ? "1" : "0"
                        ]
                        let maxSta = CodecHelpers.str(cur, "maxStaNum")
                        if !maxSta.isEmpty { payload["maxStaNum"] = maxSta }
                        return payload
                    },
                    verify: { rb in
                        CodecHelpers.str(rb, "ssid") == encodedSsid &&
                            CodecHelpers.str(rb, "authenticationType") == authenticationType &&
                            (CodecHelpers.str(rb, "broadcast", fallback: "1") != "0") == visibleBroadcast
                    },
                    parseResult: { RouterParsers.parseWifiBandStatus($0) },
                    writeTimeoutSeconds: 20.0,
                    verifyRetries: 8,
                    verifyDelaySeconds: 1.5,
                    allowEmptyWriteReply: true
                )
            )
            if !writeRes.isOk { return writeRes.castFailure() }
        }
        return await loadWifiBandDetails()
    }

    @discardableResult
    public func loadWifiAdvanced(band: WifiBand) async -> RouterResult<WifiAdvancedBandConfig> {
        let res = await session.execute(cmd: band.advancedCmd, method: "GET", timeoutSeconds: 6.0)
        guard case .ok(let json) = res else { return res.castFailure() }
        let parsed = Self.parseWifiAdvanced(json, band: band)
        if band == .band24g { adv24g = parsed } else { adv5g = parsed }
        return .ok(parsed)
    }

    @discardableResult
    public func saveWifiAdvanced(band: WifiBand, config cfg: WifiAdvancedBandConfig) async -> RouterResult<WifiAdvancedBandConfig> {
        if cfg.clientStaReadOnly {
            return .badResponse(message: cfg.staLimitPrompt.isEmpty ? "Station limit is locked by operator" : cfg.staLimitPrompt, rawBody: "")
        }
        guard (1...cfg.maxNumLimit).contains(cfg.maxNum) else {
            return .badResponse(message: "Max connected stations must be between 1 and \(cfg.maxNumLimit)", rawBody: "")
        }
        let model = routerModelProvider()
        let effectiveBandwidth: String = {
            if band == .band5g && cfg.bandWidth == "4" && (!cfg.dfsSwitch || !model.supports160Mhz5g) {
                return "3"
            }
            return cfg.bandWidth
        }()

        let res = await writer.write(
            WriteSpec<WifiAdvancedBandConfig>(
                cmd: band.advancedCmd,
                buildPayload: { cur in
                    var payload: [String: Any] = [
                        "wifiOpen": cfg.wifiOpen ? "1" : "0",
                        "channel": cfg.channel,
                        "bandWidth": effectiveBandwidth,
                        "maxNum": "\(cfg.maxNum)",
                        "apIsolate": cfg.apIsolate ? "1" : "0",
                        "txPower": cfg.txPower
                    ]
                    if band == .band5g {
                        payload["dfs_switch"] = cfg.dfsSwitch ? "1" : "0"
                    }
                    for keepKey in ["countryCode", "wifi_workMode"] {
                        let v = CodecHelpers.str(cur, keepKey)
                        if !v.isEmpty { payload[keepKey] = v }
                    }
                    return payload
                },
                verify: { rb in
                    CodecHelpers.str(rb, "bandWidth") == effectiveBandwidth &&
                        (Int(CodecHelpers.str(rb, "maxNum")) == cfg.maxNum)
                },
                parseResult: { Self.parseWifiAdvanced($0, band: band) },
                writeTimeoutSeconds: 20.0,
                verifyRetries: 5,
                verifyDelaySeconds: 1.5,
                allowEmptyWriteReply: true
            )
        )
        if case .ok(let saved) = res {
            if band == .band24g { adv24g = saved } else { adv5g = saved }
        }
        return res
    }

    @discardableResult
    public func loadWifiPower411() async -> RouterResult<WifiPower411Config> {
        let res = await session.execute(cmd: 411, method: "GET", timeoutSeconds: 5.0)
        guard case .ok(let json) = res else { return res.castFailure() }
        let cfg = WifiPower411Config(
            txPower24g: CodecHelpers.firstNonBlank(json, keys: ["txPower"], defaultValue: "15"),
            txPower5g: CodecHelpers.firstNonBlank(json, keys: ["txPower5g", "txPower"], defaultValue: "15")
        )
        self.power411 = cfg
        return .ok(cfg)
    }

    @discardableResult
    public func saveWifiPower411(_ txPower: String) async -> RouterResult<WifiPower411Config> {
        let clean = txPower.trimmingCharacters(in: .whitespacesAndNewlines)
        guard ["15", "50", "100"].contains(clean) else {
            return .badResponse(message: "Invalid TX power level", rawBody: "")
        }
        let res = await writer.write(
            WriteSpec<WifiPower411Config>(
                cmd: 411,
                buildPayload: { _ in ["txPower": clean, "txPower5g": clean] },
                verify: { rb in CodecHelpers.str(rb, "txPower") == clean },
                parseResult: { rb in
                    WifiPower411Config(
                        txPower24g: CodecHelpers.firstNonBlank(rb, keys: ["txPower"], defaultValue: clean),
                        txPower5g: CodecHelpers.firstNonBlank(rb, keys: ["txPower5g"], defaultValue: clean)
                    )
                },
                writeTimeoutSeconds: 20.0,
                verifyRetries: 5,
                verifyDelaySeconds: 1.5,
                allowEmptyWriteReply: true
            )
        )
        if case .ok(let saved) = res { self.power411 = saved }
        return res
    }

    private func checkWifiInitReady() async -> RouterResult<Unit>? {
        let res = await session.execute(cmd: 417, method: "GET", timeoutSeconds: 5.0)
        guard case .ok(let json) = res else { return res.castFailure() }
        if !Self.isWifiReady(status: CodecHelpers.str(json, "wifiStatus"), model: routerModelProvider()) {
            return .badResponse(message: "Wi-Fi radio is still initializing; please retry in a moment.", rawBody: "")
        }
        return nil
    }

    private static func splitForbidList(_ raw: String) -> [String] {
        raw.split(whereSeparator: { $0 == "," || $0 == ";" })
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    private static func parseWifiAdvanced(_ json: [String: Any], band: WifiBand) -> WifiAdvancedBandConfig {
        let maxLimKey = (band == .band24g) ? "maxNum24Limit" : "maxNumLimit"
        let limit = Int(CodecHelpers.str(json, maxLimKey)) ?? 64
        let rawMax = Int(CodecHelpers.str(json, "maxNum")) ?? 32
        return WifiAdvancedBandConfig(
            wifiOpen: CodecHelpers.str(json, "wifiOpen", fallback: "1") == "1",
            countryCode: CodecHelpers.str(json, "countryCode"),
            workMode: CodecHelpers.firstNonBlank(json, keys: ["wifi_workMode"], defaultValue: "0"),
            channel: CodecHelpers.firstNonBlank(json, keys: ["channel"], defaultValue: "0"),
            bandWidth: CodecHelpers.firstNonBlank(json, keys: ["bandWidth"], defaultValue: "0"),
            txPower: CodecHelpers.firstNonBlank(json, keys: ["txPower"], defaultValue: "15"),
            maxNum: min(max(rawMax, 1), max(limit, 1)),
            maxNumLimit: max(limit, 1),
            apIsolate: CodecHelpers.str(json, "apIsolate") == "1",
            dfsSwitch: CodecHelpers.str(json, "dfs_switch") == "1",
            clientStaReadOnly: CodecHelpers.str(json, "clientStaReadOnly") == "1",
            staLimitPrompt: CodecHelpers.str(json, "staLimitPrompt")
        )
    }
}
