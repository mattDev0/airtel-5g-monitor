import Foundation
import Combine

public enum ActiveSettingsSheet: String, Identifiable {
    case wifi24g
    case wifi5g
    case wifiQr
    case wifiAdvanced
    case wifiPower
    case mobileNetwork
    case lanDhcp
    case connection
    public var id: String { rawValue }
}

@MainActor
public final class SettingsHubViewModel: ObservableObject {
    private let container: AppContainer
    private var cancellables: Set<AnyCancellable> = []
    private var lastLoadedProfileId: String?

    @Published public private(set) var profiles: [RouterProfile] = []
    @Published public private(set) var activeProfileId: String = RouterProfiles.legacyId
    @Published public private(set) var routerHost: String = "192.168.1.1"
    @Published public private(set) var username: String = "user"
    @Published public private(set) var hasSavedPassword: Bool = false
    @Published public private(set) var routerModel: RouterModel = .unknown
    @Published public private(set) var pollIntervalSeconds: Double = 2.0
    @Published public private(set) var themePreference: ThemePreference = .system
    @Published public private(set) var speedUnit: SpeedUnitPreference = .mbps
    @Published public private(set) var maskSensitiveInfo: Bool = true
    @Published public private(set) var unreadSmsCount: Int = 0

    @Published public private(set) var featureFlags = RouterFeatureFlags()
    @Published public private(set) var wifiDetails = WifiBandDetails()
    @Published public private(set) var adv24g: WifiAdvancedBandConfig?
    @Published public private(set) var adv5g: WifiAdvancedBandConfig?
    @Published public private(set) var power411: WifiPower411Config?

    @Published public private(set) var mobileAdvanced = MobileAdvancedConfig()
    @Published public private(set) var networkModeSummary: String = "--"
    @Published public private(set) var networkModeLabel: String = "--"
    @Published public private(set) var lanConfig = LanConfig()

    @Published public private(set) var sheetLoading = false
    @Published public private(set) var sheetSaving = false
    @Published public var sheetError: String?
    @Published public var activeSheet: ActiveSettingsSheet?

    public init(container: AppContainer) {
        self.container = container
        sync()

        container.preferences.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.statusRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.featureFlagRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.wifiRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.mobileRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.lanRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.preferences.$activeProfileId
            .removeDuplicates()
            .dropFirst()
            .sink { [weak self] _ in
                Task { @MainActor in
                    self?.lastLoadedProfileId = nil
                    self?.ensureLoaded()
                }
            }
            .store(in: &cancellables)
    }

    private func sync() {
        let p = container.preferences
        profiles = p.profiles
        activeProfileId = p.activeProfileId
        routerHost = p.routerHost
        username = p.username
        hasSavedPassword = p.hasSavedPassword
        routerModel = container.profileCoordinator.currentModel()
        pollIntervalSeconds = p.pollIntervalSeconds
        themePreference = p.themePreference
        speedUnit = p.speedUnitPreference
        maskSensitiveInfo = p.maskSensitiveInfo

        featureFlags = container.featureFlagRepository.flags
        wifiDetails = container.wifiRepository.bandDetails
        adv24g = container.wifiRepository.adv24g
        adv5g = container.wifiRepository.adv5g
        power411 = container.wifiRepository.power411

        mobileAdvanced = container.mobileRepository.mobileAdvanced
        lanConfig = container.lanRepository.lanConfig
        unreadSmsCount = container.statusRepository.routerState?.unreadSmsCount ?? container.smsRepository.unreadCount

        if let r = container.statusRepository.routerState {
            networkModeSummary = Self.buildNetworkModeSummary(r)
            let code = r.networkModeSnapshot.networkMode
            networkModeLabel = code.isEmpty ? NetworkModeCatalog.labelFor(mobileAdvanced.networkMode) : NetworkModeCatalog.labelFor(code)
        } else {
            networkModeLabel = NetworkModeCatalog.labelFor(mobileAdvanced.networkMode)
        }
    }

    public func ensureLoaded() {
        let activeId = container.preferences.activeProfileId
        guard lastLoadedProfileId != activeId else { return }
        lastLoadedProfileId = activeId
        Task {
            if !container.featureFlagRepository.flags.isLoaded {
                _ = await container.featureFlagRepository.load()
            }
            _ = await container.wifiRepository.loadWifiBandDetails()
            _ = await container.lanRepository.loadLanConfig()
        }
    }

    public func storedPassword() -> String {
        container.preferences.password
    }

    public func switchProfile(_ id: String) {
        container.profileCoordinator.switchTo(id: id)
        if let profile = container.preferences.profiles.first(where: { $0.id == id }) {
            container.emitStatusMessage("Switched to \(profile.label)")
        }
    }

    public func deleteProfile(_ id: String) {
        let label = container.preferences.profiles.first(where: { $0.id == id })?.label ?? "router"
        if container.profileCoordinator.delete(id: id) {
            container.emitStatusMessage("Removed \(label)")
        }
    }

    public func saveConnection(host: String, username: String, password: String) {
        let cleanHost = AppPreferencesStore.normalizeHost(host)
        let cleanUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
        container.preferences.updateConnectionSettings(
            host: cleanHost,
            username: cleanUser.isEmpty ? "admin" : cleanUser,
            password: password
        )
        container.profileCoordinator.onRouterLoginSaved()
        container.resetRouterCaches()
        container.emitStatusMessage("Router connection settings updated")
        activeSheet = nil
    }

    public func setPollInterval(_ seconds: Double) {
        container.preferences.setPollInterval(seconds)
        container.pollingCoordinator.onIntervalChanged()
    }

    public func setThemePreference(_ pref: ThemePreference) {
        container.preferences.setThemePreference(pref)
    }

    public func setSpeedUnitPreference(_ unit: SpeedUnitPreference) {
        container.preferences.setSpeedUnitPreference(unit)
    }

    public func setMaskSensitiveInfo(_ mask: Bool) {
        container.preferences.setMaskSensitiveInfo(mask)
    }

    public func openSheet(_ sheet: ActiveSettingsSheet) {
        sheetError = nil
        activeSheet = sheet
        switch sheet {
        case .wifi24g, .wifi5g, .wifiQr:
            runLoad { await self.container.wifiRepository.loadWifiBandDetails() }
        case .wifiAdvanced:
            runLoad {
                _ = await self.container.wifiRepository.loadWifiAdvanced(band: .band24g)
                return await self.container.wifiRepository.loadWifiAdvanced(band: .band5g)
            }
        case .wifiPower:
            runLoad { await self.container.wifiRepository.loadWifiPower411() }
        case .mobileNetwork:
            runLoad { await self.container.mobileRepository.loadMobileAdvanced() }
        case .lanDhcp:
            runLoad { await self.container.lanRepository.loadLanConfig() }
        case .connection:
            break
        }
    }

    public func toggleWifiBandEnabled(_ band: WifiBand, enabled: Bool) {
        runSave(successMsg: nil) {
            let res = await self.container.wifiRepository.setWifiEnabled(band: band, enabled: enabled)
            if case .ok(let msg) = res {
                self.container.emitStatusMessage(msg)
                return .ok(Unit())
            }
            return res.castFailure()
        }
    }

    public func saveWifiBand(
        band: WifiBand,
        ssid: String,
        key: String,
        authType: String,
        hidden: Bool,
        sameSsidBothBands: Bool
    ) {
        runSave(successMsg: "\(band.label) Wi-Fi settings saved", dismiss: true) {
            await self.container.wifiRepository.saveWifiBandConfig(
                band: band,
                ssid: ssid,
                key: key,
                authenticationType: authType,
                visibleBroadcast: !hidden,
                wifiSames: sameSsidBothBands,
                applySameToBothBands: sameSsidBothBands
            )
        }
    }

    public func saveWifiAdvanced(band: WifiBand, config: WifiAdvancedBandConfig) {
        runSave(successMsg: "\(band.label) radio settings saved") {
            await self.container.wifiRepository.saveWifiAdvanced(band: band, config: config)
        }
    }

    public func saveWifiPower411(_ level: String) {
        runSave(successMsg: "Wi-Fi TX power updated") {
            await self.container.wifiRepository.saveWifiPower411(level)
        }
    }

    public func setNetworkMode(_ code: String) {
        runSave(successMsg: "Preferred network mode updated") {
            await self.container.mobileRepository.setNetworkMode(code, flags: self.featureFlags)
        }
    }

    public func setLteCa(_ enabled: Bool) {
        runSave(successMsg: "LTE Carrier Aggregation \(enabled ? "enabled" : "disabled")") {
            await self.container.mobileRepository.setLteCa(enabled)
        }
    }

    public func setNrCa(_ enabled: Bool) {
        runSave(successMsg: "5G NR Carrier Aggregation \(enabled ? "enabled" : "disabled")") {
            await self.container.mobileRepository.setNrCa(enabled)
        }
    }

    public func setRoaming(_ enabled: Bool) {
        runSave(successMsg: "Data roaming \(enabled ? "enabled" : "disabled")") {
            await self.container.mobileRepository.setRoaming(enabled)
        }
    }

    public func saveLanDhcp(_ cfg: LanConfig) {
        runSave(successMsg: "LAN & DHCP settings saved", dismiss: true) {
            await self.container.lanRepository.saveLanDhcpSettings(
                lanIp: cfg.lanIp,
                netMask: cfg.netMask,
                dhcpEnabled: cfg.dhcpEnabled,
                ipBegin: cfg.ipBegin,
                ipEnd: cfg.ipEnd,
                expireTime: cfg.expireTime,
                primaryDns: cfg.primaryDns,
                secondaryDns: cfg.secondaryDns
            )
        }
    }

    private func runLoad<T>(_ work: @escaping () async -> RouterResult<T>) {
        sheetLoading = true
        sheetError = nil
        Task {
            let res = await work()
            sheetLoading = false
            if !res.isOk {
                sheetError = res.errorMessage
            }
        }
    }

    private func runSave<T>(successMsg: String?, dismiss: Bool = false, _ work: @escaping () async -> RouterResult<T>) {
        guard !sheetSaving else { return }
        sheetSaving = true
        sheetError = nil
        Task {
            let res = await work()
            sheetSaving = false
            if res.isOk {
                if let successMsg { container.emitStatusMessage(successMsg) }
                if dismiss { activeSheet = nil }
                container.pollingCoordinator.triggerImmediateRefresh(includeSlow: false)
            } else {
                sheetError = res.errorMessage
            }
        }
    }

    public static func buildNetworkModeSummary(_ router: RouterState) -> String {
        let modeRaw = router.cellular.networkType.trimmingCharacters(in: .whitespacesAndNewlines)
        let mode = modeRaw.isEmpty ? router.networkModeSnapshot.networkMode : modeRaw
        var parts: [String] = [mode.isEmpty ? "--" : mode]
        let is5gActive = mode.range(of: "5G", options: .caseInsensitive) != nil
        if is5gActive {
            switch router.networkModeSnapshot.mode5g {
            case "0": parts.append("5G mode: SA + NSA")
            case "1": parts.append("5G mode: SA")
            case "2": parts.append("5G mode: NSA")
            default: break
            }
        }
        var ca: [String] = []
        if router.networkModeSnapshot.lteCa { ca.append("LTE CA") }
        if router.networkModeSnapshot.nrCa { ca.append("NR CA") }
        if !ca.isEmpty { parts.append(ca.joined(separator: " + ")) }
        if router.networkModeSnapshot.roamingEnable { parts.append("Roaming") }
        return parts.joined(separator: " • ")
    }
}
