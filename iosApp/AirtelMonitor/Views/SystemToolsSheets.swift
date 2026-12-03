import SwiftUI

public struct ScheduledRebootSheet: View {
    @ObservedObject public var viewModel: SystemToolsViewModel
    @Environment(\.dismiss) private var dismiss

    @State private var enabled = false
    @State private var selectedTime = Calendar.current.date(bySettingHour: 3, minute: 0, second: 0, of: Date()) ?? Date()
    @State private var selectedDays: Set<String> = ["1", "3", "5"]

    private static let dayLabels: [(id: String, name: String)] = [
        ("1", "Mon"), ("2", "Tue"), ("3", "Wed"), ("4", "Thu"),
        ("5", "Fri"), ("6", "Sat"), ("7", "Sun")
    ]

    public init(viewModel: SystemToolsViewModel) { self.viewModel = viewModel }

    public var body: some View {
        NavigationStack {
            Form {
                if let err = viewModel.sheetError {
                    Section { Text(err).font(.caption).foregroundStyle(AirtelTheme.error) }
                }
                Section("Automatic Restart Schedule") {
                    Toggle("Enable Scheduled Reboot", isOn: $enabled).tint(AirtelTheme.accent)
                    if enabled {
                        DatePicker("Restart Time", selection: $selectedTime, displayedComponents: .hourAndMinute)
                        ForEach(Self.dayLabels, id: \.id) { day in
                            let active = selectedDays.contains(day.id)
                            Button {
                                if active { selectedDays.remove(day.id) } else { selectedDays.insert(day.id) }
                            } label: {
                                HStack {
                                    Text(day.name).foregroundStyle(.primary)
                                    Spacer()
                                    if active { Image(systemName: "checkmark").foregroundStyle(AirtelTheme.accent) }
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Scheduled Reboot")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Save") {
                        let cal = Calendar.current
                        let daysStr = Self.dayLabels.map(\.id).filter { selectedDays.contains($0) }.joined(separator: ",")
                        viewModel.saveScheduledReboot(
                            enabled: enabled,
                            hour: cal.component(.hour, from: selectedTime),
                            minute: cal.component(.minute, from: selectedTime),
                            weekDays: daysStr
                        )
                    }
                    .disabled(viewModel.sheetBusy)
                }
            }
            .onAppear { seed() }
            .onChange(of: viewModel.scheduledReboot) { _ in seed() }
        }
    }

    private func seed() {
        let s = viewModel.scheduledReboot
        enabled = s.enabled
        let parts = s.timeHhMm.split(separator: ":").compactMap { Int($0) }
        if parts.count == 2 {
            selectedTime = Calendar.current.date(bySettingHour: parts[0], minute: parts[1], second: 0, of: Date()) ?? selectedTime
        }
        let parsedDays = Set(s.weekDays.split(separator: ",").map(String.init).filter { $0 != "0" && !$0.isEmpty })
        if !parsedDays.isEmpty { selectedDays = parsedDays }
    }
}

public struct SystemLogsSheet: View {
    @ObservedObject public var viewModel: SystemToolsViewModel
    @Environment(\.dismiss) private var dismiss

    @State private var sizeKb = "200"
    @State private var logGrade: LogGrade = .defaultLevel

    public init(viewModel: SystemToolsViewModel) { self.viewModel = viewModel }

    public var body: some View {
        NavigationStack {
            List {
                if let err = viewModel.sheetError {
                    Section { Text(err).font(.caption).foregroundStyle(AirtelTheme.error) }
                }

                if viewModel.logSettingsAccessDenied {
                    Section("Log Configuration") {
                        Text("Log grade and size controls are restricted on this router account. Recent log entries remain viewable below.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                } else {
                    Section("Log Configuration") {
                        TextField("Max Log Size KB (1–2000)", text: $sizeKb).keyboardType(.numberPad)
                        Picker("Severity Grade", selection: $logGrade) {
                            ForEach(LogGrade.allCases) { g in
                                Text(g.label).tag(g)
                            }
                        }
                        HStack {
                            Button("Save Log Config") {
                                if let kb = Int(sizeKb) {
                                    viewModel.saveLogSettings(sizeKb: kb, grade: logGrade)
                                }
                            }
                            Spacer()
                            Button("Clear Logs", role: .destructive) {
                                viewModel.clearSystemLogs()
                            }
                        }
                        .disabled(viewModel.sheetBusy)
                    }
                }

                Section("Recent Router Entries (\(viewModel.logs.count))") {
                    if viewModel.logsLoading {
                        ProgressView()
                    } else if viewModel.logs.isEmpty {
                        Text("No log lines returned by router.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else {
                        ForEach(viewModel.logs.prefix(200)) { entry in
                            VStack(alignment: .leading, spacing: 2) {
                                if !entry.time.isEmpty || !entry.type.isEmpty {
                                    Text("\(entry.time) \(entry.type)")
                                        .font(.caption2.monospacedDigit().weight(.bold))
                                        .foregroundStyle(.secondary)
                                }
                                Text(entry.message)
                                    .font(.caption.monospaced())
                                    .textSelection(.enabled)
                            }
                        }
                    }
                }
            }
            .navigationTitle("System Logs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } }
            }
            .onAppear {
                sizeKb = "\(viewModel.logSettings.logSizeKb)"
                logGrade = viewModel.logSettings.logGrade
            }
            .onChange(of: viewModel.logSettings) { cfg in
                sizeKb = "\(cfg.logSizeKb)"
                logGrade = cfg.logGrade
            }
        }
    }
}
