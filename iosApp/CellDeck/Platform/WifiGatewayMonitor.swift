import Foundation
import Network

final class WifiGatewayMonitor {
    private let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
    private let queue = DispatchQueue(label: "dev.mattdev0.celldeck.wifimonitor")
    private var lastSatisfied: Bool?
    private let onChanged: (Bool) -> Void

    init(onChanged: @escaping (Bool) -> Void) {
        self.onChanged = onChanged
    }

    func start() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let satisfied = path.status == .satisfied
            if self.lastSatisfied != satisfied {
                self.lastSatisfied = satisfied
                self.onChanged(satisfied)
            } else if satisfied {
                self.onChanged(true)
            }
        }
        monitor.start(queue: queue)
    }

    func stop() {
        monitor.cancel()
    }
}
