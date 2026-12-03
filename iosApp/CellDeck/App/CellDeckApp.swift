import SwiftUI

@main
struct CellDeckApp: App {
    @StateObject private var store = CellDeckStore()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            AppShellView()
                .environmentObject(store)
                .onChange(of: scenePhase) { _, phase in
                    store.setActive(phase == .active)
                }
        }
    }
}
