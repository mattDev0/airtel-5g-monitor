import SwiftUI
import CellDeckShared

private enum DeviceFilter: String, CaseIterable, Identifiable {
    case all = "All"
    case wifi5 = "5 GHz"
    case wifi24 = "2.4 GHz"
    case lan = "LAN"

    var id: String { rawValue }
}

struct DevicesView: View {
    @EnvironmentObject private var store: CellDeckStore
    @State private var filter: DeviceFilter = .all

    private var filtered: [ClientDevice] {
        switch filter {
        case .all: return store.devices
        case .wifi5: return store.devices.filter { $0.iface == .wifi5g }
        case .wifi24: return store.devices.filter { $0.iface == .wifi24g }
        case .lan: return store.devices.filter { $0.iface == .lan }
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 10) {
                Picker("Interface", selection: $filter) {
                    ForEach(DeviceFilter.allCases) { f in
                        Text(f.rawValue).tag(f)
                    }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.top, 8)

                if filtered.isEmpty {
                    Spacer()
                    Text("No devices in this category.")
                        .foregroundStyle(.secondary)
                    Spacer()
                } else {
                    ScrollView {
                        LazyVStack(spacing: 10) {
                            ForEach(filtered, id: \.mac) { client in
                                DeviceRowCard(client: client)
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 16)
                    }
                }
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("Devices (\(store.devices.count))")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { store.refreshNow() } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
        }
    }
}

private struct DeviceRowCard: View {
    let client: ClientDevice

    private var badgeLabel: String {
        switch client.iface {
        case .wifi5g: return "5G"
        case .wifi24g: return "2.4G"
        case .lan: return "LAN"
        default: return "Client"
        }
    }

    var body: some View {
        DeckCard {
            HStack {
                Image(systemName: client.iface == .lan ? "cable.connector" : "wifi")
                    .foregroundStyle(Color.accentColor)
                VStack(alignment: .leading, spacing: 2) {
                    Text(client.hostname).font(.headline)
                    let addr = [client.ip, client.mac].filter { !$0.isEmpty }.joined(separator: " · ")
                    Text(addr)
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                Spacer()
                PillBadge(text: badgeLabel)
            }

            if client.rssiDbm != nil || client.txRateMbps != nil {
                HStack(spacing: 14) {
                    if let rssi = client.rssiDbm {
                        Text("RSSI \(rssi.intValue) dBm")
                    }
                    if let tx = client.txRateMbps {
                        Text("Live TX \(tx.intValue) Mbps")
                    }
                    if let rx = client.rxRateMbps {
                        Text("RX \(rx.intValue) Mbps")
                    }
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
            }
        }
    }
}
