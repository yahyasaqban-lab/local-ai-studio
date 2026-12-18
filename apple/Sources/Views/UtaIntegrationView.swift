import SwiftUI

/// Agents Hub: serves Local AI Studio as an OpenAI-compatible provider to UTA + Hayula Agents,
/// and drives both agents from Apple devices.
struct UtaIntegrationView: View {
    @ObservedObject var viewModel: StudioViewModel
    var onOpenWorkbench: () -> Void

    @State private var portText = "8080"
    @State private var allowLan = false
    @State private var tokenDraft = ""
    @State private var hayulaTask = ""
    @State private var hayulaPlan = false

    var body: some View {
        Form {
            providerSection
            utaSection
            hayulaSection
            logSection
        }
        .formStyle(.grouped)
        .onAppear {
            let s = viewModel.utaServerStatus
            portText = String(s.port)
            allowLan = s.allowLan
            tokenDraft = s.bearerToken
        }
    }

    private var providerSection: some View {
        Section("1. Local AI Studio → OpenAI-compatible provider") {
            let s = viewModel.utaServerStatus
            Text(s.isRunning ? "Running on \(s.preferredEndpointForUta)" : "Stopped")
                .foregroundStyle(s.isRunning ? .green : .secondary)
            if let err = s.error { Text(err).foregroundStyle(.red).font(.caption) }
            HStack {
                TextField("Port (8080 llama.cpp, 1234 LM Studio, 3456 Hayula)", text: $portText)
                #if os(iOS)
                    .keyboardType(.numberPad)
                #endif
                Menu("Presets") {
                    Button("8080 (llama.cpp)") { portText = "8080" }
                    Button("1234 (LM Studio)") { portText = "1234" }
                    Button("3456 (Hayula)") { portText = "3456" }
                }
            }
            Toggle("Allow LAN access (binds 0.0.0.0)", isOn: $allowLan)
            SecureField("Optional bearer token", text: $tokenDraft)
            if allowLan && tokenDraft.isEmpty {
                Text("Tip: set a bearer token when exposing the server on your LAN.")
                    .font(.caption).foregroundStyle(.orange)
            }
            HStack {
                if s.isRunning {
                    Button("Stop server", role: .destructive) { viewModel.stopUtaLocalServer() }
                } else {
                    Button("Start server") {
                        viewModel.startUtaLocalServer(port: Int(portText) ?? 8080, allowLan: allowLan, bearerToken: tokenDraft)
                    }
                }
                #if os(macOS)
                Button("Write ~/.uta/settings.json") { viewModel.saveLocalStudioToUtaSettingsFile() }
                #endif
            }
            Text("uta --base-url \(s.preferredEndpointForUta)")
                .font(.system(.caption, design: .monospaced)).textSelection(.enabled)
        }
    }

    private var utaSection: some View {
        Section("2. UTA v7.1 agent daemon (:8765)") {
            let snap = viewModel.utaDaemonSnapshot
            TextField("UTA daemon URL", text: $viewModel.utaDaemonUrl)
            Text(snap.statusMessage).font(.caption)
            if snap.reachable {
                Text("Provider: \(snap.activeProvider) • Model: \(snap.activeModel)").font(.caption)
                Picker("Tool permission", selection: Binding(
                    get: { snap.permissionMode },
                    set: { viewModel.setUtaPermissionMode($0) }
                )) {
                    Text("ask").tag("ask"); Text("allow").tag("allow"); Text("deny").tag("deny")
                }
                .pickerStyle(.segmented)
            }
            HStack {
                Button("Probe") { viewModel.probeUtaDaemon() }.disabled(viewModel.isProbingUta)
                Button("Link UTA to Local AI Studio") { viewModel.linkLocalStudioToRunningUta() }
            }
            HStack {
                Button("Chat with UTA in Workbench") {
                    viewModel.setWorkbenchBackend(.utaAgent)
                    onOpenWorkbench()
                }
                if snap.reachable { Button("Reset history") { viewModel.resetUtaAgentHistory() } }
            }
        }
    }

    private var hayulaSection: some View {
        Section("3. Hayula Agents (:5050)") {
            let hs = viewModel.hayulaSnapshot
            Text(hs.reachable
                 ? hs.message + (hs.model.isEmpty ? "" : " • \(hs.provider) / \(hs.model)")
                 : "Offline: \(hs.message)")
                .foregroundStyle(hs.reachable ? .green : .secondary)
            TextField("Hayula dashboard URL (or full #token= URL)", text: Binding(
                get: { viewModel.hayulaUrl },
                set: { viewModel.updateHayulaUrl($0) }
            ))
            SecureField("Dashboard token (printed by `hayula dashboard`)", text: Binding(
                get: { viewModel.hayulaToken },
                set: { viewModel.updateHayulaToken($0) }
            ))
            HStack {
                Button("Probe") { viewModel.probeHayula() }
                Button("Link Hayula to Local AI Studio") { viewModel.linkLocalStudioToHayula() }
                Button("Chat with Hayula in Workbench") {
                    viewModel.setWorkbenchBackend(.hayulaAgent)
                    onOpenWorkbench()
                }
            }
            if let req = viewModel.hayulaPendingApproval {
                HayulaApprovalBanner(request: req) { viewModel.answerHayulaApproval($0) }
            }
            TextField("Task for Hayula (Arabic or English)", text: $hayulaTask, axis: .vertical)
                .lineLimit(2...5)
            Toggle("Plan first", isOn: $hayulaPlan)
            HStack {
                Button(viewModel.hayulaRunning ? "Running…" : "Run on Hayula") {
                    viewModel.runHayulaTask(hayulaTask, plan: hayulaPlan)
                }
                .disabled(hayulaTask.trimmingCharacters(in: .whitespaces).isEmpty || viewModel.hayulaRunning || viewModel.hayulaToken.isEmpty)
                if viewModel.hayulaRunning { Button("Cancel", role: .destructive) { viewModel.cancelHayulaRun() } }
            }
            if !viewModel.hayulaEvents.isEmpty {
                Text(viewModel.hayulaEvents.suffix(40).joined(separator: "\n"))
                    .font(.system(.caption, design: .monospaced)).textSelection(.enabled)
            }
            Text("iOS/iPad: run `hayula dashboard --host <MAC_LAN_IP>` on your computer (not 0.0.0.0 — Hayula checks the Host header), then paste its `#token=` URL here.")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private var logSection: some View {
        Section("Incoming requests (\(viewModel.utaLogs.count))") {
            if viewModel.utaLogs.isEmpty {
                Text("No requests yet.").foregroundStyle(.secondary)
            } else {
                ForEach(viewModel.utaLogs.prefix(15)) { log in
                    VStack(alignment: .leading) {
                        Text("\(log.timestamp)  \(log.method) \(log.path)").font(.caption.bold())
                        Text("\(log.model) • \(log.summary)").font(.caption2).foregroundStyle(.secondary)
                    }
                }
                Button("Clear") { viewModel.clearUtaLogs() }
            }
        }
    }
}
