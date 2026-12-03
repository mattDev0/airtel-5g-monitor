import Foundation
import Combine

@MainActor
public final class AppContainer: ObservableObject {
    public let preferences: AppPreferencesStore
    public let ouiLookup: OuiVendorLookup
    public let transport: RouterTransport
    public let identityProbe: RouterIdentityProbe
    public let session: RouterSession
    public let writer: SettingsWriter

    public let featureFlagRepository: FeatureFlagRepository
    public let statusRepository: StatusRepository
    public let signalRepository: SignalRepository
    public let deviceRepository: DeviceRepository
    public let wifiRepository: WifiRepository
    public let mobileRepository: MobileRepository
    public let lanRepository: LanRepository
    public let smsRepository: SmsRepository
    public let securityRepository: SecurityRepository
    public let systemRepository: SystemRepository
    public let ussdRepository: UssdRepository

    public let speedTestRunner: SpeedTestRunner
    public let gatewayDetector: NetworkGatewayDetector
    public let alignmentTonePlayer: AlignmentTonePlayer
    public let pollingCoordinator: PollingCoordinator
    public let profileCoordinator: RouterProfileCoordinator

    @Published public private(set) var statusMessage: String?
    private var toastDismissTask: Task<Void, Never>?
    private var cancellables: Set<AnyCancellable> = []

    private final class WeakBox<T: AnyObject>: @unchecked Sendable {
        weak var value: T?
    }

    public init(
        preferences: AppPreferencesStore? = nil,
        transport: RouterTransport = URLSessionRouterTransport()
    ) {
        let prefs = preferences ?? AppPreferencesStore()
        self.preferences = prefs
        self.ouiLookup = OuiVendorLookup.fromBundle()
        self.transport = transport
        let probe = RouterIdentityProbe(transport: transport)
        self.identityProbe = probe

        let coordBox = WeakBox<RouterProfileCoordinator>()
        let containerBox = WeakBox<AppContainer>()

        let session = RouterSession(
            transport: transport,
            credentialsProvider: { @MainActor in
                prefs.currentCredentials
            },
            onLoginSuccess: {
                await MainActor.run {
                    prefs.markOnboardingCompletedIfSavedCredentials()
                }
            },
            loginBlockReason: { @MainActor in
                coordBox.value?.loginBlockReason()
            }
        )
        self.session = session
        self.writer = SettingsWriter(session: session)

        let modelProvider: () -> RouterModel = {
            coordBox.value?.currentModel() ?? prefs.activeProfile?.model ?? .unknown
        }

        let flagRepo = FeatureFlagRepository(
            session: session,
            activeProfileIdProvider: { prefs.activeProfileId },
            onLoaded: { flags, activeId in
                coordBox.value?.onFeatureFlagsLoaded(flags, activeIdAtLoad: activeId)
            }
        )
        let statusRepo = StatusRepository(
            session: session,
            preferences: prefs,
            ouiLookup: ouiLookup,
            routerModelProvider: modelProvider,
            routerHostProvider: { prefs.routerHost }
        )
        self.featureFlagRepository = flagRepo
        self.statusRepository = statusRepo
        self.signalRepository = SignalRepository(session: session, writer: writer)
        self.deviceRepository = DeviceRepository(preferences: prefs)
        self.wifiRepository = WifiRepository(session: session, writer: writer, routerModelProvider: modelProvider)
        self.mobileRepository = MobileRepository(session: session, writer: writer, routerModelProvider: modelProvider)
        self.lanRepository = LanRepository(session: session, writer: writer)
        self.smsRepository = SmsRepository(
            session: session,
            writer: writer,
            onUnreadCountSync: { [weak statusRepo] count in
                statusRepo?.setUnreadSmsCount(count)
            }
        )
        self.securityRepository = SecurityRepository(session: session, writer: writer)
        self.systemRepository = SystemRepository(
            session: session,
            writer: writer,
            preferences: prefs,
            routerModelProvider: modelProvider
        )
        self.ussdRepository = UssdRepository(session: session, writer: writer)

        self.speedTestRunner = SpeedTestRunner()
        self.gatewayDetector = NetworkGatewayDetector()
        self.alignmentTonePlayer = AlignmentTonePlayer()

        self.pollingCoordinator = PollingCoordinator(
            pollIntervalProvider: { prefs.pollIntervalSeconds },
            onNormalTick: { forceSlow in
                let res = await statusRepo.pollFast(forceSlow: forceSlow)
                if res.isOk && !flagRepo.flags.isLoaded {
                    _ = await flagRepo.load()
                }
            },
            onAlignmentTick: {
                _ = await statusRepo.pollAlignment()
            }
        )

        let coordinator = RouterProfileCoordinator(
            preferences: prefs,
            featureFlagsProvider: { flagRepo.flags },
            onActiveRouterChanged: {
                containerBox.value?.resetRouterCaches()
            },
            identify: { host in
                await probe.identify(host: host)
            }
        )
        self.profileCoordinator = coordinator
        coordBox.value = coordinator
        containerBox.value = self

        prefs.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        coordinator.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
    }

    /// Clears all live caches and router session when switching routers or saving new router credentials.
    public func resetRouterCaches() {
        Task { await session.resetSession() }
        featureFlagRepository.reset()
        statusRepository.resetState()
        signalRepository.reset()
        wifiRepository.reset()
        mobileRepository.reset()
        lanRepository.reset()
        smsRepository.reset()
        securityRepository.reset()
        systemRepository.reset()
        ussdRepository.clearHistory()
        pollingCoordinator.triggerImmediateRefresh(includeSlow: true)
    }

    public func emitStatusMessage(_ message: String) {
        let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        statusMessage = trimmed
        toastDismissTask?.cancel()
        toastDismissTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 3_200_000_000)
            guard !Task.isCancelled else { return }
            self?.statusMessage = nil
        }
    }

    public func clearStatusMessage() {
        toastDismissTask?.cancel()
        toastDismissTask = nil
        statusMessage = nil
    }
}
