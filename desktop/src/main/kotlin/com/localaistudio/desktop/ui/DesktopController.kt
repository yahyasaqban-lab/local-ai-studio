package com.localaistudio.desktop.ui

import com.localaistudio.desktop.data.ChatMessage
import com.localaistudio.desktop.data.ChatRole
import com.localaistudio.desktop.data.ChatSession
import com.localaistudio.desktop.data.CuratedModel
import com.localaistudio.desktop.data.DesktopRepository
import com.localaistudio.desktop.data.DownloadTaskState
import com.localaistudio.agents.GenerationMetrics
import com.localaistudio.desktop.data.HfGgufFile
import com.localaistudio.desktop.data.HfModelRepo
import com.localaistudio.desktop.data.HostSpecs
import com.localaistudio.desktop.data.HuggingFaceClient
import com.localaistudio.desktop.data.LocalModel
import com.localaistudio.desktop.data.ModelCompatibility
import com.localaistudio.desktop.data.ModelSortOrder
import com.localaistudio.desktop.data.RunSettings
import com.localaistudio.desktop.data.isProjectorFileName
import com.localaistudio.desktop.data.queryHostSpecs
import com.localaistudio.desktop.engine.EngineState
import com.localaistudio.agents.GenerationEvent
import com.localaistudio.desktop.engine.LlamaEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

import com.localaistudio.desktop.data.AgentSettings
import com.localaistudio.desktop.data.SecretKeys
import com.localaistudio.agents.HayulaAgentClient
import com.localaistudio.agents.HayulaApprovalRequest
import com.localaistudio.agents.HayulaSnapshot
import com.localaistudio.agents.extractHayulaUrlAndToken
import com.localaistudio.agents.parseHayulaApproval
import com.localaistudio.desktop.uta.UtaAgentClient
import com.localaistudio.desktop.uta.UtaDaemonSnapshot
import com.localaistudio.desktop.uta.UtaLocalServer
import com.localaistudio.desktop.uta.UtaRequestLogEntry
import com.localaistudio.desktop.uta.UtaServerStatus

enum class DesktopSection { WORKBENCH, MODELS, UTA }

enum class WorkbenchBackend(val label: String) {
    LOCAL_GGUF("Local GGUF"),
    UTA_AGENT("UTA Agent (:8765)"),
    HAYULA_AGENT("Hayula Agent (:5050)")
}

data class DesktopUiState(
    val section: DesktopSection = DesktopSection.WORKBENCH,
    val workbenchBackend: WorkbenchBackend = WorkbenchBackend.LOCAL_GGUF,
    val isUtaStreaming: Boolean = false,
    val hostSpecs: HostSpecs,
    val sessions: List<ChatSession> = emptyList(),
    val activeSessionId: String = "",
    val installedModels: List<LocalModel> = emptyList(),
    val curatedModels: List<CuratedModel> = emptyList(),
    val activeDownloads: Map<String, DownloadTaskState> = emptyMap(),
    val hfSearchQuery: String = "",
    val hfSearchResults: List<HfModelRepo> = emptyList(),
    val isSearchingHf: Boolean = false,
    val selectedRepo: HfModelRepo? = null,
    val selectedRepoFiles: List<HfGgufFile> = emptyList(),
    val isLoadingRepoFiles: Boolean = false,
    val hfToken: String = "",
    val streamingBuffer: String = "",
    val modelSortOrder: ModelSortOrder = ModelSortOrder.CUSTOM,
    val runnableOnly: Boolean = false,
    val ramProfileOverrideGb: Int? = null,
    val utaServerStatus: UtaServerStatus = UtaServerStatus(),
    val utaLogs: List<UtaRequestLogEntry> = emptyList(),
    val utaDaemonUrl: String = "http://127.0.0.1:8765",
    val utaDaemonSnapshot: UtaDaemonSnapshot = UtaDaemonSnapshot(),
    val isProbingUta: Boolean = false,
    val hayulaUrl: String = "http://127.0.0.1:5050",
    val hayulaToken: String = "",
    val hayulaSnapshot: HayulaSnapshot = HayulaSnapshot(false, "http://127.0.0.1:5050", "Not checked"),
    val hayulaRunId: String? = null,
    val hayulaRunning: Boolean = false,
    val hayulaEvents: List<String> = emptyList(),
    val hayulaPendingApproval: HayulaApprovalRequest? = null,
    /** Images attached in the composer, waiting to be sent with the next message. */
    val pendingImages: List<String> = emptyList(),
) {
    val activeSession: ChatSession?
        get() = sessions.firstOrNull { it.id == activeSessionId } ?: sessions.firstOrNull()

    val activeContextLength: Int
        get() = activeSession?.settings?.contextLength ?: 4096

    fun compatibilityFor(sizeBytes: Long, alreadyInstalled: Boolean): ModelCompatibility =
        hostSpecs.evaluateCompatibility(
            modelBytes = sizeBytes,
            contextLength = activeContextLength,
            alreadyInstalled = alreadyInstalled,
            ramOverrideGb = ramProfileOverrideGb
        )

    val arrangedInstalledModels: List<LocalModel>
        get() {
            val filtered = if (runnableOnly) {
                installedModels.filter { compatibilityFor(it.sizeBytes, alreadyInstalled = true).isRunnable }
            } else {
                installedModels
            }
            return when (modelSortOrder) {
                ModelSortOrder.CUSTOM -> filtered.sortedWith(
                    compareByDescending<LocalModel> { it.isPinned }.thenBy { it.sortIndex }
                )
                ModelSortOrder.BEST_FIT -> filtered.sortedWith(
                    compareBy<LocalModel> { compatibilityFor(it.sizeBytes, true).availability.rank }
                        .thenByDescending { it.sizeBytes }
                )
                ModelSortOrder.SMALLEST -> filtered.sortedBy { it.sizeBytes }
                ModelSortOrder.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
                ModelSortOrder.NAME -> filtered.sortedBy { it.name.lowercase() }
            }
        }

    val arrangedCuratedModels: List<CuratedModel>
        get() {
            val filtered = if (runnableOnly) {
                curatedModels.filter { compatibilityFor(it.approxSizeBytes, alreadyInstalled = false).isRunnable }
            } else {
                curatedModels
            }
            return when (modelSortOrder) {
                ModelSortOrder.CUSTOM, ModelSortOrder.BEST_FIT -> filtered.sortedWith(
                    compareBy<CuratedModel> { compatibilityFor(it.approxSizeBytes, false).availability.rank }
                        .thenByDescending { it.approxSizeBytes }
                )
                ModelSortOrder.SMALLEST -> filtered.sortedBy { it.approxSizeBytes }
                ModelSortOrder.LARGEST -> filtered.sortedByDescending { it.approxSizeBytes }
                ModelSortOrder.NAME -> filtered.sortedBy { it.displayName.lowercase() }
            }
        }

    val arrangedRepoFiles: List<HfGgufFile>
        get() {
            val filtered = if (runnableOnly) {
                selectedRepoFiles.filter { it.isProjector || compatibilityFor(it.sizeBytes, alreadyInstalled = false).isRunnable }
            } else {
                selectedRepoFiles
            }
            return when (modelSortOrder) {
                ModelSortOrder.CUSTOM, ModelSortOrder.BEST_FIT -> filtered.sortedWith(
                    compareBy<HfGgufFile> { compatibilityFor(it.sizeBytes, false).availability.rank }
                        .thenByDescending { it.sizeBytes }
                )
                ModelSortOrder.SMALLEST -> filtered.sortedBy { it.sizeBytes }
                ModelSortOrder.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
                ModelSortOrder.NAME -> filtered.sortedBy { it.fileName.lowercase() }
            }
        }
}

class DesktopController(
    private val repository: DesktopRepository,
    private val hfClient: HuggingFaceClient,
    private val engine: LlamaEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val engineState: StateFlow<EngineState> = engine.state

    private val _uiState = MutableStateFlow(
        DesktopUiState(
            hostSpecs = queryHostSpecs(repository.modelsDir),
            curatedModels = hfClient.curatedModels
        )
    )
    val uiState: StateFlow<DesktopUiState> = _uiState.asStateFlow()

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    private var generationJob: Job? = null
    private val downloadJobs = mutableMapOf<String, Job>()

    private val utaClient = UtaAgentClient()
    private val utaLocalServer = UtaLocalServer(
        engine = engine,
        modelsProvider = { _uiState.value.arrangedInstalledModels },
        settingsProvider = { _uiState.value.activeSession?.settings ?: RunSettings() },
        onLog = { entry ->
            _uiState.update { state ->
                state.copy(utaLogs = (listOf(entry) + state.utaLogs).take(60))
            }
        }
    )

    init {
        scope.launch {
            val models = repository.loadModels()
            val sessions = repository.loadSessions()
            val token = repository.loadHuggingFaceToken()
            val agent = repository.loadAgentSettings()
            val hayulaToken = repository.loadSecret(SecretKeys.HAYULA)
            val providerBearer = repository.loadSecret(SecretKeys.PROVIDER_BEARER)
            _uiState.update {
                it.copy(
                    hostSpecs = queryHostSpecs(repository.modelsDir),
                    installedModels = models,
                    sessions = sessions,
                    activeSessionId = sessions.first().id,
                    hfToken = token,
                    utaDaemonUrl = agent.utaDaemonUrl,
                    hayulaUrl = agent.hayulaUrl,
                    hayulaToken = hayulaToken,
                    utaServerStatus = it.utaServerStatus.copy(
                        port = agent.providerPort,
                        allowLan = agent.providerAllowLan,
                        bearerToken = providerBearer
                    )
                )
            }
            agentSettingsLoaded = true
            if (!repository.secretsPersistent) {
                showNotice("No system keyring found: tokens are kept for this session only.")
            }
            probeUtaDaemon(silent = true)
            probeHayula()
        }
    }

    fun selectSection(section: DesktopSection) {
        _uiState.update { it.copy(section = section, hostSpecs = queryHostSpecs(repository.modelsDir)) }
        if (section == DesktopSection.UTA) {
            probeUtaDaemon(silent = true)
            probeHayula()
        }
    }

    fun setWorkbenchBackend(backend: WorkbenchBackend) {
        _uiState.update { it.copy(workbenchBackend = backend) }
        when (backend) {
            WorkbenchBackend.UTA_AGENT -> probeUtaDaemon(silent = true)
            WorkbenchBackend.HAYULA_AGENT -> probeHayula()
            WorkbenchBackend.LOCAL_GGUF -> Unit
        }
    }

    fun showNotice(message: String) {
        _notices.tryEmit(message)
    }

    // --- Persisted agent connection settings & secrets ---

    private var agentSettingsLoaded = false
    private var persistAgentJob: kotlinx.coroutines.Job? = null

    /** Saves connection settings and agent tokens shortly after the last change. */
    private fun persistAgentSettings() {
        if (!agentSettingsLoaded) return
        persistAgentJob?.cancel()
        persistAgentJob = scope.launch {
            kotlinx.coroutines.delay(400)
            val s = _uiState.value
            repository.saveAgentSettings(
                AgentSettings(
                    utaDaemonUrl = s.utaDaemonUrl,
                    hayulaUrl = s.hayulaUrl,
                    providerPort = s.utaServerStatus.port,
                    providerAllowLan = s.utaServerStatus.allowLan
                )
            )
            repository.saveSecret(SecretKeys.HAYULA, s.hayulaToken)
            repository.saveSecret(SecretKeys.PROVIDER_BEARER, s.utaServerStatus.bearerToken)
        }
    }

    // --- UTA v7.1 Integration ---

    fun startUtaLocalServer(port: Int, allowLan: Boolean, bearerToken: String) {
        val cleanPort = port.coerceIn(1024, 65535)
        val res = utaLocalServer.start(scope, cleanPort, allowLan, bearerToken)
        res.onSuccess {
            _uiState.update {
                it.copy(
                    utaServerStatus = UtaServerStatus(
                        isRunning = true,
                        port = cleanPort,
                        allowLan = allowLan,
                        bearerToken = bearerToken.trim()
                    )
                )
            }
            persistAgentSettings()
            showNotice("UTA Local Provider running on http://localhost:$cleanPort/v1")
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    utaServerStatus = it.utaServerStatus.copy(
                        isRunning = false,
                        error = err.message ?: "Failed to bind port $cleanPort"
                    )
                )
            }
            showNotice("Could not start server on port $cleanPort: ${err.message}")
        }
    }

    fun stopUtaLocalServer() {
        utaLocalServer.stop()
        _uiState.update {
            it.copy(utaServerStatus = it.utaServerStatus.copy(isRunning = false, error = null))
        }
        showNotice("Stopped UTA Local Provider server")
    }

    fun clearUtaLogs() {
        _uiState.update { it.copy(utaLogs = emptyList()) }
    }

    fun updateUtaDaemonUrl(url: String) {
        _uiState.update { it.copy(utaDaemonUrl = url) }
        persistAgentSettings()
    }

    fun probeUtaDaemon(silent: Boolean = false) {
        val url = _uiState.value.utaDaemonUrl
        scope.launch {
            _uiState.update { it.copy(isProbingUta = true) }
            val snap = utaClient.probeDaemon(url)
            _uiState.update { it.copy(utaDaemonSnapshot = snap, isProbingUta = false) }
            if (!silent) {
                showNotice(snap.statusMessage)
            }
        }
    }

    fun linkLocalStudioToRunningUta() {
        val status = _uiState.value.utaServerStatus
        if (!status.isRunning) {
            startUtaLocalServer(status.port, status.allowLan, status.bearerToken)
        }
        val activeStatus = _uiState.value.utaServerStatus
        val modelName = (engine.state.value as? EngineState.Ready)?.model?.name
            ?: _uiState.value.arrangedInstalledModels.firstOrNull()?.name
            ?: "local-gguf"
        scope.launch {
            _uiState.update { it.copy(isProbingUta = true) }
            val res = utaClient.pushLocalStudioConfigToUta(
                utaDaemonUrl = _uiState.value.utaDaemonUrl,
                localStudioBaseUrl = activeStatus.localBaseUrl,
                modelName = modelName,
                apiKey = activeStatus.bearerToken
            )
            _uiState.update { it.copy(isProbingUta = false) }
            res.onSuccess { snap ->
                _uiState.update { it.copy(utaDaemonSnapshot = snap) }
                showNotice("Linked running Uta daemon to Local AI Studio ($modelName)")
            }.onFailure { err ->
                showNotice("Failed to configure Uta daemon: ${err.message}")
            }
        }
    }

    fun saveLocalStudioToUtaSettingsFile() {
        val status = _uiState.value.utaServerStatus
        val modelName = (engine.state.value as? EngineState.Ready)?.model?.name
            ?: _uiState.value.arrangedInstalledModels.firstOrNull()?.name
            ?: "local-gguf"
        scope.launch {
            val res = utaClient.writeLocalUtaSettingsFile(
                localStudioBaseUrl = status.localBaseUrl,
                modelName = modelName,
                apiKey = status.bearerToken
            )
            res.onSuccess { file ->
                showNotice("Saved Local AI Studio provider to ${file.absolutePath}")
            }.onFailure { err ->
                showNotice("Failed to write ~/.uta/settings.json: ${err.message}")
            }
        }
    }

    // ── Hayula Agents network ───────────────────────────────────────────────

    private val hayulaClient = HayulaAgentClient()
    private var hayulaJob: Job? = null

    private fun currentModelName(): String =
        (engine.state.value as? EngineState.Ready)?.model?.name
            ?: _uiState.value.arrangedInstalledModels.firstOrNull()?.name
            ?: "local-gguf"

    fun updateHayulaUrl(url: String) {
        val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(url, _uiState.value.hayulaToken)
        _uiState.update { it.copy(hayulaUrl = cleanUrl, hayulaToken = cleanToken) }
        persistAgentSettings()
    }

    fun updateHayulaToken(token: String) {
        val (_, cleanToken) = extractHayulaUrlAndToken("", token)
        _uiState.update { it.copy(hayulaToken = cleanToken) }
        persistAgentSettings()
    }

    fun probeHayula() {
        scope.launch {
            val s = _uiState.value
            val snap = hayulaClient.probe(s.hayulaUrl, s.hayulaToken)
            _uiState.update { it.copy(hayulaSnapshot = snap) }
        }
    }

    /** Starts the provider server if needed, then writes Hayula's config.yaml and updates a running dashboard. */
    fun linkLocalStudioToHayula() {
        val status = _uiState.value.utaServerStatus
        if (!status.isRunning) startUtaLocalServer(status.port, status.allowLan, status.bearerToken)
        val active = _uiState.value.utaServerStatus
        val model = currentModelName()
        scope.launch {
            hayulaClient.writeHayulaConfig(active.localBaseUrl, model)
                .onSuccess { showNotice("Hayula config written: $it") }
                .onFailure { showNotice("Could not write Hayula config: ${it.message}") }
            val s = _uiState.value
            if (s.hayulaToken.isNotBlank()) {
                hayulaClient.pushProvider(s.hayulaUrl, s.hayulaToken, model)
                    .onFailure { showNotice("Hayula dashboard not updated: ${it.message}") }
            }
            probeHayula()
        }
    }

    fun runHayulaTask(task: String, plan: Boolean) {
        if (task.isBlank() || _uiState.value.hayulaRunning) return
        hayulaJob = scope.launch {
            val s = _uiState.value
            _uiState.update { it.copy(hayulaRunning = true, hayulaPendingApproval = null, hayulaEvents = listOf("▶ $task")) }
            val started = hayulaClient.startRun(s.hayulaUrl, s.hayulaToken, task.trim(), plan)
            val runId = started.getOrNull()
            if (runId == null) {
                showNotice("Hayula run failed: ${started.exceptionOrNull()?.message}")
                _uiState.update { it.copy(hayulaRunning = false) }
                return@launch
            }
            _uiState.update { it.copy(hayulaRunId = runId) }
            hayulaClient.followRun(s.hayulaUrl, s.hayulaToken, runId) { type, summary, obj ->
                val approval = if (type == "approval_request") {
                    parseHayulaApproval(obj)
                } else null
                _uiState.update { st ->
                    st.copy(
                        hayulaEvents = (st.hayulaEvents + summary).takeLast(300),
                        hayulaPendingApproval = when (type) {
                            "approval_request" -> approval
                            "approval_decision", "run_end" -> null
                            else -> st.hayulaPendingApproval
                        }
                    )
                }
            }.onFailure { showNotice("Hayula stream ended: ${it.message}") }
            _uiState.update { it.copy(hayulaRunning = false, hayulaPendingApproval = null) }
        }
    }

    fun answerHayulaApproval(approve: Boolean) {
        val s = _uiState.value
        val runId = s.hayulaRunId ?: return
        val req = s.hayulaPendingApproval ?: return
        _uiState.update { it.copy(hayulaPendingApproval = null) }
        scope.launch {
            hayulaClient.answerApproval(s.hayulaUrl, s.hayulaToken, runId, req.requestId, approve)
                .onSuccess { showNotice(if (approve) "Approved Hayula tool call" else "Declined Hayula tool call") }
                .onFailure { showNotice("Failed to send approval: ${it.message}") }
        }
    }

    fun cancelHayulaRun() {
        val s = _uiState.value
        val id = s.hayulaRunId ?: return
        _uiState.update { it.copy(hayulaPendingApproval = null) }
        scope.launch { hayulaClient.cancelRun(s.hayulaUrl, s.hayulaToken, id) }
    }

    fun setUtaPermissionMode(mode: String) {
        scope.launch {
            utaClient.updateUtaPermissionMode(_uiState.value.utaDaemonUrl, mode)
                .onSuccess { snap ->
                    _uiState.update { it.copy(utaDaemonSnapshot = snap) }
                    showNotice("Set Uta permission mode to '$mode'")
                }
                .onFailure { showNotice("Could not update Uta mode: ${it.message}") }
        }
    }

    fun resetUtaAgentHistory() {
        scope.launch {
            utaClient.resetUtaHistory(_uiState.value.utaDaemonUrl)
                .onSuccess { showNotice("Reset Uta agent conversation history") }
                .onFailure { showNotice("Could not reset Uta history: ${it.message}") }
        }
    }

    fun createNewSession() {
        stopGeneration()
        scope.launch { engine.clearKvCache() }
        val settings = _uiState.value.activeSession?.settings ?: RunSettings()
        val fresh = ChatSession(title = "New Prompt", settings = settings)
        val updated = listOf(fresh) + _uiState.value.sessions
        _uiState.update {
            it.copy(sessions = updated, activeSessionId = fresh.id, streamingBuffer = "", section = DesktopSection.WORKBENCH)
        }
        persistSessions(updated)
    }

    fun selectSession(sessionId: String) {
        if (sessionId == _uiState.value.activeSessionId) {
            selectSection(DesktopSection.WORKBENCH)
            return
        }
        stopGeneration()
        scope.launch { engine.clearKvCache() }
        _uiState.update { it.copy(activeSessionId = sessionId, streamingBuffer = "", section = DesktopSection.WORKBENCH) }
    }

    fun deleteSession(sessionId: String) {
        val current = _uiState.value.sessions
        if (current.size <= 1) {
            clearActiveSession()
            return
        }
        val remaining = current.filterNot { it.id == sessionId }
        val nextId = if (_uiState.value.activeSessionId == sessionId) {
            scope.launch { engine.clearKvCache() }
            remaining.first().id
        } else _uiState.value.activeSessionId
        _uiState.update { it.copy(sessions = remaining, activeSessionId = nextId) }
        persistSessions(remaining)
    }

    fun clearActiveSession() {
        stopGeneration()
        scope.launch { engine.clearKvCache() }
        updateActiveSession { it.copy(title = "New Prompt", messages = emptyList(), updatedAtMs = System.currentTimeMillis()) }
    }

    fun updateSystemInstruction(text: String) {
        updateActiveSession { it.copy(systemInstruction = text, updatedAtMs = System.currentTimeMillis()) }
    }

    fun updateRunSettings(settings: RunSettings) {
        val prev = _uiState.value.activeSession?.settings
        updateActiveSession { it.copy(settings = settings, updatedAtMs = System.currentTimeMillis()) }
        val st = engine.state.value
        if (st is EngineState.Ready && prev != null) {
            if (prev.contextLength != settings.contextLength ||
                prev.threads != settings.threads ||
                prev.gpuLayers != settings.gpuLayers
            ) {
                loadModel(st.model)
            }
        }
    }

    fun resetRunSettings() {
        updateRunSettings(RunSettings())
    }

    // --- Image attachments (vision models) ---

    fun attachImages(files: List<File>) {
        scope.launch {
            val saved = mutableListOf<String>()
            for (f in files) {
                runCatching { repository.saveAttachment(f) }
                    .onSuccess { saved += it.absolutePath }
                    .onFailure { showNotice(it.message ?: "Could not attach ${f.name}") }
            }
            if (saved.isNotEmpty()) _uiState.update { it.copy(pendingImages = (it.pendingImages + saved).take(8)) }
        }
    }

    fun removePendingImage(path: String) {
        _uiState.update { it.copy(pendingImages = it.pendingImages - path) }
    }

    /** True when the loaded local model has a vision projector. */
    fun loadedModelSupportsVision(): Boolean = when (val st = engine.state.value) {
        is EngineState.Ready -> st.info.supportsVision
        is EngineState.Generating -> st.info.supportsVision
        else -> false
    }

    fun setModelProjector(model: LocalModel, projector: File?) {
        scope.launch {
            runCatching { repository.setModelProjector(model.id, projector?.absolutePath) }
                .onSuccess { updated ->
                    _uiState.update { it.copy(installedModels = updated) }
                    showNotice(
                        if (projector == null) "Removed vision projector from ${model.name}"
                        else "Vision projector attached to ${model.name}. Reload the model to use images."
                    )
                }
                .onFailure { showNotice(it.message ?: "Could not attach projector") }
        }
    }

    fun sendUserMessage(rawText: String) {
        val text = rawText.trim()
        val images = _uiState.value.pendingImages
        if (text.isEmpty() && images.isEmpty()) return
        val backend = _uiState.value.workbenchBackend
        if (backend == WorkbenchBackend.LOCAL_GGUF && engine.state.value !is EngineState.Ready) {
            showNotice("Load a local GGUF model first from the Models tab, or switch to UTA Agent.")
            return
        }
        if (images.isNotEmpty() && backend != WorkbenchBackend.LOCAL_GGUF) {
            showNotice("Images can only be sent to a local vision model. Switch the backend to Local GGUF.")
            return
        }
        if (images.isNotEmpty() && !loadedModelSupportsVision()) {
            showNotice("The loaded model can't see images. Attach its mmproj vision projector in Models, then reload it.")
            return
        }
        _uiState.update { it.copy(pendingImages = emptyList()) }
        val userMsg = ChatMessage(
            role = ChatRole.USER,
            content = text.ifEmpty { "Describe this image." },
            images = images
        )
        updateActiveSession { s ->
            val newTitle = if (s.messages.isEmpty()) text.replace('\n', ' ').take(44) else s.title
            s.copy(title = newTitle, messages = s.messages + userMsg, updatedAtMs = System.currentTimeMillis())
        }
        runAssistantTurn()
    }

    fun regenerateLast() {
        val session = _uiState.value.activeSession ?: return
        val backend = _uiState.value.workbenchBackend
        if (session.messages.isEmpty()) return
        if (backend == WorkbenchBackend.LOCAL_GGUF && engine.state.value !is EngineState.Ready) return
        stopGeneration()
        updateActiveSession { s ->
            val trimmed = if (s.messages.lastOrNull()?.role == ChatRole.ASSISTANT) s.messages.dropLast(1) else s.messages
            s.copy(messages = trimmed, updatedAtMs = System.currentTimeMillis())
        }
        runAssistantTurn()
    }

    fun stopGeneration() {
        generationJob?.cancel()
        if (_uiState.value.workbenchBackend == WorkbenchBackend.HAYULA_AGENT) {
            cancelHayulaRun()
        }
        _uiState.update { it.copy(isUtaStreaming = false, hayulaPendingApproval = null) }
        engine.cancelGeneration()
    }

    private fun runAssistantTurn() {
        val session = _uiState.value.activeSession ?: return
        val backend = _uiState.value.workbenchBackend
        generationJob?.cancel()
        _uiState.update {
            it.copy(
                streamingBuffer = "",
                isUtaStreaming = backend != WorkbenchBackend.LOCAL_GGUF,
                hayulaPendingApproval = null
            )
        }

        generationJob = scope.launch {
            val sb = StringBuilder()
            var metrics: GenerationMetrics? = null
            var errorMsg: String? = null

            val eventFlow = when (backend) {
                WorkbenchBackend.UTA_AGENT -> utaClient.streamChatViaUta(_uiState.value.utaDaemonUrl, session.messages)
                WorkbenchBackend.HAYULA_AGENT -> {
                    val lastUser = session.messages.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
                    hayulaClient.streamTaskAsChat(
                        rawUrl = _uiState.value.hayulaUrl,
                        token = _uiState.value.hayulaToken,
                        prompt = lastUser,
                        onRunStarted = { id -> _uiState.update { it.copy(hayulaRunId = id) } },
                        onApproval = { req -> _uiState.update { it.copy(hayulaPendingApproval = req) } }
                    )
                }
                WorkbenchBackend.LOCAL_GGUF -> engine.generateChat(session.systemInstruction, session.messages, session.settings)
            }

            try {
                eventFlow.collect { ev ->
                    when (ev) {
                        is GenerationEvent.Token -> {
                            sb.append(ev.text)
                            _uiState.update { it.copy(streamingBuffer = sb.toString()) }
                        }
                        is GenerationEvent.Completed -> metrics = ev.metrics
                        is GenerationEvent.Failed -> errorMsg = ev.message
                    }
                }
            } finally {
                val output = sb.toString().trim()
                if (output.isNotEmpty()) {
                    val msg = ChatMessage(role = ChatRole.ASSISTANT, content = output, metrics = metrics)
                    updateActiveSession { it.copy(messages = it.messages + msg, updatedAtMs = System.currentTimeMillis()) }
                }
                _uiState.update {
                    it.copy(
                        streamingBuffer = "",
                        isUtaStreaming = false,
                        hostSpecs = queryHostSpecs(repository.modelsDir)
                    )
                }
                errorMsg?.let { showNotice(it) }
            }
        }
    }

    fun loadModel(model: LocalModel) {
        stopGeneration()
        val settings = _uiState.value.activeSession?.settings ?: RunSettings()
        scope.launch {
            val res = engine.loadModel(model, settings.contextLength, settings.threads, settings.gpuLayers)
            res.onSuccess { showNotice("Loaded ${model.name}") }
                .onFailure { showNotice(it.message ?: "Failed to load model") }
        }
    }

    fun unloadModel() {
        scope.launch {
            engine.unloadModel()
            showNotice("Unloaded model from memory")
        }
    }

    fun deleteModel(model: LocalModel) {
        scope.launch {
            if ((engine.state.value as? EngineState.Ready)?.model?.id == model.id) {
                engine.unloadModel()
            }
            val updated = repository.deleteModel(model)
            _uiState.update { it.copy(installedModels = updated, hostSpecs = queryHostSpecs(repository.modelsDir)) }
            showNotice("Removed ${model.name}")
        }
    }

    fun setModelSortOrder(order: ModelSortOrder) {
        _uiState.update { it.copy(modelSortOrder = order) }
    }

    fun toggleRunnableOnly() {
        _uiState.update { it.copy(runnableOnly = !it.runnableOnly) }
    }

    fun setRamProfileOverride(gb: Int?) {
        _uiState.update { it.copy(ramProfileOverrideGb = gb) }
    }

    fun togglePinModel(modelId: String) {
        val current = _uiState.value.installedModels
        val updated = current.map { if (it.id == modelId) it.copy(isPinned = !it.isPinned) else it }
            .sortedWith(compareByDescending<LocalModel> { it.isPinned }.thenBy { it.sortIndex })
            .mapIndexed { idx, m -> m.copy(sortIndex = idx) }
        _uiState.update { it.copy(installedModels = updated, modelSortOrder = ModelSortOrder.CUSTOM) }
        scope.launch { repository.saveModels(updated) }
    }

    fun moveModel(modelId: String, delta: Int) {
        val ordered = _uiState.value.installedModels
            .sortedWith(compareByDescending<LocalModel> { it.isPinned }.thenBy { it.sortIndex })
            .toMutableList()
        val idx = ordered.indexOfFirst { it.id == modelId }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, ordered.lastIndex)
        if (target == idx) return
        val item = ordered.removeAt(idx)
        ordered.add(target, item)
        val reindexed = ordered.mapIndexed { i, m -> m.copy(sortIndex = i) }
        _uiState.update { it.copy(installedModels = reindexed, modelSortOrder = ModelSortOrder.CUSTOM) }
        scope.launch { repository.saveModels(reindexed) }
    }

    fun renameModel(modelId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val updated = _uiState.value.installedModels.map { if (it.id == modelId) it.copy(name = clean) else it }
        _uiState.update { it.copy(installedModels = updated) }
        scope.launch { repository.saveModels(updated) }
        showNotice("Renamed model to $clean")
    }

    fun importLocalFile(file: File) {
        scope.launch {
            try {
                val model = repository.importLocalFile(file)
                val updated = repository.loadModels()
                _uiState.update { it.copy(installedModels = updated) }
                showNotice("Imported ${model.name}")
            } catch (e: Exception) {
                showNotice(e.message ?: "Failed to import GGUF file")
            }
        }
    }

    fun updateHfQuery(q: String) = _uiState.update { it.copy(hfSearchQuery = q) }

    fun searchHuggingFace() {
        val q = _uiState.value.hfSearchQuery
        scope.launch {
            _uiState.update { it.copy(isSearchingHf = true, selectedRepo = null, selectedRepoFiles = emptyList()) }
            try {
                val results = hfClient.searchGgufRepos(q, _uiState.value.hfToken)
                _uiState.update { it.copy(hfSearchResults = results) }
            } catch (e: Exception) {
                showNotice(e.message ?: "Search failed")
            } finally {
                _uiState.update { it.copy(isSearchingHf = false) }
            }
        }
    }

    fun inspectRepo(repo: HfModelRepo) {
        scope.launch {
            _uiState.update { it.copy(selectedRepo = repo, selectedRepoFiles = emptyList(), isLoadingRepoFiles = true) }
            try {
                val files = hfClient.listGgufFiles(repo.repoId, _uiState.value.hfToken)
                _uiState.update { it.copy(selectedRepoFiles = files) }
            } catch (e: Exception) {
                showNotice(e.message ?: "Failed to load repo files")
            } finally {
                _uiState.update { it.copy(isLoadingRepoFiles = false) }
            }
        }
    }

    fun clearSelectedRepo() = _uiState.update { it.copy(selectedRepo = null, selectedRepoFiles = emptyList()) }

    fun downloadCurated(curated: CuratedModel) {
        startDownload(curated.repoId, curated.fileName, curated.downloadUrl, curated.displayName, curated.approxSizeBytes)
    }

    fun downloadHfFile(file: HfGgufFile) {
        startDownload(file.repoId, file.fileName, file.downloadUrl, file.fileName.removeSuffix(".gguf"), file.sizeBytes)
    }

    fun cancelDownload(taskId: String) {
        downloadJobs.remove(taskId)?.cancel()
        _uiState.update { it.copy(activeDownloads = it.activeDownloads - taskId) }
        showNotice("Download paused (partial file kept for resume)")
    }

    fun saveHfToken(token: String) {
        scope.launch {
            repository.saveHuggingFaceToken(token)
            _uiState.update { it.copy(hfToken = token.trim()) }
            showNotice(if (token.isBlank()) "HF token cleared" else "HF token saved")
        }
    }

    private fun startDownload(repoId: String, fileName: String, url: String, displayName: String, expectedBytes: Long) {
        val taskId = "$repoId/$fileName"
        if (downloadJobs.containsKey(taskId)) return
        val job = scope.launch {
            _uiState.update {
                it.copy(activeDownloads = it.activeDownloads + (taskId to DownloadTaskState(taskId, displayName, 0L, expectedBytes)))
            }
            try {
                val model = hfClient.downloadModel(repoId, fileName, url, displayName, _uiState.value.hfToken) { dl, total ->
                    _uiState.update { s ->
                        s.copy(activeDownloads = s.activeDownloads + (taskId to DownloadTaskState(taskId, displayName, dl, total)))
                    }
                }
                if (isProjectorFileName(fileName)) {
                    val linked = repository.linkDownloadedProjector(model)
                    showNotice(
                        if (linked > 0) "Vision projector linked to $linked model(s) from $repoId. Reload the model to use images."
                        else "Downloaded vision projector. Download a model from $repoId, or attach it from the model's menu."
                    )
                } else {
                    showNotice("Downloaded ${model.name}")
                }
                val models = repository.loadModels()
                _uiState.update { it.copy(installedModels = models, hostSpecs = queryHostSpecs(repository.modelsDir)) }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                showNotice(e.message ?: "Download failed")
            } finally {
                downloadJobs.remove(taskId)
                _uiState.update { it.copy(activeDownloads = it.activeDownloads - taskId) }
            }
        }
        downloadJobs[taskId] = job
    }

    private fun updateActiveSession(transform: (ChatSession) -> ChatSession) {
        val id = _uiState.value.activeSession?.id ?: return
        val updated = _uiState.value.sessions.map { if (it.id == id) transform(it) else it }
            .sortedByDescending { it.updatedAtMs }
        _uiState.update { it.copy(sessions = updated) }
        persistSessions(updated)
    }

    private fun persistSessions(sessions: List<ChatSession>) {
        scope.launch { repository.saveSessions(sessions) }
    }

    fun dispose() {
        utaLocalServer.shutdown()
        downloadJobs.values.forEach { it.cancel() }
        engine.release()
        scope.cancel()
    }
}
