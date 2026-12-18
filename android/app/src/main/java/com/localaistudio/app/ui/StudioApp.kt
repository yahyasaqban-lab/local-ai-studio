package com.localaistudio.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localaistudio.app.data.SessionExporter
import com.localaistudio.app.data.formatBytes
import com.localaistudio.app.engine.EngineState
import com.localaistudio.app.ui.theme.StudioAmber
import com.localaistudio.app.ui.theme.StudioTeal
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioApp(viewModel: StudioViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var showRunSettings by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var showModelSwitcher by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = uiState.activeTab == StudioTab.WORKBENCH,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Local AI Studio",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    FilledTonalButton(
                        onClick = {
                            viewModel.createNewSession()
                            viewModel.selectTab(StudioTab.WORKBENCH)
                            scope.launch { drawerState.close() }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("New Prompt")
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "PROMPT LIBRARY",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(8.dp))

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(uiState.sessions, key = { it.id }) { session ->
                            val selected = session.id == uiState.activeSession?.id
                            NavigationDrawerItem(
                                selected = selected,
                                onClick = {
                                    viewModel.selectSession(session.id)
                                    viewModel.selectTab(StudioTab.WORKBENCH)
                                    scope.launch { drawerState.close() }
                                },
                                label = {
                                    Text(
                                        text = session.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                badge = {
                                    IconButton(
                                        onClick = { viewModel.deleteSession(session.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete prompt",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Rounded.Menu, contentDescription = "Open prompt history")
                        }
                    },
                    title = {
                        Box {
                            Column(
                                modifier = Modifier.clickable(enabled = uiState.activeTab == StudioTab.WORKBENCH) {
                                    showModelSwitcher = true
                                }
                            ) {
                                Text(
                                    text = when (uiState.activeTab) {
                                        StudioTab.WORKBENCH -> uiState.activeSession?.title ?: "Workbench"
                                        StudioTab.MODELS -> "Model Library"
                                        StudioTab.UTA -> "Agents Hub"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val subtitle = when {
                                    uiState.activeTab == StudioTab.UTA -> {
                                        if (uiState.utaServerStatus.isRunning) "Serving :${uiState.utaServerStatus.port}"
                                        else "yahyasaqban-lab/uta bridge"
                                    }
                                    uiState.workbenchBackend == WorkbenchBackend.UTA_AGENT && uiState.activeTab == StudioTab.WORKBENCH -> {
                                        if (uiState.utaDaemonSnapshot.reachable) "UTA Agent • v${uiState.utaDaemonSnapshot.version}"
                                        else "UTA Agent • ${uiState.utaDaemonUrl}"
                                    }
                                    uiState.workbenchBackend == WorkbenchBackend.HAYULA_AGENT && uiState.activeTab == StudioTab.WORKBENCH -> {
                                        if (uiState.hayulaSnapshot.reachable) "Hayula • v${uiState.hayulaSnapshot.version}"
                                        else "Hayula • ${uiState.hayulaUrl}"
                                    }
                                    else -> when (val st = engineState) {
                                        is EngineState.Idle -> "Tap to select model"
                                        is EngineState.Loading -> "Loading ${st.model.name}..."
                                        is EngineState.Ready -> "Active: ${st.model.name}"
                                        is EngineState.Generating -> "Generating • ${st.model.name}"
                                        is EngineState.Error -> "Engine error"
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when (engineState) {
                                            is EngineState.Ready, is EngineState.Generating -> MaterialTheme.colorScheme.secondary
                                            is EngineState.Error -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (uiState.activeTab == StudioTab.WORKBENCH) {
                                        Icon(
                                            Icons.Rounded.ArrowDropDown,
                                            contentDescription = "Change model",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            val loadedId = when (val st = engineState) {
                                is EngineState.Ready -> st.model.id
                                is EngineState.Generating -> st.model.id
                                is EngineState.Loading -> st.model.id
                                else -> null
                            }

                            DropdownMenu(
                                expanded = showModelSwitcher,
                                onDismissRequest = { showModelSwitcher = false }
                            ) {
                                if (uiState.installedModels.isEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("No models installed — open Models") },
                                        onClick = {
                                            showModelSwitcher = false
                                            viewModel.selectTab(StudioTab.MODELS)
                                        }
                                    )
                                } else {
                                    uiState.arrangedInstalledModels.forEach { model ->
                                        val active = model.id == loadedId
                                        val compat = uiState.compatibilityFor(model.sizeBytes, true)
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                    ) {
                                                        if (active) Icon(Icons.Rounded.CheckCircle, null, tint = StudioTeal, modifier = Modifier.size(14.dp))
                                                        if (model.isPinned) Icon(Icons.Rounded.Star, null, tint = StudioAmber, modifier = Modifier.size(13.dp))
                                                        Text(model.name, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                                                    }
                                                    Text(
                                                        "${formatBytes(model.sizeBytes)} • ${compat.availability.label}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            },
                                            onClick = {
                                                showModelSwitcher = false
                                                viewModel.setWorkbenchBackend(WorkbenchBackend.LOCAL_GGUF)
                                                if (!active) viewModel.loadModel(model)
                                            }
                                        )
                                    }
                                    HorizontalDivider()
                                    if (loadedId != null) {
                                        DropdownMenuItem(
                                            text = { Text("Unload Current Model") },
                                            onClick = {
                                                showModelSwitcher = false
                                                viewModel.unloadModel()
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Manage & Arrange Models...") },
                                        onClick = {
                                            showModelSwitcher = false
                                            viewModel.selectTab(StudioTab.MODELS)
                                        }
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (uiState.activeTab == StudioTab.WORKBENCH) {
                            Box {
                                IconButton(onClick = { showExportMenu = true }) {
                                    Icon(Icons.Rounded.Code, contentDescription = "Export prompt")
                                }
                                DropdownMenu(
                                    expanded = showExportMenu,
                                    onDismissRequest = { showExportMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Copy as Markdown") },
                                        onClick = {
                                            showExportMenu = false
                                            uiState.activeSession?.let {
                                                clipboard.setText(AnnotatedString(SessionExporter.toMarkdown(it)))
                                                viewModel.showNotice("Copied prompt as Markdown")
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Copy as JSON") },
                                        onClick = {
                                            showExportMenu = false
                                            uiState.activeSession?.let {
                                                clipboard.setText(AnnotatedString(SessionExporter.toJson(it)))
                                                viewModel.showNotice("Copied prompt as JSON")
                                            }
                                        }
                                    )
                                }
                            }
                            IconButton(onClick = { showRunSettings = true }) {
                                Icon(Icons.Rounded.Tune, contentDescription = "Run settings")
                            }
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    NavigationBarItem(
                        selected = uiState.activeTab == StudioTab.WORKBENCH,
                        onClick = { viewModel.selectTab(StudioTab.WORKBENCH) },
                        icon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                        label = { Text("Workbench") }
                    )
                    NavigationBarItem(
                        selected = uiState.activeTab == StudioTab.MODELS,
                        onClick = { viewModel.selectTab(StudioTab.MODELS) },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (uiState.activeDownloads.isNotEmpty()) {
                                        Badge { Text("${uiState.activeDownloads.size}") }
                                    }
                                }
                            ) {
                                Icon(Icons.Rounded.Memory, contentDescription = null)
                            }
                        },
                        label = { Text("Models") }
                    )
                    NavigationBarItem(
                        selected = uiState.activeTab == StudioTab.UTA,
                        onClick = { viewModel.selectTab(StudioTab.UTA) },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (uiState.utaServerStatus.isRunning || uiState.utaDaemonSnapshot.reachable || uiState.hayulaSnapshot.reachable) {
                                        Badge(containerColor = StudioTeal)
                                    }
                                }
                            ) {
                                Icon(Icons.Rounded.Code, contentDescription = null)
                            }
                        },
                        label = { Text("Agents") }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (uiState.activeTab) {
                    StudioTab.WORKBENCH -> WorkbenchScreen(
                        uiState = uiState,
                        engineState = engineState,
                        onUpdateSystemInstruction = viewModel::updateSystemInstruction,
                        onSendMessage = viewModel::sendUserMessage,
                        onStopGeneration = viewModel::stopGeneration,
                        onEditAndRerun = viewModel::editAndRerunMessage,
                        onRegenerate = viewModel::regenerateLastResponse,
                        onClearSession = viewModel::clearActiveSessionMessages,
                        onOpenModels = { viewModel.selectTab(StudioTab.MODELS) },
                        onOpenUta = { viewModel.selectTab(StudioTab.UTA) },
                        onSetBackend = viewModel::setWorkbenchBackend,
                        onAnswerHayulaApproval = viewModel::answerHayulaApproval,
                        onAttachImages = viewModel::attachImages,
                        onRemoveImage = viewModel::removePendingImage,
                        onOpenRunSettings = { showRunSettings = true }
                    )
                    StudioTab.MODELS -> ModelsScreen(
                        uiState = uiState,
                        engineState = engineState,
                        onLoadModel = viewModel::loadModel,
                        onUnloadModel = viewModel::unloadModel,
                        onDeleteModel = viewModel::deleteModel,
                        onImportLocalModel = viewModel::importLocalModel,
                        onDownloadCurated = viewModel::downloadCuratedModel,
                        onUpdateSearchQuery = viewModel::updateHfSearchQuery,
                        onSearchHf = viewModel::searchHuggingFace,
                        onInspectRepo = viewModel::inspectRepo,
                        onClearSelectedRepo = viewModel::clearSelectedRepo,
                        onDownloadHfFile = viewModel::downloadHfFile,
                        onCancelDownload = viewModel::cancelDownload,
                        onSaveHfToken = viewModel::saveHuggingFaceToken,
                        onSetSortOrder = viewModel::setModelSortOrder,
                        onToggleRunnableOnly = viewModel::toggleRunnableOnly,
                        onSetRamOverride = viewModel::setRamProfileOverride,
                        onTogglePin = viewModel::togglePinModel,
                        onMoveModel = viewModel::moveModel,
                        onRenameModel = viewModel::renameModel,
                        onImportProjector = viewModel::importProjector,
                        onRemoveProjector = viewModel::removeProjector
                    )
                    StudioTab.UTA -> UtaScreen(
                        uiState = uiState,
                        engineState = engineState,
                        onStartServer = viewModel::startUtaLocalServer,
                        onStopServer = viewModel::stopUtaLocalServer,
                        onClearLogs = viewModel::clearUtaLogs,
                        onUpdateDaemonUrl = viewModel::updateUtaDaemonUrl,
                        onProbeDaemon = { viewModel.probeUtaDaemon(silent = false) },
                        onLinkToRunningUta = viewModel::linkLocalStudioToRunningUta,
                        onSetPermissionMode = viewModel::setUtaPermissionMode,
                        onResetUtaHistory = viewModel::resetUtaAgentHistory,
                        onOpenUtaInWorkbench = {
                            viewModel.setWorkbenchBackend(WorkbenchBackend.UTA_AGENT)
                            viewModel.selectTab(StudioTab.WORKBENCH)
                        },
                        onUpdateHayulaUrl = viewModel::updateHayulaUrl,
                        onUpdateHayulaToken = viewModel::updateHayulaToken,
                        onProbeHayula = viewModel::probeHayula,
                        onLinkHayula = viewModel::linkLocalStudioToHayula,
                        onOpenHayulaInWorkbench = {
                            viewModel.setWorkbenchBackend(WorkbenchBackend.HAYULA_AGENT)
                            viewModel.selectTab(StudioTab.WORKBENCH)
                        },
                        onAnswerHayulaApproval = viewModel::answerHayulaApproval,
                        onRunHayula = viewModel::runHayulaTask,
                        onCancelHayula = viewModel::cancelHayulaRun,
                        onNotify = viewModel::showNotice
                    )
                }
            }
        }
    }

    if (showRunSettings) {
        val activeSession = uiState.activeSession
        if (activeSession != null) {
            RunSettingsSheet(
                settings = activeSession.settings,
                deviceSpecs = uiState.deviceSpecs,
                engineState = engineState,
                onDismiss = { showRunSettings = false },
                onApplySettings = { updated ->
                    viewModel.updateRunSettings(updated)
                },
                onResetDefaults = { viewModel.resetRunSettings() }
            )
        }
    }
}
