import SwiftUI
import CellDeckShared

struct HomeView: View {
    @EnvironmentObject private var store: CellDeckStore
    let onOpenDevices: () -> Void
    let onOpenLocks: () -> Void
    let onOpenFullPingTrace: () -> Void

    @State private var showProfileSwitcher = false
    @State private var showMobileDataConfirm = false
    @State private var showNetworkModeSheet = false
    @State private var showWifiSheet = false
    @State private var showQuickPingSheet = false
    @State private var showRebootConfirm = false

    private var isConnected: Bool { store.status == .connected }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let mismatch = store.mismatch {
                        DeckCard(tint: Color.red.opacity(0.15)) {
                            Label("New router detected: \(mismatch.detectedProbe.boardType)", systemImage: "exclamationmark.triangle.fill")
                                .font(.headline)
                                .foregroundStyle(.red)
                            Text(mismatch.reason)
                                .font(.subheadline)
                            if let existing = store.profiles.first(where: {
                                $0.model == mismatch.detectedProbe.model && $0.host == mismatch.detectedProbe.host
                            }) {
                                Button("Switch to \(existing.name)") {
                                    store.selectProfile(existing.id)
                                }
                                .buttonStyle(.borderedProminent)
                            } else {
                                Button("Connect \(mismatch.detectedProbe.boardType)") {
                                    store.openAddRouter(prefillProbe: mismatch.detectedProbe)
                                }
                                .buttonStyle(.borderedProminent)
                            }
                        }
                    } else if store.status != .connected, let msg = store.statusMessage {
                        DeckCard(tint: Color.orange.opacity(0.15)) {
                            Text(msg)
                                .font(.subheadline)
                        }
                    }

                    // Connection Hero Card
                    DeckCard {
                        HStack {
                            HStack(spacing: 6) {
                                PillBadge(
                                    text: store.dashboard.networkType.isEmpty ? "Connecting" : store.dashboard.networkType,
                                    background: Color.accentColor.opacity(0.18),
                                    foreground: Color.accentColor,
                                    systemImage: "cellularbars"
                                )
                                if !store.dashboard.operatorName.isEmpty {
                                    PillBadge(text: store.dashboard.operatorName)
                                }
                            }
                            Spacer()
                            if let rsrp = store.dashboard.nrRsrpDbm ?? store.dashboard.lteRsrpDbm {
                                Text("\(rsrp.intValue) dBm")
                                    .font(.headline.monospacedDigit())
                                    .foregroundStyle(rsrpColor(rsrp))
                            }
                        }

                        let bands = [store.dashboard.lteBands, store.dashboard.nrBand]
                            .filter { !$0.isEmpty }
                            .joined(separator: " + ")
                        Text(bands.isEmpty ? "Waiting for radio telemetry..." : bands)
                            .font(.title2.bold())

                        let sub = [
                            store.dashboard.totalBandwidthLabel,
                            store.dashboard.wanIp.isEmpty ? "" : "WAN \(store.dashboard.wanIp)",
                            store.dashboard.onlineDuration.isEmpty ? "" : "Online \(store.dashboard.onlineDuration)",
                        ].filter { !$0.isEmpty }.joined(separator: " · ")
                        if !sub.isEmpty {
                            Text(sub)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }

                        HStack(spacing: 12) {
                            if let nrRsrp = store.dashboard.nrRsrpDbm {
                                MetricColumn(label: "5G RSRP", value: "\(nrRsrp.intValue) dBm", valueColor: rsrpColor(nrRsrp))
                            }
                            if let nrSinr = store.dashboard.nrSinrDb {
                                MetricColumn(label: "5G SINR", value: "\(nrSinr.intValue) dB", valueColor: sinrColor(nrSinr))
                            }
                            if let lteRsrp = store.dashboard.lteRsrpDbm {
                                MetricColumn(label: "4G RSRP", value: "\(lteRsrp.intValue) dBm", valueColor: rsrpColor(lteRsrp))
                            }
                        }
                    }

                    // Live Speed & Usage
                    DeckCard {
                        HStack(spacing: 16) {
                            VStack(alignment: .leading, spacing: 2) {
                                Label("Download", systemImage: "arrow.down")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                HStack(alignment: .firstTextBaseline, spacing: 4) {
                                    Text(formatMbps(store.dashboard.downMbps))
                                        .font(.title.bold().monospacedDigit())
                                    Text("Mbps")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            VStack(alignment: .leading, spacing: 2) {
                                Label("Upload", systemImage: "arrow.up")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                HStack(alignment: .firstTextBaseline, spacing: 4) {
                                    Text(formatMbps(store.dashboard.upMbps))
                                        .font(.title.bold().monospacedDigit())
                                    Text("Mbps")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }

                        Divider()

                        HStack {
                            MetricColumn(label: "Session RX", value: formatBytesHuman(store.dashboard.sessionRxBytes))
                            MetricColumn(label: "Session TX", value: formatBytesHuman(store.dashboard.sessionTxBytes))
                            MetricColumn(label: "Monthly", value: formatMbHuman(store.dashboard.monthlyTotalMb))
                        }
                    }

                    // Quick Access Grid
                    Text("Quick Access")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .padding(.leading, 4)

                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                        QuickAccessTile(
                            title: "Mobile Data",
                            subtitle: store.dashboard.mobileDataEnabled ? "Connected" : "Paused",
                            systemImage: "antenna.radiowaves.left.and.right",
                            active: store.dashboard.mobileDataEnabled,
                            disabled: store.busyAction || !isConnected
                        ) {
                            showMobileDataConfirm = true
                        }

                        QuickAccessTile(
                            title: "Network Mode",
                            subtitle: NetworkModes.shared.shortLabelFor(code: store.dashboard.networkModeCode).isEmpty
                                ? "Auto"
                                : NetworkModes.shared.shortLabelFor(code: store.dashboard.networkModeCode),
                            systemImage: "slider.horizontal.3",
                            active: false,
                            disabled: store.busyAction || !isConnected
                        ) {
                            showNetworkModeSheet = true
                        }

                        QuickAccessTile(
                            title: "Wi-Fi & QR",
                            subtitle: wifiSubtitle,
                            systemImage: "qrcode",
                            active: store.dashboard.wifi5Enabled || store.dashboard.wifi24Enabled,
                            disabled: !isConnected
                        ) {
                            store.refreshWifi()
                            showWifiSheet = true
                        }

                        QuickAccessTile(
                            title: "Quick Ping",
                            subtitle: "Test 8.8.8.8",
                            systemImage: "waveform.path.ecg",
                            active: false,
                            disabled: !isConnected
                        ) {
                            showQuickPingSheet = true
                            store.startPing(host: "8.8.8.8", count: 4)
                        }

                        QuickAccessTile(
                            title: "Reboot",
                            subtitle: "Restart router",
                            systemImage: "arrow.clockwise.circle",
                            active: false,
                            disabled: store.busyAction || !isConnected
                        ) {
                            showRebootConfirm = true
                        }

                        if store.capabilities.anyLockSupported {
                            QuickAccessTile(
                                title: "Band / Cell Lock",
                                subtitle: "Lock LTE & 5G",
                                systemImage: "lock",
                                active: false,
                                disabled: !isConnected
                            ) {
                                onOpenLocks()
                            }
                        }
                    }

                    // Compact Health Strip
                    DeckCard {
                        HStack {
                            MetricColumn(
                                label: "ODU Temp",
                                value: store.dashboard.temperatureC.map { "\($0.intValue)°C" } ?? "—"
                            )
                            MetricColumn(
                                label: "CPU",
                                value: store.dashboard.cpuPercent.map { "\(Int($0.doubleValue))%" } ?? "—"
                            )
                            MetricColumn(
                                label: "Uptime",
                                value: formatUptimeSeconds(store.dashboard.uptimeSeconds)
                            )
                            Button(action: onOpenDevices) {
                                Label("\(store.dashboard.connectedCount)", systemImage: "laptopcomputer.and.iphone")
                                    .font(.subheadline.weight(.semibold).monospacedDigit())
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .background(Color(.tertiarySystemFill))
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            }
            .background(Color(.systemGroupedBackground))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        showProfileSwitcher = true
                    } label: {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(statusColor)
                                .frame(width: 8, height: 8)
                            Text(store.activeProfile?.name ?? "CellDeck")
                                .font(.headline)
                                .foregroundStyle(.primary)
                            Image(systemName: "chevron.down")
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        store.refreshNow()
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
            .alert(
                store.dashboard.mobileDataEnabled ? "Pause Mobile Data?" : "Enable Mobile Data?",
                isPresented: $showMobileDataConfirm
            ) {
                Button(
                    store.dashboard.mobileDataEnabled ? "Pause Data" : "Enable",
                    role: store.dashboard.mobileDataEnabled ? .destructive : nil
                ) {
                    store.toggleMobileData(!store.dashboard.mobileDataEnabled)
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(
                    store.dashboard.mobileDataEnabled
                        ? "Turning off mobile data will disconnect all devices on this router from the internet until re-enabled."
                        : "Reconnect this router to the cellular network?"
                )
            }
            .alert("Reboot \(store.activeProfile?.name ?? "Router")?", isPresented: $showRebootConfirm) {
                Button("Reboot", role: .destructive) {
                    store.rebootRouter()
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Connected Wi-Fi and cellular sessions will drop for ~2 minutes while the router restarts.")
            }
            .sheet(isPresented: $showProfileSwitcher) {
                ProfileSwitcherSheet()
            }
            .sheet(isPresented: $showNetworkModeSheet) {
                NetworkModeSheet(
                    model: store.activeProfile?.model ?? .genericZlt,
                    currentCode: store.dashboard.networkModeCode
                )
            }
            .sheet(isPresented: $showWifiSheet) {
                QuickWifiSheet()
            }
            .sheet(isPresented: $showQuickPingSheet, onDismiss: { store.stopDiagnostic() }) {
                QuickPingSheet(onOpenFull: onOpenFullPingTrace)
            }
        }
    }

    private var wifiSubtitle: String {
        let parts = [
            store.dashboard.wifi5Enabled ? "5G" : nil,
            store.dashboard.wifi24Enabled ? "2.4G" : nil,
        ].compactMap { $0 }
        return parts.isEmpty ? "Off" : parts.joined(separator: " + ")
    }

    private var statusColor: Color {
        switch store.status {
        case .connected: return .green
        case .connecting: return .orange
        case .needsSetup: return .gray
        default: return .red
        }
    }
}

private struct QuickAccessTile: View {
    let title: String
    let subtitle: String
    let systemImage: String
    let active: Bool
    let disabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: systemImage)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(active ? Color.accentColor : .primary)
                    .frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.82)
                    Text(subtitle)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 13)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(active ? Color.accentColor.opacity(0.16) : Color(.secondarySystemGroupedBackground))
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.55 : 1.0)
    }
}

private struct ProfileSwitcherSheet: View {
    @EnvironmentObject private var store: CellDeckStore
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(store.profiles, id: \.id) { profile in
                    let active = profile.id == store.activeProfile?.id
                    Button {
                        dismiss()
                        store.selectProfile(profile.id)
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(profile.name).font(.headline).foregroundStyle(.primary)
                                Text("\(profile.model.displayName) · \(profile.host)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            if active {
                                Image(systemName: "checkmark")
                                    .foregroundStyle(Color.accentColor)
                            }
                        }
                    }
                }
                Button {
                    dismiss()
                    store.openAddRouter()
                } label: {
                    Label("Add Another Router", systemImage: "plus.circle.fill")
                }
            }
            .navigationTitle("Saved Routers")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium])
    }
}

private struct QuickWifiSheet: View {
    @EnvironmentObject private var store: CellDeckStore
    @Environment(\.dismiss) private var dismiss
    @State private var show5gQr = true

    private var selectedBand: WifiBandConfig? {
        show5gQr ? (store.wifi.band5 ?? store.wifi.band24) : (store.wifi.band24 ?? store.wifi.band5)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if store.wifi.band5 == nil && store.wifi.band24 == nil {
                        ProgressView().padding(.vertical, 32)
                    } else {
                        if let b5 = store.wifi.band5 {
                            DeckCard {
                                Toggle("5 GHz · \(b5.ssid)", isOn: Binding(
                                    get: { b5.enabled },
                                    set: { store.saveWifi(b5.copyWith(enabled: $0)) }
                                ))
                                .disabled(store.busyAction)
                            }
                        }
                        if let b24 = store.wifi.band24 {
                            DeckCard {
                                Toggle("2.4 GHz · \(b24.ssid)", isOn: Binding(
                                    get: { b24.enabled },
                                    set: { store.saveWifi(b24.copyWith(enabled: $0)) }
                                ))
                                .disabled(store.busyAction)
                            }
                        }

                        if store.wifi.band5 != nil && store.wifi.band24 != nil {
                            Picker("QR Band", selection: $show5gQr) {
                                Text("5 GHz QR").tag(true)
                                Text("2.4 GHz QR").tag(false)
                            }
                            .pickerStyle(.segmented)
                        }

                        if let band = selectedBand {
                            DeckCard {
                                VStack(spacing: 10) {
                                    QrCodeView(payload: store.formatWifiQr(band))
                                    Text(band.ssid).font(.headline)
                                    if !band.password.isEmpty {
                                        Button {
                                            UIPasteboard.general.string = band.password
                                        } label: {
                                            Label("Copy Password", systemImage: "doc.on.doc")
                                        }
                                        .buttonStyle(.bordered)
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("Wi-Fi & Share QR")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }
}

private struct QuickPingSheet: View {
    @EnvironmentObject private var store: CellDeckStore
    @Environment(\.dismiss) private var dismiss
    let onOpenFull: () -> Void

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                if let summary = store.diagnostics.summary {
                    HStack(spacing: 8) {
                        if let avg = summary.avgMs {
                            PillBadge(text: String(format: "Avg %.1f ms", avg.doubleValue))
                        }
                        PillBadge(text: "\(summary.lossPercent)% loss")
                        PillBadge(text: "\(summary.received)/\(summary.transmitted) rx")
                    }
                }

                ScrollView {
                    Text(store.diagnostics.errorMessage ?? (store.diagnostics.rawOutput.isEmpty ? "Starting ping..." : store.diagnostics.rawOutput))
                        .font(.system(.caption, design: .monospaced))
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(12)
                }
                .background(Color(.secondarySystemGroupedBackground))
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))

                HStack {
                    Button("Open Full Ping & Trace") {
                        dismiss()
                        onOpenFull()
                    }
                    Spacer()
                    Button("Re-run") {
                        store.startPing(host: "8.8.8.8", count: 4)
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(16)
            .background(Color(.systemGroupedBackground))
            .navigationTitle("Quick Ping · \(store.diagnostics.targetHost)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Close") {
                        store.stopDiagnostic()
                        dismiss()
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

private extension WifiBandConfig {
    func copyWith(enabled: Bool) -> WifiBandConfig {
        WifiBandConfig(
            is5GHz: is5GHz,
            enabled: enabled,
            ssid: ssid,
            password: password,
            broadcastSsid: broadcastSsid,
            authType: authType,
            wifiSames: wifiSames,
            wifiWmm: wifiWmm,
            channel: channel
        )
    }
}
