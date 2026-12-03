import Foundation

@MainActor
public final class FeatureFlagRepository: ObservableObject {
    private let session: RouterSession
    private let activeProfileIdProvider: () -> String
    private let onLoaded: ((RouterFeatureFlags, String) -> Void)?

    @Published public private(set) var flags = RouterFeatureFlags()

    public init(
        session: RouterSession,
        activeProfileIdProvider: @escaping () -> String = { RouterProfiles.legacyId },
        onLoaded: ((RouterFeatureFlags, String) -> Void)? = nil
    ) {
        self.session = session
        self.activeProfileIdProvider = activeProfileIdProvider
        self.onLoaded = onLoaded
    }

    @discardableResult
    public func load(force: Bool = false) async -> RouterResult<RouterFeatureFlags> {
        if !force && flags.isLoaded {
            return .ok(flags)
        }
        let activeIdAtStart = activeProfileIdProvider()
        let res = await session.execute(cmd: 80, method: "GET", timeoutSeconds: 8.0)
        switch res {
        case .ok(let json):
            let parsed = RouterFeatureFlags.fromJson80(json)
            if activeProfileIdProvider() == activeIdAtStart {
                self.flags = parsed
                onLoaded?(parsed, activeIdAtStart)
            }
            return .ok(parsed)
        case .notLoggedIn(let msg):
            return .notLoggedIn(msg)
        case .limitedAccess(let cmd, let msg):
            return .limitedAccess(cmd: cmd, message: msg)
        case .unreachable(let msg):
            return .unreachable(msg)
        case .badResponse(let msg, let raw):
            return .badResponse(message: msg, rawBody: raw)
        }
    }

    public func reset() {
        flags = RouterFeatureFlags()
    }
}
