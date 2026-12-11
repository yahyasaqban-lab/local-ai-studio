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
import com.localaistudio.app.engine.GenerationEvent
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

enum class StudioTab {
    WORKBENCH,
    MODELS
}

data class StudioUiState(
    val activeTab: StudioTab = StudioTab.WORKBENCH,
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
    val ramProfileOverrideGb: Int? = null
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
                selectedRepoFiles.filter { compatibilityFor(it.sizeBytes, false).isRunnable }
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

    init {
        viewModelScope.launch {
            val specs = deviceInfoProvider.getDeviceSpecs()
            val models = repository.loadModels()
            val sessions = repository.loadSessions(specs.recommendedThreads)
            val token = repository.loadHuggingFaceToken()

            _uiState.update {
                it.copy(
                    deviceSpecs = specs,
                    installedModels = models,
                    sessions = sessions,
                    activeSessionId = sessions.first().id,
                    hfToken = token
                )
            }
        }
    }

    fun selectTab(tab: StudioTab) {
        _uiState.update {
            it.copy(
                activeTab = tab,
                deviceSpecs = deviceInfoProvider.getDeviceSpecs()
            )
        }
    }

    fun refreshDeviceSpecs() {
        _uiState.update { it.copy(deviceSpecs = deviceInfoProvider.getDeviceSpecs()) }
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

    fun sendUserMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        if (engine.state.value !is EngineState.Ready) {
            notify("Load a model first from the Models tab.")
            return
        }

        val userMessage = ChatMessage(role = ChatRole.USER, content = text)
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
        if (engine.state.value !is EngineState.Ready) {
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
        if (engine.state.value !is EngineState.Ready) {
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
        engine.cancelGeneration()
    }

    private fun runAssistantTurn() {
        val session = _uiState.value.activeSession ?: return
        generationJob?.cancel()
        _uiState.update { it.copy(streamingBuffer = "") }

        generationJob = viewModelScope.launch {
            val builder = StringBuilder()
            var finalMetrics: com.localaistudio.app.data.GenerationMetrics? = null
            var failedMessage: String? = null

            engine.generateChat(
                systemInstruction = session.systemInstruction,
                messages = session.messages,
                settings = session.settings
            ).collect { event ->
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

            _uiState.update { it.copy(streamingBuffer = "") }
            refreshDeviceSpecs()

            if (failedMessage != null) {
                notify(failedMessage!!)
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
                val updatedModels = repository.loadModels()
                _uiState.update {
                    it.copy(
                        installedModels = updatedModels,
                        deviceSpecs = deviceInfoProvider.getDeviceSpecs()
                    )
                }
                notify("Downloaded ${downloaded.name} — ready to load")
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
