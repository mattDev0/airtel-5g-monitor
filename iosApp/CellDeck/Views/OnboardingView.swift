import SwiftUI
import CellDeckShared

struct OnboardingView: View {
    @EnvironmentObject private var store: CellDeckStore

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    HStack(spacing: 12) {
                        Image(systemName: "antenna.radiowaves.left.and.right")
                            .font(.title2.weight(.semibold))
                            .foregroundStyle(Color.accentColor)
                            .padding(12)
                            .background(Color.accentColor.opacity(0.15))
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        VStack(alignment: .leading, spacing: 2) {
                            Text("CellDeck")
                                .font(.title.bold())
                            Text("ZLT 5G/4G Router Console")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.top, 8)

                    RouterFormBody(onCancel: nil)
                }
                .padding(20)
            }
            .background(Color(.systemGroupedBackground))
        }
    }
}

struct AddRouterSheet: View {
    @EnvironmentObject private var store: CellDeckStore
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                RouterFormBody(onCancel: { dismiss() })
                    .padding(20)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle(store.onboarding.editingProfileId == nil ? "Connect Router" : "Edit Router")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
    }
}

private struct RouterFormBody: View {
    @EnvironmentObject private var store: CellDeckStore
    @State private var showPassword = false
    let onCancel: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                TextField("Router Gateway IP", text: $store.onboarding.hostInput)
                    .textFieldStyle(.roundedBorder)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()

                Button {
                    store.probeOnboardingHost()
                } label: {
                    if store.onboarding.probing {
                        ProgressView()
                            .frame(width: 64)
                    } else {
                        Label("Detect", systemImage: "magnifyingglass")
                    }
                }
                .buttonStyle(.bordered)
                .disabled(store.onboarding.probing || store.onboarding.hostInput.trimmingCharacters(in: .whitespaces).isEmpty)
            }

            if let probe = store.onboarding.probeResult {
                DeckCard(tint: Color.accentColor.opacity(0.14)) {
                    HStack(spacing: 10) {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(Color.accentColor)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(probe.iduModel.isEmpty ? probe.boardType : "\(probe.boardType) + \(probe.iduModel)")
                                .font(.headline)
                            let details = [probe.operatorName, probe.networkType, probe.firmwareVersion.isEmpty ? "" : "fw \(probe.firmwareVersion)"]
                                .filter { !$0.isEmpty }
                                .joined(separator: " · ")
                            if !details.isEmpty {
                                Text(details)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                        if !probe.operatorName.isEmpty {
                            PillBadge(text: probe.operatorName)
                        }
                    }
                }
            }

            if let err = store.onboarding.probeError {
                Text(err)
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            TextField("Profile Name", text: $store.onboarding.nameInput)
                .textFieldStyle(.roundedBorder)

            TextField("Login Username", text: $store.onboarding.usernameInput)
                .textFieldStyle(.roundedBorder)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()

            HStack {
                Group {
                    if showPassword {
                        TextField("Router Password", text: $store.onboarding.passwordInput)
                    } else {
                        SecureField("Router Password", text: $store.onboarding.passwordInput)
                    }
                }
                .textFieldStyle(.roundedBorder)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()

                Button {
                    showPassword.toggle()
                } label: {
                    Image(systemName: showPassword ? "eye.slash" : "eye")
                        .foregroundStyle(.secondary)
                }
            }

            if let saveError = store.onboarding.saveError {
                Text(saveError)
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            Button {
                store.saveOnboardingRouter()
            } label: {
                HStack {
                    if store.onboarding.saving {
                        ProgressView().tint(.white)
                    }
                    Text(store.onboarding.saving ? "Connecting..." : "Verify & Connect")
                        .fontWeight(.semibold)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .disabled(store.onboarding.saving || store.onboarding.hostInput.isEmpty || store.onboarding.passwordInput.isEmpty)
        }
    }
}
