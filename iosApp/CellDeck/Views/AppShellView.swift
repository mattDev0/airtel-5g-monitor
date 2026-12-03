import SwiftUI
import CellDeckShared

private enum RootTab: Int {
    case home, signal, devices, tools
}

struct AppShellView: View {
    @EnvironmentObject private var store: CellDeckStore
    @State private var activeTab: RootTab = .home
    @State private var toolsSection: ToolsSection = .pingTrace

    var body: some View {
        Group {
            if store.activeProfile == nil && store.status == .needsSetup {
                OnboardingView()
            } else {
                TabView(selection: $activeTab) {
                    HomeView(
                        onOpenDevices: { activeTab = .devices },
                        onOpenLocks: { activeTab = .signal },
                        onOpenFullPingTrace: {
                            toolsSection = .pingTrace
                            activeTab = .tools
                        }
                    )
                    .tabItem { Label("Home", systemImage: "house.fill") }
                    .tag(RootTab.home)

                    SignalView()
                        .tabItem { Label("Signal", systemImage: "cellularbars") }
                        .tag(RootTab.signal)

                    DevicesView()
                        .tabItem { Label("Devices", systemImage: "laptopcomputer.and.iphone") }
                        .tag(RootTab.devices)

                    ToolsView(selectedSection: $toolsSection)
                        .tabItem { Label("Tools", systemImage: "wrench.and.screwdriver.fill") }
                        .badge(Int(store.sms.unreadCount))
                        .tag(RootTab.tools)
                }
            }
        }
        .sheet(isPresented: $store.showAddRouterSheet) {
            AddRouterSheet()
        }
        .overlay(alignment: .top) {
            if let banner = store.banner, !banner.isEmpty {
                Text(banner)
                    .font(.subheadline.weight(.medium))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(.ultraThinMaterial)
                    .clipShape(Capsule())
                    .shadow(radius: 4)
                    .padding(.top, 8)
                    .onAppear {
                        DispatchQueue.main.asyncAfter(deadline: .now() + 2.6) {
                            store.clearBanner()
                        }
                    }
            }
        }
    }
}
