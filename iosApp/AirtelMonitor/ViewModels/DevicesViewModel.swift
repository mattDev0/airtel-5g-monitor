import Foundation
import Combine

@MainActor
public final class DevicesViewModel: ObservableObject {
    private let container: AppContainer
    private var cancellables: Set<AnyCancellable> = []
    private var lastLoadedPoliciesProfileId: String?

    @Published public private(set) var allDevices: [DeviceItem] = []
    @Published public private(set) var filteredDevices: [DeviceItem] = []
    @Published public private(set) var totalCount: Int = 0
    @Published public private(set) var onlineCount: Int = 0
    @Published public private(set) var offlineCount: Int = 0
    @Published public private(set) var wifi5gCount: Int = 0
    @Published public private(set) var wifi24gCount: Int = 0
    @Published public private(set) var lanCount: Int = 0

    @Published public var presenceFilter: DevicePresenceFilter = .all { didSet { recomputeFiltered() } }
    @Published public var filterMode: DeviceFilter = .all { didSet { recomputeFiltered() } }
    @Published public var sortMode: DeviceSort = .speed { didSet { recomputeFiltered() } }
    @Published public var searchQuery: String = "" { didSet { recomputeFiltered() } }

    @Published public var selectedDevice: DeviceItem?
    @Published public var renameTarget: DeviceItem?

    @Published public private(set) var staticLeases: [StaticDhcpLease] = []
    @Published public private(set) var staticLeasesSaving = false

    @Published public private(set) var macFilterRules: [MacFilterRule] = []
    @Published public private(set) var macAcceptAll = true
    @Published public private(set) var macFilterSaving = false
    @Published public private(set) var macFilterAccessDenied = false

    public init(container: AppContainer) {
        self.container = container
        syncFromContainer()

        container.statusRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.syncFromContainer() } }
            .store(in: &cancellables)
        container.deviceRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.syncFromContainer() } }
            .store(in: &cancellables)
        container.lanRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.syncFromContainer() } }
            .store(in: &cancellables)
        container.securityRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.syncFromContainer() } }
            .store(in: &cancellables)
        container.preferences.$activeProfileId
            .removeDuplicates()
            .dropFirst()
            .sink { [weak self] _ in
                Task { @MainActor in
                    self?.lastLoadedPoliciesProfileId = nil
                    self?.macFilterAccessDenied = false
                    self?.ensurePoliciesLoaded()
                }
            }
            .store(in: &cancellables)
    }

    private func syncFromContainer() {
        let raw = container.statusRepository.routerState?.devices ?? []
        allDevices = container.deviceRepository.enrichDevices(raw)
        staticLeases = container.lanRepository.staticLeases
        macFilterRules = container.securityRepository.macFilters
        macAcceptAll = container.securityRepository.defaultPolicy.acceptAllV4
        if let sel = selectedDevice {
            selectedDevice = allDevices.first(where: { $0.id == sel.id }) ?? sel
        }
        recomputeFiltered()
    }

    public func ensurePoliciesLoaded() {
        let activeId = container.preferences.activeProfileId
        guard lastLoadedPoliciesProfileId != activeId else { return }
        lastLoadedPoliciesProfileId = activeId
        Task {
            _ = await container.lanRepository.loadStaticLeases()
            let macRes = await container.securityRepository.loadMacFilters()
            if case .limitedAccess = macRes {
                macFilterAccessDenied = true
            } else if macRes.isOk {
                macFilterAccessDenied = false
            }
        }
    }

    private func recomputeFiltered() {
        totalCount = allDevices.count
        onlineCount = allDevices.filter(\.isOnline).count
        offlineCount = totalCount - onlineCount
        wifi5gCount = allDevices.filter { $0.band.contains("5") }.count
        wifi24gCount = allDevices.filter { $0.band.contains("2.4") }.count
        lanCount = allDevices.filter { Self.isLanBand($0.band) }.count

        let q = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let base = allDevices.filter { dev in
            let presenceMatch: Bool
            switch presenceFilter {
            case .all: presenceMatch = true
            case .online: presenceMatch = dev.isOnline
            case .offline: presenceMatch = !dev.isOnline
            }
            guard presenceMatch else { return false }

            let bandMatch: Bool
            switch filterMode {
            case .all: bandMatch = true
            case .wifi5g: bandMatch = dev.band.contains("5")
            case .wifi24g: bandMatch = dev.band.contains("2.4")
            case .lan: bandMatch = Self.isLanBand(dev.band)
            }
            guard bandMatch else { return false }

            if q.isEmpty { return true }
            return dev.displayName.lowercased().contains(q) ||
                dev.hostname.lowercased().contains(q) ||
                dev.ip.lowercased().contains(q) ||
                dev.mac.lowercased().contains(q) ||
                dev.vendor.lowercased().contains(q)
        }

        filteredDevices = base.sorted { a, b in
            if a.isOnline != b.isOnline { return a.isOnline && !b.isOnline }
            switch sortMode {
            case .speed:
                let sa = (Int(a.txRateMbps.filter(\.isNumber)) ?? 0) + (Int(a.rxRateMbps.filter(\.isNumber)) ?? 0)
                let sb = (Int(b.txRateMbps.filter(\.isNumber)) ?? 0) + (Int(b.rxRateMbps.filter(\.isNumber)) ?? 0)
                if sa != sb { return sa > sb }
                return a.displayName.localizedCaseInsensitiveCompare(b.displayName) == .orderedAscending
            case .name:
                return a.displayName.localizedCaseInsensitiveCompare(b.displayName) == .orderedAscending
            case .signal:
                if a.signalPercent != b.signalPercent { return a.signalPercent > b.signalPercent }
                return a.displayName.localizedCaseInsensitiveCompare(b.displayName) == .orderedAscending
            case .ip:
                return NetworkFormatters.ipv4ToUInt32(a.ip) < NetworkFormatters.ipv4ToUInt32(b.ip)
            }
        }
    }

    private static func isLanBand(_ band: String) -> Bool {
        band.localizedCaseInsensitiveContains("LAN") || band.localizedCaseInsensitiveContains("Ethernet")
    }

    public func isMacReserved(_ mac: String) -> Bool {
        guard let norm = Phase71Validators.normalizeMac(mac) else { return false }
        return staticLeases.contains { $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
    }

    public func isMacBlocked(_ mac: String) -> Bool {
        guard !macFilterAccessDenied, let norm = Phase71Validators.normalizeMac(mac) else { return false }
        if macAcceptAll {
            return macFilterRules.contains { $0.enableRule && !$0.enableLink && $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
        } else {
            return !macFilterRules.contains { $0.enableRule && $0.enableLink && $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
        }
    }

    public func saveAlias(_ alias: String, for device: DeviceItem) {
        container.deviceRepository.saveAlias(alias, for: device.id)
        container.statusRepository.reEnrichDevicesFromPreferences()
        container.emitStatusMessage("Saved label for \(device.hostname)")
        renameTarget = nil
    }

    public func clearAlias(for device: DeviceItem) {
        container.deviceRepository.clearAlias(for: device.id)
        container.statusRepository.reEnrichDevicesFromPreferences()
        container.emitStatusMessage("Cleared custom label")
        renameTarget = nil
    }

    public func toggleReserveStaticIp(for device: DeviceItem) {
        guard let norm = Phase71Validators.normalizeMac(device.mac), !device.ip.isEmpty else {
            container.emitStatusMessage("Device needs both IP and MAC to reserve a static IP")
            return
        }
        guard !staticLeasesSaving else { return }
        staticLeasesSaving = true
        Task {
            _ = await container.lanRepository.loadStaticLeases()
            var next = container.lanRepository.staticLeases
            let alreadyReserved = next.contains { $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
            if alreadyReserved {
                next.removeAll { $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
            } else {
                next.removeAll { $0.ip == device.ip }
                next.append(StaticDhcpLease(ip: device.ip, mac: norm))
            }
            let res = await container.lanRepository.saveStaticLeases(
                next,
                syncIpMacBinding: container.featureFlagRepository.flags.dhcpIpMacBindingSync
            )
            staticLeasesSaving = false
            if res.isOk {
                container.emitStatusMessage(
                    alreadyReserved
                        ? "Removed static IP for \(device.displayName)"
                        : "Reserved \(device.ip) for \(device.displayName)"
                )
            } else {
                container.emitStatusMessage(res.errorMessage ?? "Could not update static IP")
            }
        }
    }

    public func toggleBlockMac(for device: DeviceItem) {
        guard let norm = Phase71Validators.normalizeMac(device.mac) else {
            container.emitStatusMessage("Invalid device MAC address")
            return
        }
        guard !macFilterSaving else { return }
        macFilterSaving = true
        Task {
            let loadRes = await container.securityRepository.loadMacFilters()
            if case .limitedAccess = loadRes {
                macFilterSaving = false
                macFilterAccessDenied = true
                container.emitStatusMessage("Router account cannot modify MAC filter")
                return
            }
            let blocked = isMacBlocked(norm)
            var nextRules = container.securityRepository.macFilters
            if container.securityRepository.defaultPolicy.acceptAllV4 {
                if blocked {
                    nextRules.removeAll { $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
                } else {
                    nextRules.append(MacFilterRule(mac: norm, remark: device.displayName, ippro: "IPV4", enableRule: true, enableLink: false))
                }
            } else {
                if blocked {
                    nextRules.append(MacFilterRule(mac: norm, remark: device.displayName, ippro: "IPV4", enableRule: true, enableLink: true))
                } else {
                    nextRules.removeAll { $0.mac.caseInsensitiveCompare(norm) == .orderedSame }
                }
            }
            let res = await container.securityRepository.saveMacFilters(nextRules)
            macFilterSaving = false
            if res.isOk {
                container.emitStatusMessage(blocked ? "Allowed \(device.displayName)" : "Blocked \(device.displayName)")
            } else {
                container.emitStatusMessage(res.errorMessage ?? "MAC filter update failed")
            }
        }
    }
}
