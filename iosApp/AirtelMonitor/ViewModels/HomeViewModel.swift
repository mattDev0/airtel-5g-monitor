import Foundation
import Combine

@MainActor
public final class HomeViewModel: ObservableObject {
    private let container: AppContainer
    private var cancellables: Set<AnyCancellable> = []
    private var lastLoadedWifiProfileId: String?

    @Published public private(set) var routerState: RouterState?
    @Published public private(set) var wifiRadios = WifiRadioConfig()
    @Published public private(set) var speedUnit: SpeedUnitPreference = .mbps
    @Published public private(set) var unreadSmsCount: Int = 0
    @Published public private(set) var networkActionBusy: Bool = false

    public init(container: AppContainer) {
        self.container = container
        sync()

        container.statusRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.wifiRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.preferences.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.preferences.$activeProfileId
            .removeDuplicates()
            .dropFirst()
            .sink { [weak self] _ in
                Task { @MainActor in
                    self?.lastLoadedWifiProfileId = nil
                    self?.ensureWifiRadiosLoaded()
                }
            }
            .store(in: &cancellables)
    }

    private func sync() {
        routerState = container.statusRepository.routerState
        wifiRadios = container.wifiRepository.config
        speedUnit = container.preferences.speedUnitPreference
        unreadSmsCount = container.statusRepository.routerState?.unreadSmsCount ?? container.smsRepository.unreadCount
    }

    public func ensureWifiRadiosLoaded() {
        let activeId = container.preferences.activeProfileId
        guard lastLoadedWifiProfileId != activeId else { return }
        lastLoadedWifiProfileId = activeId
        Task {
            _ = await container.wifiRepository.loadWifiConfig()
        }
    }

    public func setMobileData(_ on: Bool) {
        runAction(label: on ? "Mobile data enabled" : "Mobile data disabled") {
            await self.container.mobileRepository.setMobileDataEnabled(on)
        }
    }

    public func setFlightMode(_ on: Bool) {
        runAction(label: on ? "Flight mode enabled" : "Flight mode disabled") {
            await self.container.mobileRepository.setFlightModeEnabled(on)
        }
    }

    public func setWifi24g(_ on: Bool) {
        runWifiToggle(band: .band24g, enabled: on)
    }

    public func setWifi5g(_ on: Bool) {
        runWifiToggle(band: .band5g, enabled: on)
    }

    private func runWifiToggle(band: WifiBand, enabled: Bool) {
        guard !networkActionBusy else { return }
        networkActionBusy = true
        Task {
            let res = await container.wifiRepository.setWifiEnabled(band: band, enabled: enabled)
            networkActionBusy = false
            if case .ok(let msg) = res {
                container.emitStatusMessage(msg)
                container.pollingCoordinator.triggerImmediateRefresh(includeSlow: false)
            } else {
                container.emitStatusMessage(res.errorMessage ?? "Failed to update \(band.label)")
            }
        }
    }

    private func runAction<T>(label: String, block: @escaping () async -> RouterResult<T>) {
        guard !networkActionBusy else { return }
        networkActionBusy = true
        Task {
            let res = await block()
            networkActionBusy = false
            if res.isOk {
                container.emitStatusMessage(label)
                container.pollingCoordinator.triggerImmediateRefresh(includeSlow: false)
            } else {
                container.emitStatusMessage(res.errorMessage ?? "Action failed")
            }
        }
    }
}
