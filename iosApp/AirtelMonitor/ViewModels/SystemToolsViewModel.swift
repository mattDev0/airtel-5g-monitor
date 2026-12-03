import Foundation
import Combine

public enum ActiveSystemSheet: String, Identifiable {
    case scheduledReboot
    case logs
    public var id: String { rawValue }
}

@MainActor
public final class SystemToolsViewModel: ObservableObject {
    private let container: AppContainer
    private var cancellables: Set<AnyCancellable> = []
    private var diagTask: Task<Void, Never>?

    @Published public private(set) var isLoading = false
    @Published public private(set) var aboutInfo = RouterAboutInfo()
    @Published public private(set) var maskSensitive = true
    @Published public private(set) var revealedFields: Set<String> = []
    @Published public private(set) var featureFlags = RouterFeatureFlags()

    @Published public private(set) var logs: [LogEntry] = []
    @Published public private(set) var logSettings = LogSettings()
    @Published public private(set) var logSettingsAccessDenied = false
    @Published public private(set) var logsLoading = false
    @Published public private(set) var scheduledReboot = ScheduledRebootConfig()
    @Published public private(set) var speedTestProgress = SpeedTestProgress()
    @Published public private(set) var diagnosisState = DiagnosisState()

    @Published public private(set) var sheetBusy = false
    @Published public var sheetError: String?
    @Published public var activeSheet: ActiveSystemSheet?

    public init(container: AppContainer) {
        self.container = container
        sync()

        container.systemRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.speedTestRunner.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.preferences.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.featureFlagRepository.objectWillChange
            .sink { [weak self] _ in Task { @MainActor in self?.sync() } }
            .store(in: &cancellables)
        container.preferences.$activeProfileId
            .removeDuplicates()
            .dropFirst()
            .sink { [weak self] _ in
                Task { @MainActor in
                    self?.logSettingsAccessDenied = false
                    self?.stopDiagnosis()
                    self?.diagnosisState = DiagnosisState()
                }
            }
            .store(in: &cancellables)
    }

    private func sync() {
        aboutInfo = container.systemRepository.aboutInfo
        logs = container.systemRepository.logs
        logSettings = container.systemRepository.logSettings
        scheduledReboot = container.systemRepository.scheduledReboot
        speedTestProgress = container.speedTestRunner.progress
        maskSensitive = container.preferences.maskSensitiveInfo
        featureFlags = container.featureFlagRepository.flags
    }

    public func loadOverview() {
        isLoading = true
        Task {
            _ = await container.featureFlagRepository.load()
            _ = await container.systemRepository.loadAboutInfo()
            _ = await container.systemRepository.loadScheduledReboot()
            isLoading = false
        }
    }

    public func toggleReveal(_ field: String) {
        if revealedFields.contains(field) {
            revealedFields.remove(field)
        } else {
            revealedFields.insert(field)
        }
    }

    public func startSpeedTest() {
        container.speedTestRunner.start()
    }

    public func cancelSpeedTest() {
        container.speedTestRunner.cancel()
    }

    public func runDiagnosis(mode: DiagnosisMode, target: String, pingCount: Int) {
        stopDiagnosis()
        let toolMode: NetworkToolMode = mode == .ping ? .ping : .traceroute
        diagnosisState = DiagnosisState(
            mode: mode,
            target: target,
            pingCount: pingCount,
            isRunning: true,
            output: "Starting \(mode.rawValue)..."
        )
        diagTask = Task { [weak self] in
            guard let self else { return }
            let startRes = await container.systemRepository.startNetworkTool(
                mode: toolMode,
                target: target,
                pingCount: pingCount
            )
            if !startRes.isOk {
                diagnosisState.isRunning = false
                diagnosisState.statusMessage = startRes.errorMessage
                diagnosisState.output = startRes.errorMessage ?? "Failed to start test"
                return
            }

            var pollCount = 0
            for _ in 0..<45 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
                pollCount += 1
                let readRes = await container.systemRepository.readNetworkToolOutput(mode: toolMode)
                if case .ok(let text) = readRes {
                    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmed.isEmpty {
                        diagnosisState.output = trimmed
                    }
                    if toolMode == .ping {
                        if trimmed.contains("statistic") || trimmed.contains("packets transmitted") ||
                            trimmed.contains("Network is unreachable") || trimmed.contains("bad address") {
                            _ = await container.systemRepository.stopNetworkTool(mode: .ping)
                            diagnosisState.isRunning = false
                            return
                        }
                    } else if pollCount > 1 {
                        // Skip pollCount == 1 so traceroute has time to start before checking stopped flag.
                        let stillRunning = await container.systemRepository.isTraceRunning()
                        if !stillRunning {
                            if case .ok(let finalOut) = await container.systemRepository.readNetworkToolOutput(mode: .traceroute),
                               !finalOut.isEmpty {
                                diagnosisState.output = finalOut
                            }
                            diagnosisState.isRunning = false
                            return
                        }
                    }
                }
            }
            _ = await container.systemRepository.stopNetworkTool(mode: toolMode)
            diagnosisState.isRunning = false
        }
    }

    public func stopDiagnosis() {
        diagTask?.cancel()
        diagTask = nil
        if diagnosisState.isRunning {
            let mode: NetworkToolMode = diagnosisState.mode == .ping ? .ping : .traceroute
            diagnosisState.isRunning = false
            Task { _ = await container.systemRepository.stopNetworkTool(mode: mode) }
        }
    }

    public func openSheet(_ sheet: ActiveSystemSheet) {
        sheetError = nil
        activeSheet = sheet
        switch sheet {
        case .logs:
            logsLoading = true
            Task {
                let settingsRes = await container.systemRepository.loadLogSettings()
                if case .limitedAccess = settingsRes {
                    logSettingsAccessDenied = true
                } else if settingsRes.isOk {
                    logSettingsAccessDenied = false
                }
                let res = await container.systemRepository.loadSystemLogs()
                logsLoading = false
                if !res.isOk { sheetError = res.errorMessage }
            }
        case .scheduledReboot:
            Task { _ = await container.systemRepository.loadScheduledReboot() }
        }
    }

    public func clearSystemLogs() {
        runSheetSave(successMsg: "Router logs cleared") {
            await self.container.systemRepository.clearSystemLogs()
        }
    }

    public func saveLogSettings(sizeKb: Int, grade: LogGrade) {
        runSheetSave(successMsg: "Log settings saved") {
            await self.container.systemRepository.saveLogSettings(logSizeKb: sizeKb, logGrade: grade)
        }
    }

    public func saveScheduledReboot(enabled: Bool, hour: Int, minute: Int, weekDays: String) {
        runSheetSave(successMsg: "Scheduled reboot updated", dismiss: true) {
            await self.container.systemRepository.saveScheduledReboot(enabled: enabled, hour: hour, minute: minute, weekDays: weekDays)
        }
    }

    public func rebootRouter() {
        sheetBusy = true
        Task {
            let res = await container.systemRepository.rebootRouter()
            sheetBusy = false
            if res.isOk {
                container.emitStatusMessage("Router is rebooting...")
                container.statusRepository.resetState()
            } else {
                container.emitStatusMessage(res.errorMessage ?? "Reboot failed")
            }
        }
    }

    private func runSheetSave<T>(successMsg: String, dismiss: Bool = false, _ work: @escaping () async -> RouterResult<T>) {
        guard !sheetBusy else { return }
        sheetBusy = true
        sheetError = nil
        Task {
            let res = await work()
            sheetBusy = false
            if res.isOk {
                container.emitStatusMessage(successMsg)
                if dismiss { activeSheet = nil }
            } else {
                sheetError = res.errorMessage
            }
        }
    }
}
