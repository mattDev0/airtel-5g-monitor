import SwiftUI

public struct SettingsHubView: View {
    @ObservedObject public var container: AppContainer
    @ObservedObject public var shellVM: ShellViewModel
    @Binding public var openConnectionTrigger: Bool
    public var onNavigate: (AppRoute) -> Void

    @StateObject private var viewModel: SettingsHubViewModel
    @State private var profilePendingDelete: RouterProfile?
    private static let pollOptions: [Double] = [1.0, 2.0, 3.0, 5.0, 10.0]

    public init(
        container: AppContainer,
        shellVM: ShellViewModel,
        openConnectionTrigger: Binding<Bool>,
        onNavigate: @escaping (AppRoute) -> Void
    ) {
        self.container = container
        self.shellVM = shellVM
        self._openConnectionTrigger = openConnectionTrigger
        self.onNavigate = onNavigate
        _viewModel = StateObject(wrappedValue: SettingsHubViewModel(container: container))
    }

    public var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                RouterConnectivityBanner(shellVM: shellVM) {
                    viewModel.openSheet(.connection)
                }

                toolsNavigationCard
                wifiSectionCard
                cellularAndLanSectionCard
                routersSectionCard
                appPreferencesCard
                appVersionFooter
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
        .background(Color(.systemGroupedBackground).ignoresSafeArea())
        .navigationTitle("Settings")
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            RouterShellToolbarControls(shellVM: shellVM) {
                viewModel.openSheet(.connection)
            }
        }
        .onAppear {
            viewModel.ensureLoaded()
            if openConnectionTrigger {
                openConnectionTrigger = false
                viewModel.openSheet(.connection)
            }
        }
        .onChange(of: openConnectionTrigger) { triggered in
            if triggered {
                openConnectionTrigger = false
                viewModel.openSheet(.connection)
            }
        }
        .sheet(item: $viewModel.activeSheet) { sheet in
            activeSheetView(sheet)
        }
        .alert(
            "Remove Saved Router?",
            isPresented: Binding(
                get: { profilePendingDelete != nil },
                set: { if !$0 { profilePendingDelete = nil } }
            ),
            presenting: profilePendingDelete
        ) { profile in
            Button("Remove", role: .destructive) {
                viewModel.deleteProfile(profile.id)
                profilePendingDelete = nil
            }
            Button("Cancel", role: .cancel) {
                profilePendingDelete = nil
            }
        } message: { profile in
            Text("Removes saved credentials and usage history for \(profile.label) (\(profile.host)).")
        }
    }

    private var toolsNavigationCard: some View {
        SectionCard(title: "Router Tools") {
            VStack(spacing: 8) {
                SettingValueRow(
                    title: "Messages & USSD",
                    subtitle: "Router SMS inbox, composer, and USSD dialer",
                    value: viewModel.unreadSmsCount > 0 ? "\(viewModel.unreadSmsCount) unread" : "",
                    icon: "message.fill"
                ) {
                    onNavigate(.messages)
                }
                Divider()
                SettingValueRow(
                    title: "Data Usage & Quota",
                    subtitle: "Daily usage history, monthly cap, calibration",
                    icon: "chart.bar.fill"
                ) {
                    onNavigate(.usage)
                }
                Divider()
                SettingValueRow(
                    title: "System & Diagnostics",
                    subtitle: "Speed test, ping, traceroute, logs, scheduled reboot",
                    icon: "wrench.and.screwdriver.fill"
                ) {
                    onNavigate(.system)
                }
                Divider()
                SettingValueRow(
                    title: "Antenna Alignment",
                    subtitle: "Live 2s SINR & RSRP meter with audio pip",
                    icon: "scope"
                ) {
                    onNavigate(.alignment)
                }
            }
        }
    }

    private var wifiSectionCard: some View {
        let d24 = viewModel.wifiDetails.band24g
        let d5 = viewModel.wifiDetails.band5g
        let flags = viewModel.featureFlags

        return SectionCard(title: "Wi-Fi Settings") {
            VStack(spacing: 8) {
                SettingValueRow(
                    title: "2.4 GHz Wi-Fi",
                    subtitle: d24.ssid.isEmpty ? "Configure 2.4 GHz network" : d24.ssid,
                    value: d24.enabled ? "On" : "Off",
                    icon: "wifi"
                ) {
                    viewModel.openSheet(.wifi24g)
                }
                Divider()
                SettingValueRow(
                    title: "5 GHz Wi-Fi",
                    subtitle: d5.ssid.isEmpty ? "Configure 5 GHz network" : d5.ssid,
                    value: d5.enabled ? "On" : "Off",
                    icon: "wifi.circle"
                ) {
                    viewModel.openSheet(.wifi5g)
                }
                Divider()
                SettingValueRow(
                    title: "Share Wi-Fi QR Code",
                    subtitle: "Instant QR join for guests and phones",
                    icon: "qrcode"
                ) {
                    viewModel.openSheet(.wifiQr)
                }
                Divider()
                SettingValueRow(
                    title: "Advanced Wi-Fi Radio",
                    subtitle: "Channel, bandwidth, DFS, AP isolate, client limit",
                    icon: "slider.horizontal.3"
                ) {
                    viewModel.openSheet(.wifiAdvanced)
                }

                if flags.wifiPowerCmd411Available {
                    Divider()
                    SettingValueRow(
                        title: "Wi-Fi Transmit Power",
                        subtitle: "Adjust router TX power profile",
                        icon: "bolt.horizontal.fill"
                    ) {
                        viewModel.openSheet(.wifiPower)
                    }
                }
            }
        }
    }

    private var cellularAndLanSectionCard: some View {
        let flags = viewModel.featureFlags
        return SectionCard(title: "Cellular & LAN") {
            VStack(spacing: 8) {
                if !flags.isLoaded || flags.networkSetAvailable {
                    SettingValueRow(
                        title: "Mobile Network & CA",
                        subtitle: viewModel.networkModeSummary,
                        value: viewModel.networkModeLabel,
                        icon: "antenna.radiowaves.left.and.right"
                    ) {
                        viewModel.openSheet(.mobileNetwork)
                    }
                    Divider()
                }
                SettingValueRow(
                    title: "LAN & DHCP Server",
                    subtitle: "\(viewModel.lanConfig.lanIp) · DHCP \(viewModel.lanConfig.dhcpEnabled ? "On" : "Off")",
                    icon: "server.rack"
                ) {
                    viewModel.openSheet(.lanDhcp)
                }
            }
        }
    }

    private var routersSectionCard: some View {
        SectionCard(
            title: "Routers",
            subtitle: "Switches automatically when you change Wi-Fi"
        ) {
            VStack(spacing: 10) {
                ForEach(viewModel.profiles) { profile in
                    let isActive = profile.id == viewModel.activeProfileId
                    HStack(spacing: 10) {
                        Button {
                            if isActive {
                                viewModel.openSheet(.connection)
                            } else {
                                viewModel.switchProfile(profile.id)
                            }
                        } label: {
                            HStack(spacing: 10) {
                                Image(systemName: isActive ? "checkmark.circle.fill" : "wifi.router")
                                    .foregroundStyle(isActive ? AirtelTheme.success : .secondary)
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 6) {
                                        Text(profile.label)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(.primary)
                                        if isActive {
                                            BadgePill("Active", color: AirtelTheme.success)
                                        }
                                    }
                                    Text("\(profile.host) · \(profile.username)")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                            }
                        }
                        .buttonStyle(.plain)

                        if !isActive && viewModel.profiles.count > 1 {
                            Button(role: .destructive) {
                                profilePendingDelete = profile
                            } label: {
                                Image(systemName: "trash")
                                    .font(.caption)
                                    .foregroundStyle(AirtelTheme.error)
                                    .padding(6)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    if profile.id != viewModel.profiles.last?.id {
                        Divider()
                    }
                }

                Divider()

                HStack(spacing: 10) {
                    Button {
                        viewModel.openSheet(.connection)
                    } label: {
                        Label("Edit Login", systemImage: "key.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .liquidGlassSmallButton()

                    Button {
                        shellVM.openAddRouter()
                    } label: {
                        Label("Add a Router", systemImage: "plus")
                            .frame(maxWidth: .infinity)
                    }
                    .liquidGlassActionButton(tint: AirtelTheme.accent)
                }
            }
        }
    }

    private var appPreferencesCard: some View {
        SectionCard(title: "App Preferences") {
            VStack(alignment: .leading, spacing: 12) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Polling Interval")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Picker("Polling Interval", selection: Binding(
                        get: { viewModel.pollIntervalSeconds },
                        set: { viewModel.setPollInterval($0) }
                    )) {
                        ForEach(Self.pollOptions, id: \.self) { sec in
                            Text(NetworkFormatters.formatPollInterval(sec)).tag(sec)
                        }
                    }
                    .pickerStyle(.segmented)
                }

                VStack(alignment: .leading, spacing: 6) {
                    Text("Appearance")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Picker("Theme", selection: Binding(
                        get: { viewModel.themePreference },
                        set: { viewModel.setThemePreference($0) }
                    )) {
                        ForEach(ThemePreference.allCases) { theme in
                            Text(theme.label).tag(theme)
                        }
                    }
                    .pickerStyle(.segmented)
                }

                VStack(alignment: .leading, spacing: 6) {
                    Text("Speed Display Unit")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Picker("Speed Unit", selection: Binding(
                        get: { viewModel.speedUnit },
                        set: { viewModel.setSpeedUnitPreference($0) }
                    )) {
                        ForEach(SpeedUnitPreference.allCases) { u in
                            Text(u.label).tag(u)
                        }
                    }
                    .pickerStyle(.segmented)
                }

                Divider()

                SettingSwitchRow(
                    title: "Mask Sensitive Identifiers",
                    subtitle: "Hide IMEI, IMSI, ICCID, serial, and passwords by default",
                    icon: "eye.slash.fill",
                    isOn: Binding(
                        get: { viewModel.maskSensitiveInfo },
                        set: { viewModel.setMaskSensitiveInfo($0) }
                    ),
                    onChanged: { _ in }
                )
            }
        }
    }

    private var appVersionFooter: some View {
        let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "3.3.1"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "16"
        return Text("5G Router Monitor v\(ver) (\(build))")
            .font(.caption2)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity)
            .padding(.top, 4)
    }

    @ViewBuilder
    private func activeSheetView(_ sheet: ActiveSettingsSheet) -> some View {
        switch sheet {
        case .wifi24g:
            WifiBandEditorSheet(band: .band24g, viewModel: viewModel)
        case .wifi5g:
            WifiBandEditorSheet(band: .band5g, viewModel: viewModel)
        case .wifiQr:
            WifiQrSheet(viewModel: viewModel)
        case .wifiAdvanced:
            WifiAdvancedSheet(viewModel: viewModel)
        case .wifiPower:
            WifiPower411Sheet(viewModel: viewModel)
        case .mobileNetwork:
            MobileNetworkSheet(viewModel: viewModel)
        case .lanDhcp:
            LanDhcpSheet(viewModel: viewModel)
        case .connection:
            ConnectionEditSheet(viewModel: viewModel)
        }
    }
}

private struct ConnectionEditSheet: View {
    @ObservedObject var viewModel: SettingsHubViewModel
    @Environment(\.dismiss) private var dismiss

    @State private var host = ""
    @State private var username = ""
    @State private var password = ""
    @State private var showPwd = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Router Connection") {
                    TextField("Host or IP (192.168.1.1)", text: $host)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("Username (admin or user)", text: $username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    HStack {
                        if showPwd {
                            TextField("Admin Password", text: $password)
                        } else {
                            SecureField("Admin Password", text: $password)
                        }
                        Button {
                            showPwd.toggle()
                        } label: {
                            Image(systemName: showPwd ? "eye.slash" : "eye")
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .navigationTitle("Router Credentials")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Save") {
                        viewModel.saveConnection(host: host, username: username, password: password)
                    }
                    .fontWeight(.semibold)
                }
            }
            .onAppear {
                host = viewModel.routerHost
                username = viewModel.username
                password = viewModel.storedPassword()
            }
        }
    }
}
