import Foundation
import Combine

/// Keeps the active router in step with the Wi-Fi the phone is on, and keeps per-router state
/// (usage history, live caches) pointed at the active router.
@MainActor
public final class RouterProfileCoordinator: ObservableObject {
    private let preferences: AppPreferencesStore
    private let featureFlagsProvider: () -> RouterFeatureFlags
    private let onActiveRouterChanged: () -> Void
    private let identify: @Sendable (String) async -> RouterModel

    /// Gateway of a Wi-Fi network that belongs to no saved router, so the UI can offer to add it.
    @Published public private(set) var unknownGateway: String?

    private var appliedId: String?
    private var mismatch: (gateway: String, liveModel: RouterModel)?
    private var watching = false
    private var lastObservedInfo: WifiGatewayInfo?
    private var cancellables: Set<AnyCancellable> = []

    public init(
        preferences: AppPreferencesStore,
        featureFlagsProvider: @escaping () -> RouterFeatureFlags,
        onActiveRouterChanged: @escaping () -> Void,
        identify: @escaping @Sendable (String) async -> RouterModel = { _ in .unknown }
    ) {
        self.preferences = preferences
        self.featureFlagsProvider = featureFlagsProvider
        self.onActiveRouterChanged = onActiveRouterChanged
        self.appliedId = preferences.activeProfileId
        self.identify = identify

        preferences.$activeProfileId
            .removeDuplicates()
            .sink { [weak self] id in
                self?.apply(id)
            }
            .store(in: &cancellables)
    }

    private func apply(_ id: String) {
        guard appliedId != id else { return }
        let hadPrevious = appliedId != nil
        appliedId = id
        mismatch = nil
        if hadPrevious {
            onActiveRouterChanged()
        }
    }

    /// The model quirks to apply now: what the router reported this session, else what was stored.
    public func currentModel() -> RouterModel {
        let flags = featureFlagsProvider()
        if flags.isLoaded, flags.model != .unknown {
            return flags.model
        }
        return preferences.activeProfile?.model ?? .unknown
    }

    /// Saves what `cmd 80` reported against the router that was active when it was read.
    public func onFeatureFlagsLoaded(_ flags: RouterFeatureFlags, activeIdAtLoad: String) {
        guard preferences.activeProfileId == activeIdAtLoad else { return }
        preferences.updateProfileDetection(
            id: activeIdAtLoad,
            routerOperator: flags.routerOperator,
            model: flags.model
        )
    }

    /// Matches `gatewayIp` to a saved router and activates it. Returns the matched router, or nil when
    /// the gateway is unknown (then `unknownGateway` is set) or there is no gateway.
    @discardableResult
    public func syncToGateway(_ gatewayIp: String?) async -> RouterProfile? {
        let cleanGw = (gatewayIp ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanGw.isEmpty else {
            mismatch = nil
            unknownGateway = nil
            return nil
        }

        let profiles = preferences.profiles
        let activeId = preferences.activeProfileId
        let candidates = RouterProfileResolver.candidates(gatewayIp: cleanGw, profiles: profiles)

        // Only probe unauthenticated identity when the answer can change the choice:
        // two saved routers share this address, or the single saved router has a known model.
        let needsIdentity = candidates.count > 1 ||
            (candidates.count == 1 && candidates[0].model != .unknown)
        let live: RouterModel = needsIdentity ? await identify(cleanGw) : .unknown
        let match = RouterProfileResolver.pickByModel(
            candidates: candidates,
            live: live,
            activeId: activeId
        )

        mismatch = (match == nil && !candidates.isEmpty) ? (cleanGw, live) : nil

        guard let match else {
            unknownGateway = preferences.onboardingCompleted ? cleanGw : nil
            return nil
        }

        unknownGateway = nil
        if match.id != preferences.activeProfileId {
            preferences.setActiveProfile(match.id)
        }
        apply(match.id)
        return match
    }

    /// Non-null while the active router's address is answered by a router of a different model, so the
    /// saved login must not be tried there: wrong-password attempts can lock that router's web login.
    public func loginBlockReason() -> String? {
        guard let mismatch, let active = preferences.activeProfile else { return nil }
        guard RouterProfileResolver.cleanHost(active.host) == mismatch.gateway else { return nil }
        guard !RouterModel.compatible(active.model, mismatch.liveModel) else { return nil }
        return "A \(mismatch.liveModel.displayName) now answers at \(mismatch.gateway). Add it as a new router to sign in."
    }

    public func switchTo(id: String) {
        preferences.setActiveProfile(id)
        apply(preferences.activeProfileId)
    }

    @discardableResult
    public func delete(id: String) -> Bool {
        guard preferences.deleteProfile(id: id) else { return false }
        apply(preferences.activeProfileId)
        return true
    }

    public func dismissUnknownGateway() {
        unknownGateway = nil
    }

    /// Clears pending model-mismatch/new-router state after onboarding saves a router login.
    public func onRouterLoginSaved() {
        mismatch = nil
        unknownGateway = nil
    }

    /// Follows Wi-Fi changes from `NetworkGatewayDetector`.
    public func startWatching(gatewayDetector: NetworkGatewayDetector) {
        guard !watching else { return }
        watching = true
        gatewayDetector.$info
            .sink { [weak self] info in
                guard let self else { return }
                let gw = info.isWifiConnected ? info.suggestedGatewayIp : nil
                let prev = self.lastObservedInfo
                // Re-probe if Wi-Fi connectivity, local IP (make-before-break handoff on same gateway),
                // or gateway IP changed.
                if let prev,
                   prev.isWifiConnected == info.isWifiConnected,
                   prev.localIpv4 == info.localIpv4,
                   prev.suggestedGatewayIp == info.suggestedGatewayIp {
                    return
                }
                self.lastObservedInfo = info
                Task { [weak self] in
                    _ = await self?.syncToGateway(gw)
                }
            }
            .store(in: &cancellables)
    }

    /// Re-probes the current Wi-Fi gateway (e.g. when returning to foreground on a swapped router at the same IP).
    public func reprobeCurrentGateway(gatewayDetector: NetworkGatewayDetector) {
        gatewayDetector.refreshNow()
        let info = gatewayDetector.info
        lastObservedInfo = info
        let gw = info.isWifiConnected ? info.suggestedGatewayIp : nil
        Task { [weak self] in
            _ = await self?.syncToGateway(gw)
        }
    }
}
