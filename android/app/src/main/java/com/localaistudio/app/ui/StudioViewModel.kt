package com.localaistudio.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localaistudio.app.data.ChatMessage
import com.localaistudio.app.data.ChatRole
import com.localaistudio.app.data.ChatSession
import com.localaistudio.app.data.CuratedModel
import com.localaistudio.app.data.DeviceInfoProvider
import com.localaistudio.app.data.DeviceSpecs
import com.localaistudio.app.data.DownloadTaskState
import com.localaistudio.app.data.HfGgufFile
import com.localaistudio.app.data.HfModelRepo
import com.localaistudio.app.data.HuggingFaceClient
import com.localaistudio.app.data.LocalModel
import com.localaistudio.app.data.ModelCompatibility
import com.localaistudio.app.data.ModelSortOrder
import com.localaistudio.app.data.RunSettings
import com.localaistudio.app.data.StudioRepository
import com.localaistudio.app.engine.EngineState
import com.localaistudio.agents.GenerationEvent
import com.localaistudio.app.engine.LlamaEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

import com.localaistudio.app.data.AgentSettings
import com.localaistudio.app.data.isProjectorFileName
import com.localaistudio.app.data.SecretKeys
import com.localaistudio.agents.HayulaAgentClient
import com.localaistudio.agents.HayulaApprovalRequest
import com.localaistudio.agents.HayulaSnapshot
import com.localaistudio.agents.extractHayulaUrlAndToken
import com.localaistudio.agents.parseHayulaApproval
import com.localaistudio.app.uta.UtaAgentClient
import com.localaistudio.app.uta.UtaDaemonSnapshot
import com.localaistudio.app.uta.UtaLocalServer
import com.localaistudio.app.uta.UtaRequestLogEntry
import com.localaistudio.app.uta.UtaServerStatus

enum class StudioTab {
    WORKBENCH,
    MODELS,
    UTA
}

enum class WorkbenchBackend(val label: String) {
    LOCAL_GGUF("Local GGUF"),
    UTA_AGENT("UTA Agent"),
    HAYULA_AGENT("Hayula")
}

data class StudioUiState(
    val activeTab: StudioTab = StudioTab.WORKBENCH,
    val workbenchBackend: WorkbenchBackend = WorkbenchBackend.LOCAL_GGUF,
    val isUtaStreaming: Boolean = false,
    val deviceSpecs: DeviceSpecs,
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
    val isImportingLocalFile: Boolean = false,
    val modelSortOrder: ModelSortOrder = ModelSortOrder.CUSTOM,
    val runnableOnly: Boolean = false,
    val ramProfileOverrideGb: Int? = null,
    val utaServerStatus: UtaServerStatus = UtaServerStatus(),
    val utaLogs: List<UtaRequestLogEntry> = emptyList(),
    val utaDaemonUrl: String = "http://127.0.0.1:8765",
    val utaDaemonSnapshot: UtaDaemonSnapshot = UtaDaemonSnapshot(),
    val isProbingUta: Boolean = false,
    val hayulaUrl: String = "http://192.168.1.10:5050",
    val hayulaToken: String = "",
    val hayulaSnapshot: HayulaSnapshot = HayulaSnapshot(false, "", "Not checked"),
    val hayulaRunId: String? = null,
    val hayulaRunning: Boolean = false,
    val hayulaEvents: List<String> = emptyList(),
    val hayulaPendingApproval: HayulaApprovalRequest? = null,
    /** Images attached in the composer, waiting to be sent with the next message. */
    val pendingImages: List<String> = emptyList()
) {
    val activeSession: ChatSession?
        get() = sessions.firstOrNull { it.id == activeSessionId } ?: sessions.firstOrNull()

    val activeContextLength: Int
        get() = activeSession?.settings?.contextLength ?: 4096

    fun compatibilityFor(sizeBytes: Long, alreadyInstalled: Boolean): ModelCompatibility =
        deviceSpecs.evaluateCompatibility(
            modelBytes = sizeBytes,
            contextLength = activeContextLength,
            alreadyInstalled = alreadyInstalled,
            ramOverrideGb = ramProfileOverrideGb
        )

    val arrangedInstalledModels: List<LocalModel>
        get() {
            val filtered = if (runnableOnly) {
                installedModels.filter { compatibilityFor(it.sizeBytes, true).isRunnable }
            } else installedModels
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
                curatedModels.filter { compatibilityFor(it.approxSizeBytes, false).isRunnable }
            } else curatedModels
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
                selectedRepoFiles.filter { it.isProjector || compatibilityFor(it.sizeBytes, false).isRunnable }
            } else selectedRepoFiles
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

class StudioViewModel(
    private val repository: StudioRepository,
    private val hfClient: HuggingFaceClient,
    private val engine: LlamaEngine,
    private val deviceInfoProvider: DeviceInfoProvider
) : ViewModel() {

    val engineState: StateFlow<EngineState> = engine.state

    private val _uiState = MutableStateFlow(
        StudioUiState(
            deviceSpecs = deviceInfoProvider.getDeviceSpecs(),
            curatedModels = hfClient.curatedModels
        )
    )
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private var generationJob: Job? = null
    private val downloadJobs = mutableMapOf<String, Job>()

    private val utaClient = UtaAgentClient()
    private val utaLocalServer = UtaLocalServer(
        engine = engine,
        modelsProvider = { _uiState.value.arrangedInstalledModels },
        settingsProvider = {
            _uiState.value.activeSession?.settings
                ?: RunSettings(threads = _uiState.value.deviceSpecs.recommendedThreads)
        },
        onLog = { entry ->
            _uiState.update { state ->
                state.copy(utaLogs = (listOf(entry) + state.utaLogs).take(60))
            }
        }
    )

    init {
        viewModelScope.launch {
            val specs = deviceInfoProvider.getDeviceSpecs()
            val models = repository.loadModels()
            val sessions = repository.loadSessions(specs.recommendedThreads)
            val token = repository.loadHuggingFaceToken()
            val agent = repository.loadAgentSettings()
            val hayulaToken = repository.loadSecret(SecretKeys.HAYULA)
            val providerBearer = repository.loadSecret(SecretKeys.PROVIDER_BEARER)

            _uiState.update {
                it.copy(
                    deviceSpecs = specs,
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
        }
    }

    // --- Persisted agent connection settings & secrets ---

    private var agentSettingsLoaded = false
    private var persistAgentJob: kotlinx.coroutines.Job? = null

    /** Saves connection settings and agent tokens shortly after the last change. */
    private fun persistAgentSettings() {
        if (!agentSettingsLoaded) return
        persistAgentJob?.cancel()
        persistAgentJob = viewModelScope.launch {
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

    fun selectTab(tab: StudioTab) {
        _uiState.update {
            it.copy(
                activeTab = tab,
                deviceSpecs = deviceInfoProvider.getDeviceSpecs()
            )
        }
        if (tab == StudioTab.UTA) {
            probeUtaDaemon(silent = true)
        }
    }

    fun setWorkbenchBackend(backend: WorkbenchBackend) {
        _uiState.update { it.copy(workbenchBackend = backend) }
        if (backend == WorkbenchBackend.UTA_AGENT) {
            probeUtaDaemon(silent = true)
        }
    }

    fun refreshDeviceSpecs() {
        _uiState.update { it.copy(deviceSpecs = deviceInfoProvider.getDeviceSpecs()) }
    }

    // --- UTA v7.1 Integration ---

    fun startUtaLocalServer(port: Int, allowLan: Boolean, bearerToken: String) {
        val cleanPort = port.coerceIn(1024, 65535)
        val res = utaLocalServer.start(viewModelScope, cleanPort, allowLan, bearerToken)
        res.onSuccess {
            val status = UtaServerStatus(
                isRunning = true,
                port = cleanPort,
                allowLan = allowLan,
                bearerToken = bearerToken.trim()
            )
            _uiState.update { it.copy(utaServerStatus = status) }
            persistAgentSettings()
            notify("UTA Provider active on ${status.preferredEndpointForUta}")
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    utaServerStatus = it.utaServerStatus.copy(
                        isRunning = false,
                        error = err.message ?: "Failed to bind port $cleanPort"
                    )
                )
            }
            notify("Failed to start server: ${err.message}")
        }
    }

    fun stopUtaLocalServer() {
        utaLocalServer.stop()
        _uiState.update {
            it.copy(utaServerStatus = it.utaServerStatus.copy(isRunning = false, error = null))
        }
        notify("Stopped UTA Local Provider server")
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
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingUta = true) }
            val snap = utaClient.probeDaemon(url)
            _uiState.update { it.copy(utaDaemonSnapshot = snap, isProbingUta = false) }
            if (!silent) {
                notify(snap.statusMessage)
            }
        }
    }

    fun linkLocalStudioToRunningUta() {
        val current = _uiState.value.utaServerStatus
        val daemonHost = _uiState.value.utaDaemonUrl.removePrefix("http://").removePrefix("https://")
            .substringBefore('/').substringBefore(':')
        val needsLan = daemonHost != "127.0.0.1" && daemonHost != "localhost"
        if (!current.isRunning || (needsLan && !current.allowLan)) {
            startUtaLocalServer(current.port, allowLan = current.allowLan || needsLan, bearerToken = current.bearerToken)
        }
        val activeStatus = _uiState.value.utaServerStatus
        val endpoint = if (needsLan) activeStatus.lanBaseUrl else activeStatus.localBaseUrl
        val modelName = (engine.state.value as? EngineState.Ready)?.model?.name
            ?: _uiState.value.arrangedInstalledModels.firstOrNull()?.name
            ?: "local-gguf"
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingUta = true) }
            val res = utaClient.pushLocalStudioConfigToUta(
                utaDaemonUrl = _uiState.value.utaDaemonUrl,
                localStudioBaseUrl = endpoint,
                modelName = modelName,
                apiKey = activeStatus.bearerToken
            )
            _uiState.update { it.copy(isProbingUta = false) }
            res.onSuccess { snap ->
                _uiState.update { it.copy(utaDaemonSnapshot = snap) }
                notify("Linked Uta daemon to $endpoint ($modelName)")
            }.onFailure { err ->
                notify("Failed to link Uta daemon: ${err.message}")
            }
        }
    }

    fun setUtaPermissionMode(mode: String) {
        viewModelScope.launch {
            utaClient.updateUtaPermissionMode(_uiState.value.utaDaemonUrl, mode)
                .onSuccess { snap ->
                    _uiState.update { it.copy(utaDaemonSnapshot = snap) }
                    notify("Set Uta permission mode to '$mode'")
                }
                .onFailure { notify("Failed to update Uta mode: ${it.message}") }
        }
    }

    fun resetUtaAgentHistory() {
        viewModelScope.launch {
            utaClient.resetUtaHistory(_uiState.value.utaDaemonUrl)
                .onSuccess { notify("Reset Uta agent history") }
                .onFailure { notify("Failed to reset Uta history: ${it.message}") }
        }
    }

    // ── Hayula Agents (drive a `hayula dashboard` on the LAN) ───────────────

    private val hayulaClient = HayulaAgentClient()
    private var hayulaJob: kotlinx.coroutines.Job? = null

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
        viewModelScope.launch {
            val s = _uiState.value
            val snap = hayulaClient.probe(s.hayulaUrl, s.hayulaToken)
            _uiState.update { it.copy(hayulaSnapshot = snap) }
        }
    }

    fun linkLocalStudioToHayula() {
        val current = _uiState.value.utaServerStatus
        val host = _uiState.value.hayulaUrl.removePrefix("http://").removePrefix("https://")
            .substringBefore('/').substringBefore(':')
        val needsLan = host != "127.0.0.1" && host != "localhost"
        if (!current.isRunning || (needsLan && !current.allowLan)) {
            startUtaLocalServer(current.port, allowLan = current.allowLan || needsLan, bearerToken = current.bearerToken)
        }
        val modelName = (engine.state.value as? EngineState.Ready)?.model?.name
            ?: _uiState.value.arrangedInstalledModels.firstOrNull()?.name
            ?: "local-gguf"
        viewModelScope.launch {
            val s = _uiState.value
            if (s.hayulaToken.isBlank()) {
                notify("Paste the Hayula dashboard token first.")
                return@launch
            }
            hayulaClient.pushProvider(s.hayulaUrl, s.hayulaToken, modelName)
                .onSuccess { notify("Updated Hayula provider ($modelName)") }
                .onFailure { notify("Could not update Hayula: ${it.message}") }
            probeHayula()
        }
    }

    fun runHayulaTask(task: String, plan: Boolean) {
        if (task.isBlank() || _uiState.value.hayulaRunning) return
        hayulaJob = viewModelScope.launch {
            val s = _uiState.value
            _uiState.update { it.copy(hayulaRunning = true, hayulaPendingApproval = null, hayulaEvents = listOf("▶ $task")) }
            val runId = hayulaClient.startRun(s.hayulaUrl, s.hayulaToken, task.trim(), plan).getOrElse {
                notify("Hayula run failed: ${it.message}")
                _uiState.update { st -> st.copy(hayulaRunning = false) }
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
            }.onFailure { notify("Hayula stream ended: ${it.message}") }
            _uiState.update { it.copy(hayulaRunning = false, hayulaPendingApproval = null) }
        }
    }

    fun answerHayulaApproval(approve: Boolean) {
        val s = _uiState.value
        val runId = s.hayulaRunId ?: return
        val req = s.hayulaPendingApproval ?: return
        _uiState.update { it.copy(hayulaPendingApproval = null) }
        viewModelScope.launch {
            hayulaClient.answerApproval(s.hayulaUrl, s.hayulaToken, runId, req.requestId, approve)
                .onSuccess { notify(if (approve) "Approved Hayula tool call" else "Declined Hayula tool call") }
                .onFailure { notify("Failed to send approval: ${it.message}") }
        }
    }

    fun cancelHayulaRun() {
        val s = _uiState.value
        val id = s.hayulaRunId ?: return
        _uiState.update { it.copy(hayulaPendingApproval = null) }
        viewModelScope.launch { hayulaClient.cancelRun(s.hayulaUrl, s.hayulaToken, id) }
    }

    // --- Sessions & Prompt Workbench ---

    fun createNewSession() {
        stopGeneration()
        viewModelScope.launch { engine.clearKvCache() }
        val threads = _uiState.value.deviceSpecs.recommendedThreads
        val currentSettings = _uiState.value.activeSession?.settings ?: RunSettings(threads = threads)
        val fresh = ChatSession(
            title = "New Prompt",
            settings = currentSettings
        )
        val updated = listOf(fresh) + _uiState.value.sessions
        _uiState.update {
            it.copy(
                sessions = updated,
                activeSessionId = fresh.id,
                streamingBuffer = ""
            )
        }
        persistSessions(updated)
    }

    fun selectSession(sessionId: String) {
        if (sessionId == _uiState.value.activeSessionId) return
        stopGeneration()
        viewModelScope.launch { engine.clearKvCache() }
        _uiState.update {
            it.copy(
                activeSessionId = sessionId,
                streamingBuffer = ""
            )
        }
    }

    fun deleteSession(sessionId: String) {
        val current = _uiState.value.sessions
        if (current.size <= 1) {
            clearActiveSessionMessages()
            return
        }
        val remaining = current.filterNot { it.id == sessionId }
        val nextActive = if (_uiState.value.activeSessionId == sessionId) {
            viewModelScope.launch { engine.clearKvCache() }
            remaining.first().id
        } else {
            _uiState.value.activeSessionId
        }
        _uiState.update {
            it.copy(
                sessions = remaining,
                activeSessionId = nextActive
            )
        }
        persistSessions(remaining)
    }

    fun clearActiveSessionMessages() {
        stopGeneration()
        viewModelScope.launch { engine.clearKvCache() }
        updateActiveSession {
            it.copy(
                title = "New Prompt",
                messages = emptyList(),
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun showNotice(message: String) {
        notify(message)
    }

    fun updateSystemInstruction(text: String) {
        updateActiveSession {
            it.copy(
                systemInstruction = text,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun updateRunSettings(settings: RunSettings) {
        val prevSettings = _uiState.value.activeSession?.settings
        updateActiveSession {
            it.copy(
                settings = settings,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        // If context length or thread count changed while a model is loaded, reload cleanly
        val currentEngine = engine.state.value
        if (currentEngine is EngineState.Ready && prevSettings != null) {
            if (prevSettings.contextLength != settings.contextLength ||
                prevSettings.threads != settings.threads
            ) {
                loadModel(currentEngine.model)
            }
        }
    }

    fun resetRunSettings() {
        val threads = _uiState.value.deviceSpecs.recommendedThreads
        updateRunSettings(RunSettings(threads = threads))
    }

    // --- Image attachments (vision models) ---

    fun attachImages(uris: List<Uri>) {
        viewModelScope.launch {
            val saved = mutableListOf<String>()
            for (uri in uris) {
                runCatching { repository.saveAttachment(uri) }
                    .onSuccess { saved += it.absolutePath }
                    .onFailure { notify(it.message ?: "Could not attach image") }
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

    fun importProjector(model: LocalModel, uri: Uri) {
        viewModelScope.launch {
            runCatching { repository.importProjector(model.id, uri) }
                .onSuccess { updated ->
                    _uiState.update { it.copy(installedModels = updated) }
                    notify("Vision projector attached to ${model.name}. Reload the model to use images.")
                }
                .onFailure { notify(it.message ?: "Could not attach projector") }
        }
    }

    fun removeProjector(model: LocalModel) {
        viewModelScope.launch {
            val updated = repository.setModelProjector(model.id, null)
            _uiState.update { it.copy(installedModels = updated) }
            notify("Removed vision projector from ${model.name}")
        }
    }

    fun sendUserMessage(rawText: String) {
        val text = rawText.trim()
        val images = _uiState.value.pendingImages
        if (text.isEmpty() && images.isEmpty()) return
        val backend = _uiState.value.workbenchBackend
        if (backend == WorkbenchBackend.LOCAL_GGUF && engine.state.value !is EngineState.Ready) {
            notify("Load a model first from the Models tab, or switch to UTA Agent.")
            return
        }
        if (images.isNotEmpty() && backend != WorkbenchBackend.LOCAL_GGUF) {
            notify("Images can only be sent to a local vision model. Switch the backend to Local.")
            return
        }
        if (images.isNotEmpty() && !loadedModelSupportsVision()) {
            notify("The loaded model can't see images. Attach its mmproj vision projector in Models, then reload it.")
            return
        }
        _uiState.update { it.copy(pendingImages = emptyList()) }

        val userMessage = ChatMessage(
            role = ChatRole.USER,
            content = text.ifEmpty { "Describe this image." },
            images = images
        )
        updateActiveSession { session ->
            val newTitle = if (session.messages.isEmpty()) {
                text.replace('\n', ' ').take(42)
            } else {
                session.title
            }
            session.copy(
                title = newTitle,
                messages = session.messages + userMessage,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        runAssistantTurn()
    }

    fun editAndRerunMessage(messageId: String, updatedText: String) {
        val clean = updatedText.trim()
        if (clean.isEmpty()) return
        val backend = _uiState.value.workbenchBackend
        if (backend == WorkbenchBackend.LOCAL_GGUF && engine.state.value !is EngineState.Ready) {
            notify("Load a model first to re-run this turn.")
            return
        }
        stopGeneration()
        updateActiveSession { session ->
            val idx = session.messages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@updateActiveSession session
            val prefix = session.messages.take(idx)
            val edited = session.messages[idx].copy(
                content = clean,
                timestampMs = System.currentTimeMillis()
            )
            session.copy(
                messages = prefix + edited,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        runAssistantTurn()
    }

    fun regenerateLastResponse() {
        val session = _uiState.value.activeSession ?: return
        if (session.messages.isEmpty()) return
        val backend = _uiState.value.workbenchBackend
        if (backend == WorkbenchBackend.LOCAL_GGUF && engine.state.value !is EngineState.Ready) {
            notify("Load a model first to regenerate.")
            return
        }
        stopGeneration()
        updateActiveSession { current ->
            val trimmed = if (current.messages.lastOrNull()?.role == ChatRole.ASSISTANT) {
                current.messages.dropLast(1)
            } else {
                current.messages
            }
            current.copy(messages = trimmed, updatedAtMs = System.currentTimeMillis())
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

        generationJob = viewModelScope.launch {
            val builder = StringBuilder()
            var finalMetrics: com.localaistudio.agents.GenerationMetrics? = null
            var failedMessage: String? = null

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
                WorkbenchBackend.LOCAL_GGUF -> engine.generateChat(
                    systemInstruction = session.systemInstruction,
                    messages = session.messages,
                    settings = session.settings
                )
            }

            try {
                eventFlow.collect { event ->
                    when (event) {
                        is GenerationEvent.Token -> {
                            builder.append(event.text)
                            _uiState.update { it.copy(streamingBuffer = builder.toString()) }
                        }
                        is GenerationEvent.Completed -> {
                            finalMetrics = event.metrics
                        }
                        is GenerationEvent.Failed -> {
                            failedMessage = event.message
                        }
                    }
                }
            } finally {
                val output = builder.toString().trim()
                if (output.isNotEmpty()) {
                    val assistantMsg = ChatMessage(
                        role = ChatRole.ASSISTANT,
                        content = output,
                        metrics = finalMetrics
                    )
                    updateActiveSession { current ->
                        current.copy(
                            messages = current.messages + assistantMsg,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    }
                }

                _uiState.update { it.copy(streamingBuffer = "", isUtaStreaming = false) }
                refreshDeviceSpecs()

                if (failedMessage != null) {
                    notify(failedMessage!!)
                }
            }
        }
    }

    // --- Model Management ---

    fun loadModel(model: LocalModel) {
        stopGeneration()
        val settings = _uiState.value.activeSession?.settings
            ?: RunSettings(threads = _uiState.value.deviceSpecs.recommendedThreads)
        viewModelScope.launch {
            val result = engine.loadModel(
                model = model,
                contextLength = settings.contextLength,
                threads = settings.threads
            )
            refreshDeviceSpecs()
            result.onSuccess {
                notify("Loaded ${model.name}")
            }.onFailure { err ->
                notify(err.message ?: "Failed to load model")
            }
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            engine.unloadModel()
            refreshDeviceSpecs()
            notify("Model unloaded from memory")
        }
    }

    fun deleteModel(model: LocalModel) {
        viewModelScope.launch {
            val currentEngine = engine.state.value
            if (currentEngine is EngineState.Ready && currentEngine.model.id == model.id) {
                engine.unloadModel()
            }
            val updated = repository.deleteModel(model)
            _uiState.update {
                it.copy(
                    installedModels = updated,
                    deviceSpecs = deviceInfoProvider.getDeviceSpecs()
                )
            }
            notify("Deleted ${model.name}")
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
        val updated = _uiState.value.installedModels
            .map { if (it.id == modelId) it.copy(isPinned = !it.isPinned) else it }
            .sortedWith(compareByDescending<LocalModel> { it.isPinned }.thenBy { it.sortIndex })
            .mapIndexed { idx, m -> m.copy(sortIndex = idx) }
        _uiState.update { it.copy(installedModels = updated, modelSortOrder = ModelSortOrder.CUSTOM) }
        viewModelScope.launch { repository.saveModels(updated) }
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
        viewModelScope.launch { repository.saveModels(reindexed) }
    }

    fun renameModel(modelId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val updated = _uiState.value.installedModels.map { if (it.id == modelId) it.copy(name = clean) else it }
        _uiState.update { it.copy(installedModels = updated) }
        viewModelScope.launch { repository.saveModels(updated) }
        notify("Renamed model to $clean")
    }

    fun importLocalModel(uri: Uri) {
        val taskId = "import-${System.currentTimeMillis()}"
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isImportingLocalFile = true,
                    activeDownloads = it.activeDownloads + (
                        taskId to DownloadTaskState(
                            taskId = taskId,
                            displayName = "Importing local GGUF...",
                            repoId = "Local Storage",
                            fileName = "",
                            bytesDownloaded = 0L,
                            totalBytes = -1L,
                            isIndeterminate = true
                        )
                    )
                )
            }
            try {
                val imported = repository.importLocalGguf(uri) { copied, total ->
                    _uiState.update { state ->
                        val existing = state.activeDownloads[taskId] ?: return@update state
                        state.copy(
                            activeDownloads = state.activeDownloads + (
                                taskId to existing.copy(
                                    bytesDownloaded = copied,
                                    totalBytes = total,
                                    isIndeterminate = total <= 0L
                                )
                            )
                        )
                    }
                }
                val models = repository.loadModels()
                _uiState.update {
                    it.copy(
                        installedModels = models,
                        deviceSpecs = deviceInfoProvider.getDeviceSpecs()
                    )
                }
                notify("Imported ${imported.name}")
            } catch (e: Exception) {
                notify(e.message ?: "Failed to import GGUF file")
            } finally {
                _uiState.update {
                    it.copy(
                        isImportingLocalFile = false,
                        activeDownloads = it.activeDownloads - taskId
                    )
                }
            }
        }
    }

    // --- Hugging Face Browser & Downloads ---

    fun updateHfSearchQuery(query: String) {
        _uiState.update { it.copy(hfSearchQuery = query) }
    }

    fun searchHuggingFace() {
        val query = _uiState.value.hfSearchQuery
        viewModelScope.launch {
            _uiState.update { it.copy(isSearchingHf = true, selectedRepo = null, selectedRepoFiles = emptyList()) }
            try {
                val results = hfClient.searchGgufRepos(query, _uiState.value.hfToken)
                _uiState.update { it.copy(hfSearchResults = results) }
                if (results.isEmpty()) {
                    notify("No GGUF repositories matched \"$query\"")
                }
            } catch (e: Exception) {
                notify(e.message ?: "Hugging Face search failed")
            } finally {
                _uiState.update { it.copy(isSearchingHf = false) }
            }
        }
    }

    fun inspectRepo(repo: HfModelRepo) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedRepo = repo,
                    selectedRepoFiles = emptyList(),
                    isLoadingRepoFiles = true
                )
            }
            try {
                val files = hfClient.listGgufFiles(repo.repoId, _uiState.value.hfToken)
                _uiState.update { it.copy(selectedRepoFiles = files) }
                if (files.isEmpty()) {
                    notify("No .gguf files found in ${repo.repoId}")
                }
            } catch (e: Exception) {
                notify(e.message ?: "Failed to load repo files")
            } finally {
                _uiState.update { it.copy(isLoadingRepoFiles = false) }
            }
        }
    }

    fun clearSelectedRepo() {
        _uiState.update { it.copy(selectedRepo = null, selectedRepoFiles = emptyList()) }
    }

    fun downloadCuratedModel(curated: CuratedModel) {
        startDownload(
            repoId = curated.repoId,
            fileName = curated.fileName,
            downloadUrl = curated.downloadUrl,
            displayName = curated.displayName,
            expectedBytes = curated.approxSizeBytes
        )
    }

    fun downloadHfFile(file: HfGgufFile) {
        val prettyName = file.fileName.removeSuffix(".gguf")
        startDownload(
            repoId = file.repoId,
            fileName = file.fileName,
            downloadUrl = file.downloadUrl,
            displayName = prettyName,
            expectedBytes = file.sizeBytes
        )
    }

    fun cancelDownload(taskId: String) {
        downloadJobs.remove(taskId)?.cancel()
        _uiState.update { it.copy(activeDownloads = it.activeDownloads - taskId) }
        notify("Download paused/cancelled (partial file kept for resume)")
    }

    fun saveHuggingFaceToken(token: String) {
        viewModelScope.launch {
            repository.saveHuggingFaceToken(token)
            _uiState.update { it.copy(hfToken = token.trim()) }
            notify(if (token.isBlank()) "Hugging Face token cleared" else "Hugging Face token saved")
        }
    }

    private fun startDownload(
        repoId: String,
        fileName: String,
        downloadUrl: String,
        displayName: String,
        expectedBytes: Long
    ) {
        val taskId = "$repoId/$fileName"
        if (downloadJobs.containsKey(taskId)) {
            notify("Already downloading $displayName")
            return
        }

        val job = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeDownloads = it.activeDownloads + (
                        taskId to DownloadTaskState(
                            taskId = taskId,
                            displayName = displayName,
                            repoId = repoId,
                            fileName = fileName,
                            bytesDownloaded = 0L,
                            totalBytes = expectedBytes,
                            isIndeterminate = expectedBytes <= 0L
                        )
                    )
                )
            }

            try {
                val downloaded = hfClient.downloadModel(
                    repoId = repoId,
                    fileName = fileName,
                    downloadUrl = downloadUrl,
                    displayName = displayName,
                    hfToken = _uiState.value.hfToken
                ) { downloadedBytes, totalBytes ->
                    _uiState.update { state ->
                        val current = state.activeDownloads[taskId] ?: return@update state
                        state.copy(
                            activeDownloads = state.activeDownloads + (
                                taskId to current.copy(
                                    bytesDownloaded = downloadedBytes,
                                    totalBytes = totalBytes,
                                    isIndeterminate = totalBytes <= 0L
                                )
                            )
                        )
                    }
                }
                val projectorLinks = if (isProjectorFileName(fileName)) repository.linkDownloadedProjector(downloaded) else -1
                val updatedModels = repository.loadModels()
                _uiState.update {
                    it.copy(
                        installedModels = updatedModels,
                        deviceSpecs = deviceInfoProvider.getDeviceSpecs()
                    )
                }
                notify(
                    when {
                        projectorLinks > 0 -> "Vision projector linked to $projectorLinks model(s) from $repoId. Reload the model to use images."
                        projectorLinks == 0 -> "Downloaded vision projector. Download a model from $repoId, or attach it from the model's menu."
                        else -> "Downloaded ${downloaded.name} — ready to load"
                    }
                )
            } catch (_: CancellationException) {
                // Handled by cancelDownload
            } catch (e: Exception) {
                notify(e.message ?: "Download failed")
            } finally {
                downloadJobs.remove(taskId)
                _uiState.update { it.copy(activeDownloads = it.activeDownloads - taskId) }
            }
        }
        downloadJobs[taskId] = job
    }

    private fun updateActiveSession(transform: (ChatSession) -> ChatSession) {
        val activeId = _uiState.value.activeSession?.id ?: return
        val updated = _uiState.value.sessions.map { session ->
            if (session.id == activeId) transform(session) else session
        }.sortedByDescending { it.updatedAtMs }
        _uiState.update { it.copy(sessions = updated) }
        persistSessions(updated)
    }

    private fun persistSessions(sessions: List<ChatSession>) {
        viewModelScope.launch {
            repository.saveSessions(sessions)
        }
    }

    private fun notify(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    override fun onCleared() {
        super.onCleared()
        utaLocalServer.shutdown()
        downloadJobs.values.forEach { it.cancel() }
        engine.release()
    }

    class Factory(
        private val repository: StudioRepository,
        private val hfClient: HuggingFaceClient,
        private val engine: LlamaEngine,
        private val deviceInfoProvider: DeviceInfoProvider
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return StudioViewModel(repository, hfClient, engine, deviceInfoProvider) as T
        }
    }
}
