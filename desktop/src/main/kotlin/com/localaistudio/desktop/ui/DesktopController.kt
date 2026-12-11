package com.localaistudio.desktop.ui

import com.localaistudio.desktop.data.ChatMessage
import com.localaistudio.desktop.data.ChatRole
import com.localaistudio.desktop.data.ChatSession
import com.localaistudio.desktop.data.CuratedModel
import com.localaistudio.desktop.data.DesktopRepository
import com.localaistudio.desktop.data.DownloadTaskState
import com.localaistudio.desktop.data.GenerationMetrics
import com.localaistudio.desktop.data.HfGgufFile
import com.localaistudio.desktop.data.HfModelRepo
import com.localaistudio.desktop.data.HostSpecs
import com.localaistudio.desktop.data.HuggingFaceClient
import com.localaistudio.desktop.data.LocalModel
import com.localaistudio.desktop.data.ModelCompatibility
import com.localaistudio.desktop.data.ModelSortOrder
import com.localaistudio.desktop.data.RunSettings
import com.localaistudio.desktop.data.queryHostSpecs
import com.localaistudio.desktop.engine.EngineState
import com.localaistudio.desktop.engine.GenerationEvent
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

enum class DesktopSection { WORKBENCH, MODELS }

data class DesktopUiState(
    val section: DesktopSection = DesktopSection.WORKBENCH,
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
    val ramProfileOverrideGb: Int? = null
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
                selectedRepoFiles.filter { compatibilityFor(it.sizeBytes, alreadyInstalled = false).isRunnable }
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

    init {
        scope.launch {
            val models = repository.loadModels()
            val sessions = repository.loadSessions()
            val token = repository.loadHuggingFaceToken()
            _uiState.update {
                it.copy(
                    hostSpecs = queryHostSpecs(repository.modelsDir),
                    installedModels = models,
                    sessions = sessions,
                    activeSessionId = sessions.first().id,
                    hfToken = token
                )
            }
        }
    }

    fun selectSection(section: DesktopSection) {
        _uiState.update { it.copy(section = section, hostSpecs = queryHostSpecs(repository.modelsDir)) }
    }

    fun showNotice(message: String) {
        _notices.tryEmit(message)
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

    fun sendUserMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        if (engine.state.value !is EngineState.Ready) {
            showNotice("Load a local GGUF model first from the Models tab.")
            return
        }
        val userMsg = ChatMessage(role = ChatRole.USER, content = text)
        updateActiveSession { s ->
            val newTitle = if (s.messages.isEmpty()) text.replace('\n', ' ').take(44) else s.title
            s.copy(title = newTitle, messages = s.messages + userMsg, updatedAtMs = System.currentTimeMillis())
        }
        runAssistantTurn()
    }

    fun regenerateLast() {
        val session = _uiState.value.activeSession ?: return
        if (session.messages.isEmpty() || engine.state.value !is EngineState.Ready) return
        stopGeneration()
        updateActiveSession { s ->
            val trimmed = if (s.messages.lastOrNull()?.role == ChatRole.ASSISTANT) s.messages.dropLast(1) else s.messages
            s.copy(messages = trimmed, updatedAtMs = System.currentTimeMillis())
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

        generationJob = scope.launch {
            val sb = StringBuilder()
            var metrics: GenerationMetrics? = null
            var errorMsg: String? = null

            engine.generateChat(session.systemInstruction, session.messages, session.settings).collect { ev ->
                when (ev) {
                    is GenerationEvent.Token -> {
                        sb.append(ev.text)
                        _uiState.update { it.copy(streamingBuffer = sb.toString()) }
                    }
                    is GenerationEvent.Completed -> metrics = ev.metrics
                    is GenerationEvent.Failed -> errorMsg = ev.message
                }
            }

            val output = sb.toString().trim()
            if (output.isNotEmpty()) {
                val msg = ChatMessage(role = ChatRole.ASSISTANT, content = output, metrics = metrics)
                updateActiveSession { it.copy(messages = it.messages + msg, updatedAtMs = System.currentTimeMillis()) }
            }
            _uiState.update { it.copy(streamingBuffer = "", hostSpecs = queryHostSpecs(repository.modelsDir)) }
            errorMsg?.let { showNotice(it) }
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
                val models = repository.loadModels()
                _uiState.update { it.copy(installedModels = models, hostSpecs = queryHostSpecs(repository.modelsDir)) }
                showNotice("Downloaded ${model.name}")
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
        downloadJobs.values.forEach { it.cancel() }
        engine.release()
        scope.cancel()
    }
}
