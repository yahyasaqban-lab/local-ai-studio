import Combine
import Foundation
import SwiftUI

@MainActor
final class StudioViewModel: ObservableObject {
    @Published var sessions: [ChatSession] = []
    @Published var activeSessionId: UUID?
    @Published var installedModels: [LocalModel] = []
    @Published var engineState: AppleEngineState = .idle
    @Published var streamingBuffer: String = ""
    @Published var noticeBanner: String?

    @Published var activeDownloads: [String: DownloadProgressItem] = [:]
    @Published var hfSearchQuery: String = ""
    @Published var hfSearchResults: [HfModelRepo] = []
    @Published var isSearchingHf: Bool = false
    @Published var selectedRepo: HfModelRepo?
    @Published var selectedRepoFiles: [HfGgufFile] = []
    @Published var isLoadingRepoFiles: Bool = false
    @Published var hfToken: String = ""
    @Published var modelSortOrder: ModelSortOrder = .custom
    @Published var runnableOnly: Bool = false
    @Published var ramProfileOverrideGb: Int? = nil

    // UTA + Hayula agent network
    @Published var workbenchBackend: AppleWorkbenchBackend = .localGguf
    @Published var utaServerStatus = UtaServerStatus()
    @Published var utaLogs: [UtaRequestLogEntry] = []
    @Published var utaDaemonUrl: String = "http://127.0.0.1:8765"
    @Published var utaDaemonSnapshot = UtaDaemonSnapshot()
    @Published var isProbingUta: Bool = false
    @Published var isUtaStreaming: Bool = false
    @Published var hayulaUrl: String = "http://127.0.0.1:5050"
    @Published var hayulaToken: String = ""
    @Published var hayulaSnapshot = HayulaSnapshot()
    @Published var hayulaRunId: String?
    @Published var hayulaRunning: Bool = false
    @Published var hayulaEvents: [String] = []
    @Published var hayulaPendingApproval: HayulaApprovalRequest?
    /// Images attached in the composer, sent with the next message.
    @Published var pendingImages: [String] = []

    let deviceSpecs = AppleDeviceSpecs.current()
    let store: StudioStore
    let hfService: HuggingFaceService
    let engine: LlamaEngineService

    private let utaClient = UtaAgentClient()
    private let hayulaClient = HayulaAgentClient()
    private lazy var utaLocalServer: UtaLocalServer = UtaLocalServer(
        engine: engine,
        snapshotProvider: { [weak self] in
            let vm = self
            return await MainActor.run { () -> (installed: [LocalModel], loaded: LocalModel?, settings: RunSettings) in
                guard let vm else { return ([], nil, RunSettings()) }
                var loaded: LocalModel?
                switch vm.engineState {
                case let .ready(m, _), let .generating(m, _): loaded = m
                default: break
                }
                return (vm.installedModels, loaded, vm.activeSession?.settings ?? RunSettings())
            }
        },
        ensureLoaded: { [weak self] model in
            guard let self else { return }
            let settings = await MainActor.run { () -> RunSettings in
                self.engineState = .loading(model)
                return self.activeSession?.settings ?? RunSettings()
            }
            do {
                let info = try await self.engine.loadModel(model: model, settings: settings)
                await MainActor.run { self.engineState = .ready(model, info) }
            } catch {
                await MainActor.run { self.engineState = .error(error.localizedDescription) }
                throw error
            }
        },
        onLog: { [weak self] entry in
            Task { @MainActor in
                guard let self else { return }
                self.utaLogs = Array(([entry] + self.utaLogs).prefix(60))
            }
        }
    )

    private var generationTask: Task<Void, Never>?
    private var downloadTasks: [String: Task<Void, Never>] = [:]

    var activeSession: ChatSession? {
        sessions.first { $0.id == activeSessionId } ?? sessions.first
    }

    var curatedModels: [CuratedModel] {
        hfService.curatedModels
    }

    func compatibility(for sizeBytes: Int64) -> ModelCompatibility {
        deviceSpecs.evaluateCompatibility(
            modelBytes: sizeBytes,
            contextLength: activeSession?.settings.contextLength ?? 4096,
            ramOverrideGb: ramProfileOverrideGb
        )
    }

    var arrangedInstalledModels: [LocalModel] {
        let filtered = runnableOnly ? installedModels.filter { compatibility(for: $0.sizeBytes).isRunnable } : installedModels
        switch modelSortOrder {
        case .custom:
            return filtered.sorted {
                if $0.isPinned != $1.isPinned { return $0.isPinned && !$1.isPinned }
                return $0.sortIndex < $1.sortIndex
            }
        case .bestFit:
            return filtered.sorted {
                let a = compatibility(for: $0.sizeBytes).availability.rank
                let b = compatibility(for: $1.sizeBytes).availability.rank
                return a != b ? a < b : $0.sizeBytes > $1.sizeBytes
            }
        case .smallest:
            return filtered.sorted { $0.sizeBytes < $1.sizeBytes }
        case .largest:
            return filtered.sorted { $0.sizeBytes > $1.sizeBytes }
        case .name:
            return filtered.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
        }
    }

    var arrangedCuratedModels: [CuratedModel] {
        let filtered = runnableOnly ? curatedModels.filter { compatibility(for: $0.approxSizeBytes).isRunnable } : curatedModels
        switch modelSortOrder {
        case .custom, .bestFit:
            return filtered.sorted {
                let a = compatibility(for: $0.approxSizeBytes).availability.rank
                let b = compatibility(for: $1.approxSizeBytes).availability.rank
                return a != b ? a < b : $0.approxSizeBytes > $1.approxSizeBytes
            }
        case .smallest:
            return filtered.sorted { $0.approxSizeBytes < $1.approxSizeBytes }
        case .largest:
            return filtered.sorted { $0.approxSizeBytes > $1.approxSizeBytes }
        case .name:
            return filtered.sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
        }
    }

    var arrangedRepoFiles: [HfGgufFile] {
        let filtered = runnableOnly ? selectedRepoFiles.filter { $0.isProjector || compatibility(for: $0.sizeBytes).isRunnable } : selectedRepoFiles
        switch modelSortOrder {
        case .custom, .bestFit:
            return filtered.sorted {
                let a = compatibility(for: $0.sizeBytes).availability.rank
                let b = compatibility(for: $1.sizeBytes).availability.rank
                return a != b ? a < b : $0.sizeBytes > $1.sizeBytes
            }
        case .smallest:
            return filtered.sorted { $0.sizeBytes < $1.sizeBytes }
        case .largest:
            return filtered.sorted { $0.sizeBytes > $1.sizeBytes }
        case .name:
            return filtered.sorted { $0.fileName.localizedCaseInsensitiveCompare($1.fileName) == .orderedAscending }
        }
    }

    func togglePinModel(_ id: UUID) {
        for idx in installedModels.indices where installedModels[idx].id == id {
            installedModels[idx].isPinned.toggle()
        }
        reindexCustomOrder()
    }

    func moveModel(_ id: UUID, delta: Int) {
        var ordered = installedModels.sorted {
            if $0.isPinned != $1.isPinned { return $0.isPinned && !$1.isPinned }
            return $0.sortIndex < $1.sortIndex
        }
        guard let idx = ordered.firstIndex(where: { $0.id == id }) else { return }
        let target = max(0, min(ordered.count - 1, idx + delta))
        guard target != idx else { return }
        let item = ordered.remove(at: idx)
        ordered.insert(item, at: target)
        installedModels = ordered.enumerated().map { i, m in
            var copy = m
            copy.sortIndex = i
            return copy
        }
        modelSortOrder = .custom
        store.saveModels(installedModels)
    }

    func renameModel(_ id: UUID, to newName: String) {
        let clean = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        for idx in installedModels.indices where installedModels[idx].id == id {
            installedModels[idx].name = clean
        }
        store.saveModels(installedModels)
        showNotice("Renamed model to \(clean)")
    }

    private func reindexCustomOrder() {
        installedModels.sort {
            if $0.isPinned != $1.isPinned { return $0.isPinned && !$1.isPinned }
            return $0.sortIndex < $1.sortIndex
        }
        for idx in installedModels.indices {
            installedModels[idx].sortIndex = idx
        }
        modelSortOrder = .custom
        store.saveModels(installedModels)
    }

    init() {
        let store = StudioStore()
        self.store = store
        self.hfService = HuggingFaceService(store: store)
        self.engine = LlamaEngineService()
        self.installedModels = store.loadModels()
        self.sessions = store.loadSessions()
        self.activeSessionId = self.sessions.first?.id
        self.hfToken = store.loadHfToken()

        let agent = AgentSettings.load()
        self.utaDaemonUrl = agent.utaDaemonUrl
        self.hayulaUrl = agent.hayulaUrl
        self.hayulaToken = store.secrets.get(.hayula)
        var status = UtaServerStatus()
        status.port = agent.providerPort
        status.allowLan = agent.providerAllowLan
        status.bearerToken = store.secrets.get(.providerBearer)
        self.utaServerStatus = status
        observeAgentSettings()
    }

    private var persistCancellables = Set<AnyCancellable>()

    /// Saves connection settings (UserDefaults) and agent tokens (Keychain) shortly after
    /// any of them changes, including edits made through direct text-field bindings.
    private func observeAgentSettings() {
        Publishers.CombineLatest4($utaDaemonUrl, $hayulaUrl, $hayulaToken, $utaServerStatus)
            .dropFirst()
            .debounce(for: .milliseconds(400), scheduler: RunLoop.main)
            .sink { [weak self] uta, hayula, hayulaToken, status in
                guard let self else { return }
                AgentSettings(
                    utaDaemonUrl: uta,
                    hayulaUrl: hayula,
                    providerPort: status.port,
                    providerAllowLan: status.allowLan
                ).save()
                self.store.secrets.set(.hayula, hayulaToken)
                self.store.secrets.set(.providerBearer, status.bearerToken)
            }
            .store(in: &persistCancellables)
    }

    func showNotice(_ text: String) {
        noticeBanner = text
        Task {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            if noticeBanner == text {
                noticeBanner = nil
            }
        }
    }

    func createNewSession() {
        stopGeneration()
        engine.clearKvCache()
        let baseSettings = activeSession?.settings ?? RunSettings()
        let fresh = ChatSession(title: "New Prompt", settings: baseSettings)
        sessions.insert(fresh, at: 0)
        activeSessionId = fresh.id
        streamingBuffer = ""
        store.saveSessions(sessions)
    }

    func selectSession(_ id: UUID) {
        guard id != activeSessionId else { return }
        stopGeneration()
        engine.clearKvCache()
        activeSessionId = id
        streamingBuffer = ""
    }

    func deleteSession(_ id: UUID) {
        if sessions.count <= 1 {
            clearActiveSession()
            return
        }
        sessions.removeAll { $0.id == id }
        if activeSessionId == id {
            engine.clearKvCache()
            activeSessionId = sessions.first?.id
        }
        store.saveSessions(sessions)
    }

    func clearActiveSession() {
        stopGeneration()
        engine.clearKvCache()
        mutateActiveSession { s in
            s.title = "New Prompt"
            s.messages = []
            s.updatedAt = Date()
        }
    }

    func updateSystemInstruction(_ text: String) {
        mutateActiveSession { s in
            s.systemInstruction = text
            s.updatedAt = Date()
        }
    }

    func updateRunSettings(_ updated: RunSettings) {
        let previous = activeSession?.settings
        mutateActiveSession { s in
            s.settings = updated
            s.updatedAt = Date()
        }
        if case let .ready(model, _) = engineState, let prev = previous {
            if prev.contextLength != updated.contextLength ||
                prev.threads != updated.threads ||
                prev.gpuLayers != updated.gpuLayers {
                loadModel(model)
            }
        }
    }

    func resetRunSettings() {
        updateRunSettings(RunSettings())
    }

    // MARK: - Image attachments (vision models)

    func attachImages(_ urls: [URL]) {
        for url in urls {
            do { pendingImages.append(try store.saveAttachment(from: url)) } catch { showNotice(error.localizedDescription) }
        }
        pendingImages = Array(pendingImages.prefix(8))
    }

    func attachImageData(_ data: Data, ext: String) {
        do { pendingImages.append(try store.saveAttachment(data: data, ext: ext)) } catch { showNotice(error.localizedDescription) }
        pendingImages = Array(pendingImages.prefix(8))
    }

    func removePendingImage(_ path: String) {
        pendingImages.removeAll { $0 == path }
    }

    var loadedModelSupportsVision: Bool {
        switch engineState {
        case .ready(_, let info), .generating(_, let info): return info.supportsVision
        default: return false
        }
    }

    func importProjector(for model: LocalModel, from url: URL) {
        do {
            installedModels = try store.importProjector(for: model.id, from: url)
            showNotice("Vision projector attached to \(model.name). Reload the model to use images.")
        } catch {
            showNotice(error.localizedDescription)
        }
    }

    func removeProjector(from model: LocalModel) {
        installedModels = store.setModelProjector(model.id, path: nil)
        showNotice("Removed vision projector from \(model.name)")
    }

    func sendUserMessage(_ raw: String) {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let images = pendingImages
        guard !text.isEmpty || !images.isEmpty else { return }
        if workbenchBackend == .localGguf {
            guard case .ready = engineState else {
                showNotice("Load a local GGUF model first in Models.")
                return
            }
        }
        if !images.isEmpty {
            guard workbenchBackend == .localGguf else {
                showNotice("Images can only be sent to a local vision model. Switch the backend to Local.")
                return
            }
            guard loadedModelSupportsVision else {
                showNotice("The loaded model can't see images. Attach its mmproj vision projector in Models, then reload it.")
                return
            }
        }
        pendingImages = []
        let content = text.isEmpty ? "Describe this image." : text
        mutateActiveSession { s in
            if s.messages.isEmpty {
                s.title = String(content.replacingOccurrences(of: "\n", with: " ").prefix(42))
            }
            s.messages.append(ChatMessage(role: .user, content: content, images: images.isEmpty ? nil : images))
            s.updatedAt = Date()
        }
        runAssistantTurn()
    }

    func regenerateLastResponse() {
        if workbenchBackend == .localGguf {
            guard case .ready = engineState else { return }
        }
        stopGeneration()
        mutateActiveSession { s in
            if s.messages.last?.role == .assistant {
                s.messages.removeLast()
            }
        }
        runAssistantTurn()
    }

    func stopGeneration() {
        generationTask?.cancel()
        engine.cancelGeneration()
        if workbenchBackend == .hayulaAgent && isUtaStreaming { cancelHayulaRun() }
        if isUtaStreaming { isUtaStreaming = false }
        hayulaPendingApproval = nil
    }

    private func runAssistantTurn() {
        switch workbenchBackend {
        case .utaAgent:
            runUtaAgentTurn()
            return
        case .hayulaAgent:
            runHayulaAgentTurn()
            return
        case .localGguf:
            break
        }
        guard let session = activeSession,
              case let .ready(model, info) = engineState else { return }

        generationTask?.cancel()
        streamingBuffer = ""
        engineState = .generating(model, info)

        generationTask = Task {
            var accumulated = ""
            var finalMetrics: GenerationMetrics?
            var errorMsg: String?

            let stream = engine.generateChat(
                systemInstruction: session.systemInstruction,
                messages: session.messages,
                settings: session.settings
            )

            for await event in stream {
                switch event {
                case let .token(piece):
                    accumulated += piece
                    streamingBuffer = accumulated
                case let .completed(metrics):
                    finalMetrics = metrics
                case let .failed(msg):
                    errorMsg = msg
                }
            }

            let trimmed = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                mutateActiveSession { s in
                    s.messages.append(ChatMessage(role: .assistant, content: trimmed, metrics: finalMetrics))
                    s.updatedAt = Date()
                }
            }

            streamingBuffer = ""
            engineState = .ready(model, info)
            if let errorMsg {
                showNotice(errorMsg)
            }
        }
    }

    // MARK: - UTA agent + provider server

    private func runUtaAgentTurn() {
        guard let session = activeSession else { return }
        generationTask?.cancel()
        streamingBuffer = ""
        isUtaStreaming = true
        let url = utaDaemonUrl
        generationTask = Task {
            var accumulated = ""
            var finalMetrics: GenerationMetrics?
            var errorMsg: String?
            for await event in utaClient.streamChatViaUta(utaDaemonUrl: url, messages: session.messages) {
                switch event {
                case let .token(piece):
                    accumulated += piece
                    streamingBuffer = accumulated
                case let .completed(metrics): finalMetrics = metrics
                case let .failed(msg): errorMsg = msg
                }
            }
            let trimmed = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                mutateActiveSession { s in
                    s.messages.append(ChatMessage(role: .assistant, content: trimmed, metrics: finalMetrics))
                    s.updatedAt = Date()
                }
            }
            streamingBuffer = ""
            isUtaStreaming = false
            if let errorMsg { showNotice(errorMsg) }
        }
    }

    /// Sends the latest user message to the Hayula dashboard as a task and streams the
    /// run's model responses back into the Workbench transcript.
    private func runHayulaAgentTurn() {
        guard let session = activeSession else { return }
        let prompt = session.messages.last(where: { $0.role == .user })?.content ?? ""
        guard !prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        if hayulaToken.isEmpty {
            showNotice("Paste the Hayula dashboard token in the Agents Hub first.")
            return
        }
        generationTask?.cancel()
        streamingBuffer = ""
        hayulaPendingApproval = nil
        isUtaStreaming = true
        let url = hayulaUrl, token = hayulaToken
        generationTask = Task { [weak self] in
            guard let self else { return }
            var accumulated = ""
            var finalMetrics: GenerationMetrics?
            var errorMsg: String?
            let stream = hayulaClient.streamTaskAsChat(
                rawUrl: url,
                token: token,
                prompt: prompt,
                onRunStarted: { [weak self] id in
                    let vm = self
                    Task { @MainActor in vm?.hayulaRunId = id }
                },
                onApproval: { [weak self] req in
                    let vm = self
                    Task { @MainActor in vm?.hayulaPendingApproval = req }
                }
            )
            for await event in stream {
                switch event {
                case let .token(piece):
                    accumulated += piece
                    streamingBuffer = accumulated
                case let .completed(metrics): finalMetrics = metrics
                case let .failed(msg): errorMsg = msg
                }
            }
            let trimmed = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                mutateActiveSession { s in
                    s.messages.append(ChatMessage(role: .assistant, content: trimmed, metrics: finalMetrics))
                    s.updatedAt = Date()
                }
            }
            streamingBuffer = ""
            isUtaStreaming = false
            hayulaPendingApproval = nil
            if let errorMsg { showNotice(errorMsg) }
        }
    }

    private func currentModelName() -> String {
        switch engineState {
        case let .ready(m, _), let .generating(m, _): return m.name
        default: return arrangedInstalledModels.first?.name ?? "local-gguf"
        }
    }

    func setWorkbenchBackend(_ backend: AppleWorkbenchBackend) {
        stopGeneration()
        workbenchBackend = backend
        if backend == .utaAgent { probeUtaDaemon(silent: true) }
        if backend == .hayulaAgent { probeHayula() }
    }

    func startUtaLocalServer(port: Int, allowLan: Bool, bearerToken: String) {
        let cleanPort = max(1024, min(65535, port))
        do {
            try utaLocalServer.start(port: cleanPort, allowLan: allowLan, bearerToken: bearerToken)
            var status = utaServerStatus
            status.isRunning = true
            status.port = cleanPort
            status.allowLan = allowLan
            status.bearerToken = bearerToken
            status.lanIp = detectAppleLanIpv4()
            status.error = nil
            utaServerStatus = status
            showNotice("UTA provider active on \(status.preferredEndpointForUta)")
        } catch {
            utaServerStatus.isRunning = false
            utaServerStatus.error = error.localizedDescription
            showNotice("Failed to start server: \(error.localizedDescription)")
        }
    }

    func stopUtaLocalServer() {
        utaLocalServer.stop()
        utaServerStatus.isRunning = false
        utaServerStatus.error = nil
        showNotice("Stopped UTA provider server")
    }

    func clearUtaLogs() { utaLogs = [] }

    func probeUtaDaemon(silent: Bool = false) {
        let url = utaDaemonUrl
        Task {
            isProbingUta = true
            let snap = await utaClient.probeDaemon(rawUrl: url)
            utaDaemonSnapshot = snap
            isProbingUta = false
            if !silent { showNotice(snap.statusMessage) }
        }
    }

    func linkLocalStudioToRunningUta() {
        let current = utaServerStatus
        let host = utaDaemonUrl.replacingOccurrences(of: "http://", with: "").replacingOccurrences(of: "https://", with: "")
            .split(separator: "/").first.map(String.init)?.split(separator: ":").first.map(String.init) ?? ""
        let needsLan = host != "127.0.0.1" && host != "localhost"
        if !current.isRunning || (needsLan && !current.allowLan) {
            startUtaLocalServer(port: current.port, allowLan: current.allowLan || needsLan, bearerToken: current.bearerToken)
        }
        let active = utaServerStatus
        let endpoint = needsLan ? active.lanBaseUrl : active.localBaseUrl
        let model = currentModelName()
        Task {
            isProbingUta = true
            do {
                utaDaemonSnapshot = try await utaClient.pushLocalStudioConfigToUta(
                    utaDaemonUrl: utaDaemonUrl, localStudioBaseUrl: endpoint, modelName: model, apiKey: active.bearerToken
                )
                showNotice("Linked UTA daemon to \(endpoint) (\(model))")
            } catch {
                showNotice("Failed to link UTA daemon: \(error.localizedDescription)")
            }
            isProbingUta = false
        }
    }

    func setUtaPermissionMode(_ mode: String) {
        Task {
            do {
                utaDaemonSnapshot = try await utaClient.updatePermissionMode(utaDaemonUrl: utaDaemonUrl, mode: mode)
                showNotice("Set UTA permission mode to '\(mode)'")
            } catch {
                showNotice("Failed to update UTA mode: \(error.localizedDescription)")
            }
        }
    }

    func resetUtaAgentHistory() {
        Task {
            do {
                try await utaClient.resetUtaHistory(utaDaemonUrl: utaDaemonUrl)
                showNotice("Reset UTA agent history")
            } catch {
                showNotice("Failed to reset UTA history: \(error.localizedDescription)")
            }
        }
    }

    #if os(macOS)
    func saveLocalStudioToUtaSettingsFile() {
        do {
            let file = try utaClient.writeLocalUtaSettingsFile(
                localStudioBaseUrl: utaServerStatus.localBaseUrl, modelName: currentModelName(), apiKey: utaServerStatus.bearerToken
            )
            showNotice("Saved provider to \(file.path)")
        } catch {
            showNotice("Failed to write settings: \(error.localizedDescription)")
        }
    }
    #endif

    // MARK: - Hayula Agents network

    /// Accepts a full `http://host:5050/#token=...` dashboard URL and splits the token out.
    func updateHayulaUrl(_ raw: String) {
        let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: raw, rawToken: hayulaToken)
        hayulaUrl = cleanUrl
        hayulaToken = cleanToken
    }

    func updateHayulaToken(_ raw: String) {
        hayulaToken = extractAppleHayulaUrlAndToken(rawUrl: "", rawToken: raw).1
    }

    func probeHayula() {
        let url = hayulaUrl, token = hayulaToken
        Task { hayulaSnapshot = await hayulaClient.probe(rawUrl: url, token: token) }
    }

    func linkLocalStudioToHayula() {
        let host = hayulaUrl
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")
            .split(separator: "/").first
            .flatMap { $0.split(separator: ":").first }
            .map(String.init) ?? "127.0.0.1"
        let needsLan = host != "127.0.0.1" && host != "localhost"
        if !utaServerStatus.isRunning || (needsLan && !utaServerStatus.allowLan) {
            startUtaLocalServer(port: utaServerStatus.port, allowLan: utaServerStatus.allowLan || needsLan, bearerToken: utaServerStatus.bearerToken)
        }
        let model = currentModelName()
        let base = utaServerStatus.localBaseUrl
        #if os(macOS)
        do {
            let file = try hayulaClient.writeHayulaConfig(baseUrlV1: base, model: model)
            showNotice("Hayula config written: \(file.path)")
        } catch {
            showNotice("Could not write Hayula config: \(error.localizedDescription)")
        }
        #endif
        let url = hayulaUrl, token = hayulaToken
        Task {
            if !token.isEmpty {
                do { try await hayulaClient.pushProvider(rawUrl: url, token: token, model: model) }
                catch { showNotice("Hayula dashboard not updated: \(error.localizedDescription)") }
            }
            hayulaSnapshot = await hayulaClient.probe(rawUrl: url, token: token)
        }
    }

    func runHayulaTask(_ task: String, plan: Bool) {
        let clean = task.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, !hayulaRunning else { return }
        let url = hayulaUrl, token = hayulaToken
        hayulaRunning = true
        hayulaPendingApproval = nil
        hayulaEvents = ["▶ \(clean)"]
        Task { [weak self] in
            guard let self else { return }
            do {
                let runId = try await hayulaClient.startRun(rawUrl: url, token: token, task: clean, plan: plan)
                hayulaRunId = runId
                try await hayulaClient.followRun(rawUrl: url, token: token, runId: runId) { [weak self] type, line, approval in
                    let vm = self
                    Task { @MainActor in
                        guard let vm else { return }
                        vm.hayulaEvents = Array((vm.hayulaEvents + [line]).suffix(300))
                        switch type {
                        case "approval_request": vm.hayulaPendingApproval = approval
                        case "approval_decision", "run_end": vm.hayulaPendingApproval = nil
                        default: break
                        }
                    }
                }
            } catch {
                showNotice("Hayula run failed: \(error.localizedDescription)")
            }
            hayulaRunning = false
            hayulaPendingApproval = nil
        }
    }

    func answerHayulaApproval(_ approve: Bool) {
        guard let runId = hayulaRunId, let req = hayulaPendingApproval else { return }
        hayulaPendingApproval = nil
        let url = hayulaUrl, token = hayulaToken
        Task {
            do {
                try await hayulaClient.answerApproval(rawUrl: url, token: token, runId: runId, requestId: req.requestId, approve: approve)
                showNotice(approve ? "Approved Hayula tool call" : "Declined Hayula tool call")
            } catch {
                showNotice("Failed to send approval: \(error.localizedDescription)")
            }
        }
    }

    func cancelHayulaRun() {
        hayulaPendingApproval = nil
        guard let id = hayulaRunId else { return }
        let url = hayulaUrl, token = hayulaToken
        Task { await hayulaClient.cancelRun(rawUrl: url, token: token, runId: id) }
    }

    func loadModel(_ model: LocalModel) {
        stopGeneration()
        let settings = activeSession?.settings ?? RunSettings()
        engineState = .loading(model)
        Task {
            do {
                let info = try await engine.loadModel(model: model, settings: settings)
                engineState = .ready(model, info)
                showNotice("Loaded \(model.name)")
            } catch {
                engineState = .error(error.localizedDescription)
                showNotice(error.localizedDescription)
            }
        }
    }

    func unloadModel() {
        stopGeneration()
        Task {
            await engine.unloadModel()
            engineState = .idle
            showNotice("Unloaded model")
        }
    }

    func deleteModel(_ model: LocalModel) {
        Task {
            if case let .ready(active, _) = engineState, active.id == model.id {
                await engine.unloadModel()
                engineState = .idle
            }
            installedModels = store.deleteModel(model)
            showNotice("Deleted \(model.name)")
        }
    }

    func importLocalFile(_ url: URL) {
        do {
            let model = try store.importLocalGguf(from: url)
            installedModels = store.loadModels()
            showNotice("Imported \(model.name)")
        } catch {
            showNotice(error.localizedDescription)
        }
    }

    func searchHuggingFace() {
        let q = hfSearchQuery
        isSearchingHf = true
        selectedRepo = nil
        selectedRepoFiles = []
        Task {
            defer { isSearchingHf = false }
            do {
                hfSearchResults = try await hfService.searchRepos(query: q, hfToken: hfToken)
            } catch {
                showNotice(error.localizedDescription)
            }
        }
    }

    func inspectRepo(_ repo: HfModelRepo) {
        selectedRepo = repo
        selectedRepoFiles = []
        isLoadingRepoFiles = true
        Task {
            defer { isLoadingRepoFiles = false }
            do {
                selectedRepoFiles = try await hfService.listGgufFiles(repoId: repo.repoId, hfToken: hfToken)
            } catch {
                showNotice(error.localizedDescription)
            }
        }
    }

    func downloadCurated(_ item: CuratedModel) {
        startDownload(repoId: item.repoId, fileName: item.fileName, url: item.downloadUrl, displayName: item.displayName, expected: item.approxSizeBytes)
    }

    func downloadHfFile(_ file: HfGgufFile) {
        let stem = (file.fileName as NSString).deletingPathExtension
        startDownload(repoId: file.repoId, fileName: file.fileName, url: file.downloadUrl, displayName: stem, expected: file.sizeBytes)
    }

    func cancelDownload(_ id: String) {
        downloadTasks[id]?.cancel()
        downloadTasks.removeValue(forKey: id)
        activeDownloads.removeValue(forKey: id)
        showNotice("Download paused (partial file kept for resume)")
    }

    func saveHfToken(_ token: String) {
        store.saveHfToken(token)
        hfToken = token.trimmingCharacters(in: .whitespacesAndNewlines)
        showNotice(hfToken.isEmpty ? "HF token cleared" : "HF token saved")
    }

    private func startDownload(repoId: String, fileName: String, url: URL, displayName: String, expected: Int64) {
        let id = "\(repoId)/\(fileName)"
        guard downloadTasks[id] == nil else { return }

        activeDownloads[id] = DownloadProgressItem(id: id, displayName: displayName, bytesDownloaded: 0, totalBytes: expected)

        let token = hfToken
        downloadTasks[id] = Task { [weak self] in
            guard let self else { return }
            defer {
                downloadTasks.removeValue(forKey: id)
                activeDownloads.removeValue(forKey: id)
            }
            do {
                let model = try await hfService.downloadModel(
                    repoId: repoId,
                    fileName: fileName,
                    downloadUrl: url,
                    displayName: displayName,
                    hfToken: token
                ) { [weak self] dl, total in
                    let vm = self
                    Task { @MainActor in
                        vm?.activeDownloads[id] = DownloadProgressItem(
                            id: id,
                            displayName: displayName,
                            bytesDownloaded: dl,
                            totalBytes: total
                        )
                    }
                }
                if isProjectorFileName(fileName) {
                    let linked = store.linkDownloadedProjector(model)
                    installedModels = store.loadModels()
                    showNotice(linked > 0
                        ? "Vision projector linked to \(linked) model(s) from \(repoId). Reload the model to use images."
                        : "Downloaded vision projector. Download a model from \(repoId), or attach it from the model's menu.")
                } else {
                    installedModels = store.loadModels()
                    showNotice("Downloaded \(model.name)")
                }
            } catch is CancellationError {
            } catch {
                showNotice(error.localizedDescription)
            }
        }
    }

    private func mutateActiveSession(_ mutate: (inout ChatSession) -> Void) {
        guard let activeId = activeSession?.id,
              let idx = sessions.firstIndex(where: { $0.id == activeId }) else { return }
        mutate(&sessions[idx])
        sessions.sort { $0.updatedAt > $1.updatedAt }
        store.saveSessions(sessions)
    }
}
