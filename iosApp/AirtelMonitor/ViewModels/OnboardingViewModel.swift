import Foundation
import Combine

public enum OnboardingTestStatus: Equatable {
    case idle
    case testing
    case connected(deviceLabel: String)
    case wrongPassword(String)
    case unreachable(String)

    public var isTesting: Bool {
        if case .testing = self { return true }
        return false
    }

    public var isVerified: Bool {
        if case .connected = self { return true }
        return false
    }
}

@MainActor
public final class OnboardingViewModel: ObservableObject {
    private let container: AppContainer
    private let isAddingRouter: Bool
    private var detectedModel: RouterModel = .unknown
    private var cancellables: Set<AnyCancellable> = []

    @Published public var routerHost: String
    @Published public var username: String
    @Published public var password: String
    @Published public private(set) var isWifiConnected: Bool
    @Published public private(set) var detectedGatewayIp: String?
    @Published public private(set) var testStatus: OnboardingTestStatus = .idle
    @Published public private(set) var isSaving: Bool = false

    public init(container: AppContainer, preferredHost: String? = nil) {
        self.container = container
        let prefs = container.preferences
        let gw = container.gatewayDetector.info
        let cleanPref = preferredHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.isAddingRouter = !cleanPref.isEmpty

        if !cleanPref.isEmpty {
            self.routerHost = Self.sanitizeHost(cleanPref)
            self.username = ""
            self.password = ""
        } else {
            let prefilledHost: String
            if gw.isWifiConnected, let suggested = gw.suggestedGatewayIp, !suggested.isEmpty,
               (prefs.routerHost.isEmpty || prefs.routerHost == "192.168.1.1") {
                prefilledHost = suggested
            } else {
                prefilledHost = prefs.routerHost.isEmpty ? "192.168.1.1" : prefs.routerHost
            }
            self.routerHost = prefilledHost
            self.username = prefs.username.isEmpty ? "admin" : prefs.username
            self.password = prefs.password
        }

        self.isWifiConnected = gw.isWifiConnected
        self.detectedGatewayIp = gw.suggestedGatewayIp

        container.gatewayDetector.objectWillChange
            .sink { [weak self] _ in
                Task { @MainActor in
                    guard let self else { return }
                    let info = self.container.gatewayDetector.info
                    self.isWifiConnected = info.isWifiConnected
                    self.detectedGatewayIp = info.suggestedGatewayIp
                    if !self.isAddingRouter,
                       info.isWifiConnected,
                       let suggested = info.suggestedGatewayIp,
                       (self.routerHost.isEmpty || self.routerHost == "192.168.1.1") {
                        self.routerHost = suggested
                    }
                }
            }
            .store(in: &cancellables)
    }

    public func updateHost(_ value: String) {
        routerHost = value
        detectedModel = .unknown
        testStatus = .idle
    }

    public func updateUsername(_ value: String) {
        username = value
        testStatus = .idle
    }

    public func updatePassword(_ value: String) {
        password = value
        testStatus = .idle
    }

    public func applyDetectedGateway() {
        guard let gw = detectedGatewayIp else { return }
        routerHost = gw
        detectedModel = .unknown
        testStatus = .idle
    }

    public func testConnection() {
        let cleanHost = Self.sanitizeHost(routerHost)
        let cleanUser = username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "admin"
            : username.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanHost.isEmpty else {
            testStatus = .unreachable("Enter the router IP or hostname")
            return
        }

        testStatus = .testing
        let pwd = password
        let transport = container.transport

        Task {
            let probed = await container.identityProbe.identify(host: cleanHost)
            if probed != .unknown {
                detectedModel = probed
            }

            let tempSession = RouterSession(
                transport: transport,
                credentialsProvider: {
                    RouterCredentials(host: cleanHost, username: cleanUser, password: pwd)
                }
            )
            let loginRes = await tempSession.login()
            switch loginRes {
            case .ok:
                let r113 = await tempSession.execute(cmd: 113, method: "GET")
                let r80 = await tempSession.execute(cmd: 80, method: "GET")
                let j113 = r113.getOrNull() ?? [:]
                let j80 = r80.getOrNull() ?? [:]
                let label = CodecHelpers.nonBlankStr(j113, "board_type")
                    ?? CodecHelpers.nonBlankStr(j80, "real_device")
                    ?? CodecHelpers.nonBlankStr(j80, "REAL_DEVICE_5G")
                    ?? (probed != .unknown ? probed.displayName : "5G Router")
                let detectedFromReply = RouterModel.fromDeviceName(label)
                if detectedFromReply != .unknown {
                    detectedModel = detectedFromReply
                }
                testStatus = .connected(deviceLabel: label)
            case .limitedAccess:
                testStatus = .connected(deviceLabel: probed != .unknown ? probed.displayName : "5G Router")
            case .notLoggedIn(let msg):
                testStatus = .wrongPassword(msg.isEmpty ? "Incorrect router username or password" : msg)
            case .unreachable(let msg), .badResponse(let msg, _):
                testStatus = .unreachable(msg.isEmpty ? "Cannot reach router at \(cleanHost)" : msg)
            }
        }
    }

    public func saveAndContinue(onDone: @escaping () -> Void = {}) {
        guard !isSaving else { return }
        isSaving = true
        let cleanHost = Self.sanitizeHost(routerHost)
        let finalHost = cleanHost.isEmpty ? "192.168.1.1" : cleanHost
        let cleanUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
        let finalUser = cleanUser.isEmpty ? "admin" : cleanUser
        let pwd = password
        let existingModel = detectedModel

        Task {
            let resolvedModel: RouterModel
            if existingModel != .unknown {
                resolvedModel = existingModel
            } else {
                resolvedModel = await container.identityProbe.identify(host: finalHost)
            }
            container.preferences.saveRouterLogin(
                host: finalHost,
                username: finalUser,
                password: pwd,
                model: resolvedModel
            )
            container.profileCoordinator.onRouterLoginSaved()
            container.resetRouterCaches()
            isSaving = false
            onDone()
        }
    }

    public func skipForNow(onDone: @escaping () -> Void = {}) {
        container.preferences.setOnboardingCompleted(true)
        onDone()
    }

    public static func sanitizeHost(_ raw: String) -> String {
        raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "http://", with: "", options: .caseInsensitive)
            .replacingOccurrences(of: "https://", with: "", options: .caseInsensitive)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }
}
