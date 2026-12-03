import SwiftUI
import CellDeckShared

struct SignalView: View {
    @EnvironmentObject private var store: CellDeckStore
    @State private var showModeSheet = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    DeckCard {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Network Mode").font(.headline)
                                Text(store.signal.networkModeLabel.isEmpty ? "Automatic" : store.signal.networkModeLabel)
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Button("Change") {
                                showModeSheet = true
                            }
                            .buttonStyle(.bordered)
                            .disabled(store.busyAction)
                        }
                    }

                    if store.signal.nr.hasData {
                        RadioMetricsCard(title: "5G NR", radio: store.signal.nr)
                    }
                    if store.signal.lte.hasData {
                        RadioMetricsCard(title: "4G LTE Anchor", radio: store.signal.lte)
                    }
                    if !store.signal.nr.hasData && !store.signal.lte.hasData {
                        DeckCard {
                            Text("No cellular RF telemetry available yet.")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }

                    if !store.signal.neighbours.isEmpty {
                        DeckCard {
                            Text("Neighbour Cells (\(store.signal.neighbours.count))")
                                .font(.headline)
                            ForEach(Array(store.signal.neighbours.enumerated()), id: \.offset) { idx, cell in
                                if idx > 0 { Divider() }
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text("\(cell.rat) · PCI \(cell.pci.isEmpty ? "—" : cell.pci)")
                                            .font(.subheadline.weight(.semibold))
                                        Text("Freq \(cell.frequency.isEmpty ? "—" : cell.frequency)")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Text(cell.rsrpDbm.map { "\($0.intValue) dBm" } ?? "—")
                                        .font(.subheadline.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(rsrpColor(cell.rsrpDbm))
                                }
                            }
                        }
                    }

                    if store.capabilities.bandLockSupported, let bandLock = store.bandLock, !bandLock.restricted {
                        BandLockCard(state: bandLock)
                    }

                    if store.capabilities.cellLockSupported, let cellLock = store.cellLock, !cellLock.restricted {
                        CellLockCard(state: cellLock)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("Radio & Signal")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { store.refreshSignal() } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
            .onAppear { store.refreshSignal() }
            .sheet(isPresented: $showModeSheet) {
                NetworkModeSheet(
                    model: store.activeProfile?.model ?? .genericZlt,
                    currentCode: store.signal.networkModeCode
                )
            }
        }
    }
}

private struct RadioMetricsCard: View {
    let title: String
    let radio: RadioMetrics

    var body: some View {
        DeckCard {
            HStack {
                Text(title).font(.headline)
                Spacer()
                if !radio.band.isEmpty {
                    PillBadge(
                        text: radio.band,
                        background: Color.accentColor.opacity(0.18),
                        foreground: Color.accentColor
                    )
                }
                if !radio.bandwidthMhz.isEmpty {
                    PillBadge(text: "\(radio.bandwidthMhz) MHz")
                }
            }

            HStack {
                MetricColumn(label: "RSRP", value: radio.rsrpDbm.map { "\($0.intValue) dBm" } ?? "—", valueColor: rsrpColor(radio.rsrpDbm))
                MetricColumn(label: "SINR", value: radio.sinrDb.map { "\($0.intValue) dB" } ?? "—", valueColor: sinrColor(radio.sinrDb))
                MetricColumn(label: "RSRQ", value: radio.rsrqDb.map { "\($0.intValue) dB" } ?? "—")
                MetricColumn(label: "RSSI", value: radio.rssiDbm.map { "\($0.intValue) dBm" } ?? "—")
            }

            Divider()

            HStack {
                MetricColumn(label: "PCI", value: radio.pci)
                MetricColumn(label: "Freq", value: radio.earfcnOrArfcn)
                MetricColumn(label: "CQI", value: radio.cqi)
                MetricColumn(label: "Rank", value: radio.rank)
            }

            HStack {
                let mcs = (radio.dlMcs.isEmpty && radio.ulMcs.isEmpty) ? "—" : "\(radio.dlMcs.isEmpty ? "-" : radio.dlMcs) / \(radio.ulMcs.isEmpty ? "-" : radio.ulMcs)"
                let qam = (radio.dlQam.isEmpty && radio.ulQam.isEmpty) ? "—" : "\(radio.dlQam.isEmpty ? "-" : radio.dlQam) / \(radio.ulQam.isEmpty ? "-" : radio.ulQam)"
                MetricColumn(label: "DL / UL MCS", value: mcs)
                MetricColumn(label: "QAM", value: qam)
                MetricColumn(label: "BLER", value: radio.bler.isEmpty ? "—" : "\(radio.bler)%")
            }

            if !radio.enbId.isEmpty || !radio.cellId.isEmpty || !radio.mimo.isEmpty {
                HStack {
                    if !radio.enbId.isEmpty { MetricColumn(label: "eNodeB", value: radio.enbId) }
                    if !radio.cellId.isEmpty { MetricColumn(label: "Cell ID", value: radio.cellId) }
                    if !radio.mimo.isEmpty { MetricColumn(label: "MIMO", value: radio.mimo) }
                }
            }
        }
    }
}

private struct BandLockCard: View {
    @EnvironmentObject private var store: CellDeckStore
    let state: BandLockState
    @State private var nrEnabled: Bool
    @State private var lteEnabled: Bool
    @State private var nrSelected: Set<Int32>
    @State private var lteSelected: Set<Int32>

    init(state: BandLockState) {
        self.state = state
        _nrEnabled = State(initialValue: state.band5gEnabled)
        _lteEnabled = State(initialValue: state.band4gEnabled)
        _nrSelected = State(initialValue: Set(state.locked5gBands.map { $0.int32Value }))
        _lteSelected = State(initialValue: Set(state.locked4gBands.map { $0.int32Value }))
    }

    var body: some View {
        DeckCard {
            Text("Band Lock").font(.headline)
            if !state.supported5gBands.isEmpty {
                Toggle("5G NR Band Lock", isOn: $nrEnabled)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach(state.supported5gBands, id: \.self) { band in
                            let val = band.int32Value
                            let picked = nrSelected.contains(val)
                            Button("n\(val)") {
                                if picked { nrSelected.remove(val) } else { nrSelected.insert(val) }
                            }
                            .buttonStyle(.bordered)
                            .tint(picked ? Color.accentColor : .secondary)
                        }
                    }
                }
            }
            if !state.supported4gBands.isEmpty {
                Toggle("4G LTE Band Lock", isOn: $lteEnabled)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach(state.supported4gBands, id: \.self) { band in
                            let val = band.int32Value
                            let picked = lteSelected.contains(val)
                            Button("B\(val)") {
                                if picked { lteSelected.remove(val) } else { lteSelected.insert(val) }
                            }
                            .buttonStyle(.bordered)
                            .tint(picked ? Color.accentColor : .secondary)
                        }
                    }
                }
            }
            Button("Apply Band Lock") {
                let updated = BandLockState(
                    band4gEnabled: lteEnabled,
                    supported4gBands: state.supported4gBands,
                    locked4gBands: Set(lteSelected.map { KotlinInt(int: $0) }),
                    band5gEnabled: nrEnabled,
                    supported5gBands: state.supported5gBands,
                    locked5gBands: Set(nrSelected.map { KotlinInt(int: $0) }),
                    restricted: false
                )
                store.saveBandLock(updated)
            }
            .buttonStyle(.borderedProminent)
            .frame(maxWidth: .infinity)
            .disabled(store.busyAction)
        }
    }
}

private struct CellLockCard: View {
    @EnvironmentObject private var store: CellDeckStore
    let state: CellLockState
    @State private var enabled: Bool
    @State private var band: String
    @State private var freq: String
    @State private var pci: String

    init(state: CellLockState) {
        self.state = state
        _enabled = State(initialValue: state.nrLockEnabled)
        _band = State(initialValue: state.nrEntries.first?.band ?? state.currentNrBand)
        _freq = State(initialValue: state.nrEntries.first?.freq ?? state.currentNrFreq)
        _pci = State(initialValue: state.nrEntries.first?.pci ?? state.currentNrPci)
    }

    var body: some View {
        DeckCard {
            Toggle("5G Physical Cell Lock (\(state.nrStatus))", isOn: $enabled)
            HStack {
                TextField("Band", text: $band).textFieldStyle(.roundedBorder)
                TextField("ARFCN", text: $freq).textFieldStyle(.roundedBorder)
                TextField("PCI", text: $pci).textFieldStyle(.roundedBorder)
            }
            Button("Apply 5G Cell Lock") {
                let entry = CellLockEntry(band: band, freq: freq, pci: pci)
                store.saveCellLock(isNr: true, enabled: enabled, entries: [entry])
            }
            .buttonStyle(.borderedProminent)
            .frame(maxWidth: .infinity)
            .disabled(store.busyAction)
        }
    }
}
