import SwiftUI

public struct MobileNetworkSheet: View {
    @ObservedObject public var viewModel: SettingsHubViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var selectedMode = "1C"
    @State private var pendingConfirm: ConfirmPromptRequest?

    private static let modes: [(code: String, label: String)] = [
        ("1E", "Auto (5G/4G/3G)"),
        ("1C", "5G SA + NSA / 4G"),
        ("C", "5G NSA Only"),
        ("4", "4G LTE Only")
    ]

    public init(viewModel: SettingsHubViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        NavigationStack {
            Form {
                if let err = viewModel.sheetError {
                    Section { Text(err).font(.caption).foregroundStyle(AirtelTheme.error) }
                }

                if viewModel.featureFlags.lockPlmnFlag {
                    Section {
                        Text("Network mode is locked by your carrier PLMN policy.")
                            .font(.caption)
                            .foregroundStyle(AirtelTheme.warning)
                    }
                }

                Section("Preferred Network Mode") {
                    ForEach(Self.modes, id: \.code) { mode in
                        Button {
                            selectedMode = mode.code
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(NetworkModeCatalog.labelFor(mode.code))
                                        .foregroundStyle(.primary)
                                    Text("Code \(mode.code)")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                if selectedMode.caseInsensitiveCompare(mode.code) == .orderedSame {
                                    Image(systemName: "checkmark.circle.fill")
                                        .foregroundStyle(AirtelTheme.accent)
                                }
                            }
                        }
                        .disabled(viewModel.featureFlags.lockPlmnFlag || viewModel.sheetSaving)
                    }

                    Button("Apply Network Mode") {
                        pendingConfirm = ConfirmPromptRequest(
                            title: "Change Network Mode?",
                            impactMessage: "Cellular internet will briefly drop while the modem re-registers on the selected radio mode.",
                            confirmLabel: "Apply Mode",
                            tier: .connectivity,
                            onConfirm: { viewModel.setNetworkMode(selectedMode) }
                        )
                    }
                    .disabled(viewModel.featureFlags.lockPlmnFlag || viewModel.sheetSaving)
                }

                Section("Carrier Aggregation & Roaming") {
                    Toggle("LTE Carrier Aggregation", isOn: Binding(
                        get: { viewModel.mobileAdvanced.lteCa },
                        set: { viewModel.setLteCa($0) }
                    ))
                    .tint(AirtelTheme.accent)
                    .disabled(viewModel.sheetSaving)

                    Toggle("5G NR Carrier Aggregation", isOn: Binding(
                        get: { viewModel.mobileAdvanced.nrCa },
                        set: { viewModel.setNrCa($0) }
                    ))
                    .tint(AirtelTheme.accent)
                    .disabled(viewModel.sheetSaving)

                    Toggle("Data Roaming", isOn: Binding(
                        get: { viewModel.mobileAdvanced.roamingEnable },
                        set: { viewModel.setRoaming($0) }
                    ))
                    .tint(AirtelTheme.accent)
                    .disabled(viewModel.sheetSaving)
                }
            }
            .navigationTitle("Mobile Network")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } }
            }
            .onAppear {
                if !viewModel.mobileAdvanced.networkMode.isEmpty {
                    selectedMode = viewModel.mobileAdvanced.networkMode
                }
            }
            .onChange(of: viewModel.mobileAdvanced) { cfg in
                if !cfg.networkMode.isEmpty { selectedMode = cfg.networkMode }
            }
            .sheet(item: $pendingConfirm) { req in
                ConfirmSheet(request: req).presentationDetents([.medium])
            }
        }
    }
}

public struct LanDhcpSheet: View {
    @ObservedObject public var viewModel: SettingsHubViewModel
    @Environment(\.dismiss) private var dismiss

    @State private var lanIp = ""
    @State private var netMask = ""
    @State private var dhcpEnabled = true
    @State private var ipBegin = ""
    @State private var ipEnd = ""
    @State private var expireTime = "24h"
    @State private var dns1 = ""
    @State private var dns2 = ""
    @State private var localError: String?
    @State private var pendingConfirm: ConfirmPromptRequest?

    public init(viewModel: SettingsHubViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        NavigationStack {
            Form {
                if let err = localError ?? viewModel.sheetError {
                    Section { Text(err).font(.caption).foregroundStyle(AirtelTheme.error) }
                }

                Section("Router LAN") {
                    TextField("LAN IP", text: $lanIp).keyboardType(.numbersAndPunctuation)
                    TextField("Subnet Mask", text: $netMask).keyboardType(.numbersAndPunctuation)
                }

                Section("DHCP Pool") {
                    Toggle("Enable DHCP Server", isOn: $dhcpEnabled).tint(AirtelTheme.accent)
                    if dhcpEnabled {
                        TextField("Start IP", text: $ipBegin).keyboardType(.numbersAndPunctuation)
                        TextField("End IP", text: $ipEnd).keyboardType(.numbersAndPunctuation)
                        TextField("Lease Time (e.g. 24h)", text: $expireTime)
                    }
                }

                Section("DNS Override (Optional)") {
                    TextField("Primary DNS", text: $dns1).keyboardType(.numbersAndPunctuation)
                    TextField("Secondary DNS", text: $dns2).keyboardType(.numbersAndPunctuation)
                }
            }
            .navigationTitle("LAN & DHCP")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Save") { validateAndConfirm() }
                        .disabled(viewModel.sheetSaving)
                }
            }
            .onAppear { seed() }
            .onChange(of: viewModel.lanConfig) { _ in seed() }
            .sheet(item: $pendingConfirm) { req in
                ConfirmSheet(request: req).presentationDetents([.medium])
            }
        }
    }

    private func seed() {
        let c = viewModel.lanConfig
        lanIp = c.lanIp
        netMask = c.netMask
        dhcpEnabled = c.dhcpEnabled
        ipBegin = c.ipBegin
        ipEnd = c.ipEnd
        expireTime = c.expireTime
        dns1 = c.primaryDns
        dns2 = c.secondaryDns
    }

    private func validateAndConfirm() {
        localError = nil
        if let err = WifiAndLanValidators.validateDhcpSettings(
            lanIp: lanIp,
            netMask: netMask,
            dhcpEnabled: dhcpEnabled,
            ipBegin: ipBegin,
            ipEnd: ipEnd
        ) {
            localError = err
            return
        }
        pendingConfirm = ConfirmPromptRequest(
            title: "Save LAN & DHCP?",
            impactMessage: "Changing LAN subnet or DHCP restarts local leases for connected devices.",
            confirmLabel: "Save LAN Settings",
            tier: .connectivity,
            onConfirm: {
                let cur = viewModel.lanConfig
                let next = LanConfig(
                    lanIp: lanIp,
                    netMask: netMask,
                    dhcpEnabled: dhcpEnabled,
                    ipBegin: ipBegin,
                    ipEnd: ipEnd,
                    expireTime: expireTime,
                    primaryDns: dns1,
                    secondaryDns: dns2,
                    ipv6PrimaryDns: cur.ipv6PrimaryDns,
                    ipv6SecondaryDns: cur.ipv6SecondaryDns
                )
                viewModel.saveLanDhcp(next)
            }
        )
    }
}
