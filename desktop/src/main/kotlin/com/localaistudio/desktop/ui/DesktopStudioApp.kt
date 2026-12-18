package com.localaistudio.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localaistudio.desktop.data.BuiltInGrammars
import com.localaistudio.desktop.data.ChatRole
import com.localaistudio.desktop.data.LocalModel
import com.localaistudio.desktop.data.ModelAvailability
import com.localaistudio.desktop.data.ModelCompatibility
import com.localaistudio.desktop.data.ModelSortOrder
import com.localaistudio.desktop.data.RunSettings
import com.localaistudio.desktop.data.SessionExporter
import com.localaistudio.desktop.data.StructuredOutputMode
import com.localaistudio.desktop.data.formatBytes
import com.localaistudio.desktop.data.isMacOs
import com.localaistudio.desktop.engine.EngineState
import java.awt.FileDialog
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.Frame
import java.io.File
import kotlin.math.roundToInt

private val DesktopSystemPresets = listOf(
    "Assistant" to "You are a helpful, concise AI assistant running locally on desktop hardware.",
    "Code Expert" to "You are a senior software engineer. Provide clean, idiomatic code with brief explanations.",
    "JSON Strict" to "Return ONLY valid JSON matching the requested schema.",
    "Architect" to "Think systematically and present clear architectural trade-offs."
)

private val RamProfileOptions: List<Pair<String, Int?>> = listOf(
    "Auto (This Device)" to null,
    "4 GB" to 4,
    "8 GB" to 8,
    "16 GB" to 16,
    "32 GB" to 32,
    "64 GB" to 64
)

@Composable
fun DesktopStudioApp(controller: DesktopController) {
    val uiState by controller.uiState.collectAsState()
    val engineState by controller.engineState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(Unit) {
        controller.notices.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            LeftSidebar(
                uiState = uiState,
                engineState = engineState,
                onNewPrompt = controller::createNewSession,
                onSelectSection = controller::selectSection,
                onSelectSession = controller::selectSession,
                onDeleteSession = controller::deleteSession
            )

            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when (uiState.section) {
                    DesktopSection.WORKBENCH -> DesktopWorkbenchPane(
                        uiState = uiState,
                        engineState = engineState,
                        onUpdateSystem = controller::updateSystemInstruction,
                        onSend = controller::sendUserMessage,
                        onAttachImages = controller::attachImages,
                        onRemoveImage = controller::removePendingImage,
                        onStop = controller::stopGeneration,
                        onRegenerate = controller::regenerateLast,
                        onClear = controller::clearActiveSession,
                        onOpenModels = { controller.selectSection(DesktopSection.MODELS) },
                        onOpenUta = { controller.selectSection(DesktopSection.UTA) },
                        onSetBackend = controller::setWorkbenchBackend,
                        onAnswerHayulaApproval = controller::answerHayulaApproval,
                        onSwitchModel = controller::loadModel,
                        onUnloadModel = controller::unloadModel,
                        onExportMarkdown = {
                            uiState.activeSession?.let {
                                clipboard.setText(AnnotatedString(SessionExporter.toMarkdown(it)))
                                controller.showNotice("Copied prompt as Markdown")
                            }
                        },
                        onExportJson = {
                            uiState.activeSession?.let {
                                clipboard.setText(AnnotatedString(SessionExporter.toJson(it)))
                                controller.showNotice("Copied prompt as JSON")
                            }
                        }
                    )
                    DesktopSection.MODELS -> DesktopModelsPane(
                        uiState = uiState,
                        engineState = engineState,
                        controller = controller
                    )
                    DesktopSection.UTA -> DesktopUtaPane(
                        uiState = uiState,
                        engineState = engineState,
                        controller = controller
                    )
                }
            }

            if (uiState.section == DesktopSection.WORKBENCH && uiState.activeSession != null) {
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                RightRunSettingsPanel(
                    settings = uiState.activeSession!!.settings,
                    uiState = uiState,
                    engineState = engineState,
                    onUpdateSettings = controller::updateRunSettings,
                    onResetDefaults = controller::resetRunSettings
                )
            }
        }
    }
}

@Composable
private fun LeftSidebar(
    uiState: DesktopUiState,
    engineState: EngineState,
    onNewPrompt: () -> Unit,
    onSelectSection: (DesktopSection) -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.width(248.dp).fillMaxHeight()
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text("Local AI Studio", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (isMacOs()) "macOS • Metal GPU" else "Windows Desktop",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            FilledTonalButton(onClick = onNewPrompt, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("New Prompt")
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = uiState.section == DesktopSection.WORKBENCH,
                    onClick = { onSelectSection(DesktopSection.WORKBENCH) },
                    label = { Text("Workbench") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = uiState.section == DesktopSection.MODELS,
                    onClick = { onSelectSection(DesktopSection.MODELS) },
                    label = { Text("Models (${uiState.installedModels.size})") },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(4.dp))
            val utaActive = uiState.utaServerStatus.isRunning || uiState.utaDaemonSnapshot.reachable || uiState.hayulaSnapshot.reachable
            val connectedCount = listOf(uiState.utaDaemonSnapshot.reachable, uiState.hayulaSnapshot.reachable).count { it }
            FilterChip(
                selected = uiState.section == DesktopSection.UTA,
                onClick = { onSelectSection(DesktopSection.UTA) },
                leadingIcon = {
                    Icon(
                        imageVector = if (utaActive) Icons.Rounded.CheckCircle else Icons.Rounded.Code,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (utaActive) StudioTeal else MaterialTheme.colorScheme.primary
                    )
                },
                label = {
                    Text(
                        when {
                            uiState.utaServerStatus.isRunning && connectedCount > 0 ->
                                "Agents Hub • $connectedCount Live (:${uiState.utaServerStatus.port})"
                            uiState.utaServerStatus.isRunning ->
                                "Agents Hub • Serving :${uiState.utaServerStatus.port}"
                            connectedCount > 0 ->
                                "Agents Hub • $connectedCount Online"
                            else -> "Agents Hub (UTA + Hayula)"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(14.dp))
            Text("PROMPT LIBRARY", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(6.dp))

            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(uiState.sessions, key = { it.id }) { session ->
                    val selected = session.id == uiState.activeSession?.id && uiState.section == DesktopSection.WORKBENCH
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth().clickable { onSelectSession(session.id) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = session.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { onDeleteSession(session.id) }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, "Delete", modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(8.dp))
            val statusText = when (val st = engineState) {
                is EngineState.Idle -> "No model loaded"
                is EngineState.Loading -> "Loading ${st.model.name}..."
                is EngineState.Ready -> "Active: ${st.model.name}"
                is EngineState.Generating -> "Generating • ${st.model.name}"
                is EngineState.Error -> st.message
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = when (engineState) {
                    is EngineState.Ready, is EngineState.Generating -> MaterialTheme.colorScheme.secondary
                    is EngineState.Error -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DesktopWorkbenchPane(
    uiState: DesktopUiState,
    engineState: EngineState,
    onUpdateSystem: (String) -> Unit,
    onSend: (String) -> Unit,
    onAttachImages: (List<File>) -> Unit,
    onRemoveImage: (String) -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onClear: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenUta: () -> Unit,
    onSetBackend: (WorkbenchBackend) -> Unit,
    onAnswerHayulaApproval: (Boolean) -> Unit,
    onSwitchModel: (LocalModel) -> Unit,
    onUnloadModel: () -> Unit,
    onExportMarkdown: () -> Unit,
    onExportJson: () -> Unit
) {
    val session = uiState.activeSession ?: return
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    var composer by remember { mutableStateOf("") }
    var systemOpen by remember { mutableStateOf(true) }
    var exportMenuOpen by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }

    val isUtaMode = uiState.workbenchBackend == WorkbenchBackend.UTA_AGENT
    val isHayulaMode = uiState.workbenchBackend == WorkbenchBackend.HAYULA_AGENT
    val isAgentMode = isUtaMode || isHayulaMode
    val isReady = if (isAgentMode) true else engineState is EngineState.Ready
    val isGenerating = (engineState is EngineState.Generating) || uiState.isUtaStreaming
    val loadedModel = when (engineState) {
        is EngineState.Ready -> engineState.model
        is EngineState.Generating -> engineState.model
        is EngineState.Loading -> engineState.model
        else -> null
    }

    LaunchedEffect(session.messages.size, uiState.streamingBuffer.length) {
        val count = session.messages.size + if (isGenerating) 1 else 0
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top workbench bar with Quick Model Switcher + UTA Agent Mode Switcher
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        session.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    FilterChip(
                        selected = !isAgentMode,
                        onClick = { onSetBackend(WorkbenchBackend.LOCAL_GGUF) },
                        label = { Text("Local GGUF", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilterChip(
                        selected = isUtaMode,
                        onClick = { onSetBackend(WorkbenchBackend.UTA_AGENT) },
                        label = {
                            Text(
                                if (uiState.utaDaemonSnapshot.reachable) "UTA • Online" else "UTA (:8765)",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                    FilterChip(
                        selected = isHayulaMode,
                        onClick = { onSetBackend(WorkbenchBackend.HAYULA_AGENT) },
                        label = {
                            Text(
                                if (uiState.hayulaSnapshot.reachable) "Hayula • Online" else "Hayula (:5050)",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )

                    // Quick Model Switcher Dropdown ("Change model" directly in Workbench)
                    if (!isAgentMode) {
                        Box {
                            OutlinedButton(
                                onClick = { modelMenuOpen = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.Memory, null, modifier = Modifier.size(15.dp), tint = if (engineState is EngineState.Ready) StudioTeal else StudioBlue)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = when (engineState) {
                                        is EngineState.Loading -> "Loading ${engineState.model.name}..."
                                        is EngineState.Ready -> engineState.model.name
                                        is EngineState.Generating -> engineState.model.name
                                        else -> "Select / Change Model"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(Icons.Rounded.ArrowDropDown, null, modifier = Modifier.size(18.dp))
                            }

                            DropdownMenu(expanded = modelMenuOpen, onDismissRequest = { modelMenuOpen = false }) {
                                if (uiState.installedModels.isEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("No installed models — open Models Library") },
                                        onClick = { modelMenuOpen = false; onOpenModels() }
                                    )
                                } else {
                                    uiState.arrangedInstalledModels.forEach { m ->
                                        val compat = uiState.compatibilityFor(m.sizeBytes, alreadyInstalled = true)
                                        val active = loadedModel?.id == m.id
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        if (active) Icon(Icons.Rounded.CheckCircle, null, tint = StudioTeal, modifier = Modifier.size(14.dp))
                                                        if (m.isPinned) Icon(Icons.Rounded.Star, null, tint = StudioAmber, modifier = Modifier.size(13.dp))
                                                        Text(m.name, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                                                    }
                                                    Text(
                                                        "${formatBytes(m.sizeBytes)} • ${compat.availability.label} • ${compat.speedTier}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            },
                                            onClick = {
                                                modelMenuOpen = false
                                                if (!active) onSwitchModel(m)
                                            }
                                        )
                                    }
                                    HorizontalDivider()
                                    if (loadedModel != null) {
                                        DropdownMenuItem(
                                            text = { Text("Unload Current Model") },
                                            onClick = { modelMenuOpen = false; onUnloadModel() }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Manage & Arrange Models...") },
                                        onClick = { modelMenuOpen = false; onOpenModels() }
                                    )
                                }
                            }
                        }
                    } else {
                        TextButton(onClick = onOpenUta, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                            Text("Configure UTA Hub →", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClear) { Text("Clear") }
                    Box {
                        OutlinedButton(onClick = { exportMenuOpen = true }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                            Icon(Icons.Rounded.Code, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export")
                        }
                        DropdownMenu(expanded = exportMenuOpen, onDismissRequest = { exportMenuOpen = false }) {
                            DropdownMenuItem(text = { Text("Copy as Markdown") }, onClick = { exportMenuOpen = false; onExportMarkdown() })
                            DropdownMenuItem(text = { Text("Copy as JSON") }, onClick = { exportMenuOpen = false; onExportJson() })
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Collapsible System Instructions
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { systemOpen = !systemOpen },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("SYSTEM INSTRUCTIONS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Icon(if (systemOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                AnimatedVisibility(visible = systemOpen) {
                    Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DesktopSystemPresets.forEach { (label, prompt) ->
                                AssistChip(onClick = { onUpdateSystem(prompt) }, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
                            }
                        }
                        OutlinedTextField(
                            value = session.systemInstruction,
                            onValueChange = onUpdateSystem,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 4,
                            textStyle = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Inline approval banner when Hayula pauses for tool permission
        uiState.hayulaPendingApproval?.let { req ->
            Surface(
                color = StudioAmber.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            "Hayula Approval Required (${req.kind.ifBlank { "tool" }})",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioAmber
                        )
                        Text(
                            req.detail,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onAnswerHayulaApproval(false) }) { Text("Deny") }
                        Button(onClick = { onAnswerHayulaApproval(true) }) { Text("Approve") }
                    }
                }
            }
            HorizontalDivider(color = StudioAmber.copy(alpha = 0.4f))
        }

        // Messages
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (session.messages.isEmpty() && !isGenerating) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(
                        when {
                            isUtaMode -> "UTA v7.1 Coding Agent Workbench"
                            isHayulaMode -> "Hayula Agents Workbench"
                            else -> "Local AI Studio Workbench"
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                    Spacer(Modifier.height(6.dp))
                    if (isUtaMode) {
                        Text(
                            if (uiState.utaDaemonSnapshot.reachable)
                                "Connected to Uta v${uiState.utaDaemonSnapshot.version} (${uiState.utaDaemonSnapshot.activeProvider}/${uiState.utaDaemonSnapshot.activeModel}) in ${uiState.utaDaemonSnapshot.cwd}."
                            else
                                "Start 'uta api' or 'uta web' on ${uiState.utaDaemonUrl}, or open Agents Hub to link Local AI Studio as Uta's local LLM provider.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        OutlinedButton(onClick = onOpenUta) {
                            Icon(Icons.Rounded.Code, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open Agents Hub")
                        }
                    } else if (isHayulaMode) {
                        Text(
                            if (uiState.hayulaSnapshot.reachable)
                                "Connected to Hayula ${uiState.hayulaSnapshot.version.ifBlank { "dashboard" }} (${uiState.hayulaSnapshot.provider}/${uiState.hayulaSnapshot.model}). Send an Arabic or English task below."
                            else
                                "Run `hayula dashboard`, paste its `#token=` URL into Agents Hub, and link Local AI Studio as its provider.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        OutlinedButton(onClick = onOpenUta) {
                            Icon(Icons.Rounded.Code, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Configure Hayula in Agents Hub")
                        }
                    } else if (!isReady) {
                        Text(
                            "Download a GGUF model from Hugging Face or import a local .gguf file to start running offline.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = onOpenModels) {
                            Icon(Icons.Rounded.Memory, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open Model Library")
                        }
                    } else {
                        Text(
                            "Model ready. Type a prompt below and press ${if (isMacOs()) "⌘+Enter" else "Ctrl+Enter"} to run.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(session.messages, key = { it.id }) { msg ->
                        val isUser = msg.role == ChatRole.USER
                        val isLastAssistant = !isUser && msg.id == session.messages.lastOrNull()?.id
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isUser) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface
                            ),
                            border = BorderStroke(1.dp, if (isUser) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (isUser) "USER" else if (isUtaMode) "UTA AGENT" else "MODEL",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                                    )
                                    Row {
                                        if (isLastAssistant && !isGenerating) {
                                            IconButton(onClick = onRegenerate, modifier = Modifier.size(26.dp)) {
                                                Icon(Icons.Rounded.Refresh, "Regenerate", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        IconButton(
                                            onClick = { clipboard.setText(AnnotatedString(msg.content)) },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(Icons.Rounded.ContentCopy, "Copy", modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                if (msg.images.isNotEmpty()) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        msg.images.forEach { AttachmentThumb(it, size = 140.dp) }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                                if (isUser) {
                                    SelectionContainer { Text(msg.content, style = MaterialTheme.typography.bodyLarge) }
                                } else {
                                    DesktopMarkdownContent(msg.content)
                                }
                                msg.metrics?.let { m ->
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = String.format("%.1f tok/s • TTFT %dms • %d in / %d out tok", m.tokensPerSecond, m.ttftMs, m.promptTokens, m.generatedTokens),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (isGenerating) {
                        item(key = "streaming") {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                                        Text(
                                            when {
                                                isHayulaMode && uiState.streamingBuffer.isEmpty() -> "HAYULA • STARTING TASK..."
                                                isHayulaMode -> "HAYULA • EXECUTING TOOLS..."
                                                isUtaMode && uiState.streamingBuffer.isEmpty() -> "UTA AGENT • RUNNING TOOLS..."
                                                isUtaMode -> "UTA AGENT • STREAMING..."
                                                uiState.streamingBuffer.isEmpty() -> "MODEL • PREFILLING..."
                                                else -> "MODEL • GENERATING..."
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                    if (uiState.streamingBuffer.isNotEmpty()) {
                                        Spacer(Modifier.height(8.dp))
                                        DesktopMarkdownContent(uiState.streamingBuffer, selectable = false)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Composer with Cmd+Enter / Ctrl+Enter shortcut
        val canSend = (composer.isNotBlank() || uiState.pendingImages.isNotEmpty()) && isReady
        Surface(color = MaterialTheme.colorScheme.surface) {
          Column {
            if (uiState.pendingImages.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    uiState.pendingImages.forEach { path ->
                        AttachmentThumb(path, size = 64.dp, onRemove = { onRemoveImage(path) })
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!isAgentMode) {
                    IconButton(
                        onClick = {
                            val dialog = FileDialog(null as Frame?, "Attach Images", FileDialog.LOAD)
                            dialog.isMultipleMode = true
                            dialog.setFilenameFilter { _, name ->
                                name.substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg", "bmp", "gif")
                            }
                            dialog.isVisible = true
                            val picked = dialog.files.toList()
                            if (picked.isNotEmpty()) onAttachImages(picked)
                        },
                        enabled = !isGenerating,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Rounded.Image, "Attach image (vision models)")
                    }
                }
                OutlinedTextField(
                    value = composer,
                    onValueChange = { composer = it },
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown &&
                                event.key == Key.Enter &&
                                (event.isMetaPressed || event.isCtrlPressed)
                            ) {
                                if (canSend && !isGenerating) {
                                    val text = composer
                                    composer = ""
                                    onSend(text)
                                }
                                true
                            } else false
                        },
                    maxLines = 6,
                    placeholder = {
                        Text(
                            when {
                                isHayulaMode -> "Assign an autonomous task to Hayula (Arabic or English)... (${if (isMacOs()) "⌘+Enter" else "Ctrl+Enter"} to run)"
                                isUtaMode -> "Ask UTA Agent to inspect files, run bash/git, or edit code... (${if (isMacOs()) "⌘+Enter" else "Ctrl+Enter"} to run)"
                                isReady -> "Type a prompt... (${if (isMacOs()) "⌘+Enter" else "Ctrl+Enter"} to run)"
                                else -> "Load a model first to run prompts locally..."
                            }
                        )
                    }
                )
                if (isGenerating) {
                    FilledIconButton(
                        onClick = onStop,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, "Stop")
                    }
                } else {
                    FilledIconButton(
                        onClick = {
                            val text = composer
                            composer = ""
                            onSend(text)
                        },
                        enabled = canSend,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, "Run")
                    }
                }
            }
          }
        }
    }
}

@Composable
private fun RightRunSettingsPanel(
    settings: RunSettings,
    uiState: DesktopUiState,
    engineState: EngineState,
    onUpdateSettings: (RunSettings) -> Unit,
    onResetDefaults: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.width(300.dp).fillMaxHeight()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Run Settings", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onResetDefaults) { Text("Reset") }
            }

            if (engineState is EngineState.Ready) {
                val info = engineState.info
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(engineState.model.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${info.description.ifBlank { "GGUF" }} • ${formatBytes(info.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("llama.cpp ${info.llamaVersion} • GPU layers: ${if (settings.gpuLayers < 0) "All" else settings.gpuLayers}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
            }

            DesktopSlider("Temperature", String.format("%.2f", settings.temperature), settings.temperature, 0f..2f) {
                onUpdateSettings(settings.copy(temperature = (it * 20).roundToInt() / 20f))
            }
            DesktopSlider("Top-P", String.format("%.2f", settings.topP), settings.topP, 0.05f..1f) {
                onUpdateSettings(settings.copy(topP = (it * 20).roundToInt() / 20f))
            }
            DesktopSlider("Top-K", if (settings.topK == 0) "Off" else "${settings.topK}", settings.topK.toFloat(), 0f..100f) {
                onUpdateSettings(settings.copy(topK = it.roundToInt()))
            }
            DesktopSlider("Repeat Penalty", String.format("%.2f", settings.repeatPenalty), settings.repeatPenalty, 1f..1.5f) {
                onUpdateSettings(settings.copy(repeatPenalty = (it * 20).roundToInt() / 20f))
            }
            DesktopSlider("Max Output Tokens", "${settings.maxTokens}", settings.maxTokens.toFloat(), 128f..8192f) {
                onUpdateSettings(settings.copy(maxTokens = ((it / 128f).roundToInt() * 128).coerceIn(128, 8192)))
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("Structured Output (GBNF)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = settings.structuredOutputMode == StructuredOutputMode.NONE, onClick = { onUpdateSettings(settings.copy(structuredOutputMode = StructuredOutputMode.NONE)) }, label = { Text("Off") })
                FilterChip(selected = settings.structuredOutputMode == StructuredOutputMode.JSON_OBJECT, onClick = { onUpdateSettings(settings.copy(structuredOutputMode = StructuredOutputMode.JSON_OBJECT)) }, label = { Text("JSON") })
                FilterChip(selected = settings.structuredOutputMode == StructuredOutputMode.CUSTOM_GBNF, onClick = { onUpdateSettings(settings.copy(structuredOutputMode = StructuredOutputMode.CUSTOM_GBNF, customGrammar = settings.customGrammar.ifBlank { BuiltInGrammars.KEY_VALUE_LIST_GBNF })) }, label = { Text("GBNF") })
            }
            if (settings.structuredOutputMode == StructuredOutputMode.CUSTOM_GBNF) {
                OutlinedTextField(
                    value = settings.customGrammar,
                    onValueChange = { onUpdateSettings(settings.copy(customGrammar = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 6,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("Hardware (reloads model)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(4096, 8192, 16384, 32768).forEach { ctx ->
                    FilterChip(
                        selected = settings.contextLength == ctx,
                        onClick = { onUpdateSettings(settings.copy(contextLength = ctx)) },
                        label = { Text("${ctx / 1024}K") }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = settings.gpuLayers < 0,
                    onClick = { onUpdateSettings(settings.copy(gpuLayers = -1)) },
                    label = { Text("GPU: All") }
                )
                FilterChip(
                    selected = settings.gpuLayers == 0,
                    onClick = { onUpdateSettings(settings.copy(gpuLayers = 0)) },
                    label = { Text("CPU Only") }
                )
            }
            DesktopSlider("CPU Threads (${uiState.hostSpecs.cpuCores} cores)", "${settings.threads}", settings.threads.toFloat(), 1f..uiState.hostSpecs.cpuCores.coerceAtLeast(2).toFloat()) {
                onUpdateSettings(settings.copy(threads = it.roundToInt().coerceAtLeast(1)))
            }
        }
    }
}

@Composable
private fun DesktopSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun DesktopModelsPane(
    uiState: DesktopUiState,
    engineState: EngineState,
    controller: DesktopController
) {
    var subTab by remember { mutableIntStateOf(0) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var tokenDraft by remember(uiState.hfToken) { mutableStateOf(uiState.hfToken) }
    var renamingModel by remember { mutableStateOf<LocalModel?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Header + Import / Token buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Model Library & Device Availability", style = MaterialTheme.typography.titleLarge)
                Text(
                    "${uiState.hostSpecs.osName} (${uiState.hostSpecs.arch}) • RAM: ${formatBytes(uiState.hostSpecs.totalRamBytes)} • ${uiState.hostSpecs.cpuCores} cores • Free Disk: ${formatBytes(uiState.hostSpecs.freeStorageBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    val dialog = FileDialog(null as Frame?, "Import Local GGUF Model", FileDialog.LOAD)
                    dialog.setFilenameFilter { _, name -> name.endsWith(".gguf", ignoreCase = true) }
                    dialog.isVisible = true
                    val dir = dialog.directory
                    val file = dialog.file
                    if (dir != null && file != null) {
                        controller.importLocalFile(File(dir, file))
                    }
                }) {
                    Icon(Icons.Rounded.FileOpen, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Local .gguf")
                }
                OutlinedButton(onClick = { showTokenDialog = true }) {
                    Icon(Icons.Rounded.Key, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (uiState.hfToken.isBlank()) "HF Token" else "Token Set")
                }
            }
        }

        // Device Specs Profile + Arrange / Sort / Filter Controls
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, StudioOutline)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("DEVICE RAM:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    RamProfileOptions.forEach { (label, gb) ->
                        FilterChip(
                            selected = uiState.ramProfileOverrideGb == gb,
                            onClick = { controller.setRamProfileOverride(gb) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("ARRANGE BY:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    ModelSortOrder.entries.forEach { order ->
                        FilterChip(
                            selected = uiState.modelSortOrder == order,
                            onClick = { controller.setModelSortOrder(order) },
                            label = { Text(order.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        selected = uiState.runnableOnly,
                        onClick = controller::toggleRunnableOnly,
                        label = { Text("Runnable Only", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        if (uiState.activeDownloads.isNotEmpty()) {
            uiState.activeDownloads.values.forEach { task ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(task.displayName, style = MaterialTheme.typography.titleSmall)
                            IconButton(onClick = { controller.cancelDownload(task.taskId) }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Rounded.Close, "Cancel", modifier = Modifier.size(15.dp))
                            }
                        }
                        LinearProgressIndicator(progress = { task.progress }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(4.dp))
                        Text("${formatBytes(task.bytesDownloaded)} / ${formatBytes(task.totalBytes)}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        TabRow(selectedTabIndex = subTab) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Installed (${uiState.arrangedInstalledModels.size})") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Featured (${uiState.arrangedCuratedModels.size})") })
            Tab(selected = subTab == 2, onClick = { subTab = 2 }, text = { Text("Hugging Face Search") })
        }

        when (subTab) {
            0 -> {
                val models = uiState.arrangedInstalledModels
                if (models.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (uiState.installedModels.isEmpty()) "No local models yet. Download from Featured / Hugging Face or import a .gguf file."
                            else "No installed models match the current 'Runnable Only' filter.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(models, key = { _, m -> m.id }) { index, model ->
                            val isLoaded = (engineState as? EngineState.Ready)?.model?.id == model.id ||
                                (engineState as? EngineState.Generating)?.model?.id == model.id
                            val compat = uiState.compatibilityFor(model.sizeBytes, alreadyInstalled = true)
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, if (isLoaded) StudioTeal else StudioOutline)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (model.isPinned) {
                                                Icon(Icons.Rounded.Star, null, tint = StudioAmber, modifier = Modifier.size(16.dp))
                                            }
                                            Text(model.name, style = MaterialTheme.typography.titleMedium)
                                            AvailabilityBadge(compat)
                                            if (model.mmprojPath != null) {
                                                Surface(shape = RoundedCornerShape(6.dp), color = StudioTeal.copy(alpha = 0.18f)) {
                                                    Text("Vision", style = MaterialTheme.typography.labelSmall, color = StudioTeal,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                                }
                                            }
                                        }
                                        Text(
                                            compat.detail,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = availabilityColor(compat.availability)
                                        )
                                        Text(
                                            "${formatBytes(model.sizeBytes)} • ${model.quantization ?: "GGUF"} • ${model.fileName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        // Pin / Arrange Up / Down / Rename controls
                                        IconButton(onClick = { controller.togglePinModel(model.id) }, modifier = Modifier.size(32.dp)) {
                                            Icon(
                                                if (model.isPinned) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                                "Pin model",
                                                tint = if (model.isPinned) StudioAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { controller.moveModel(model.id, -1) },
                                            enabled = index > 0,
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.ArrowUpward, "Move up", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = { controller.moveModel(model.id, +1) },
                                            enabled = index < models.lastIndex,
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.ArrowDownward, "Move down", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                renamingModel = model
                                                renameDraft = model.name
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.Edit, "Rename", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                if (model.mmprojPath != null) {
                                                    controller.setModelProjector(model, null)
                                                } else {
                                                    val dialog = FileDialog(null as Frame?, "Attach Vision Projector (mmproj .gguf)", FileDialog.LOAD)
                                                    dialog.setFilenameFilter { _, name -> name.endsWith(".gguf", ignoreCase = true) }
                                                    dialog.isVisible = true
                                                    val dir = dialog.directory
                                                    val name = dialog.file
                                                    if (dir != null && name != null) controller.setModelProjector(model, File(dir, name))
                                                }
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(
                                                if (model.mmprojPath != null) Icons.Rounded.HideImage else Icons.Rounded.Image,
                                                if (model.mmprojPath != null) "Remove vision projector" else "Attach vision projector (mmproj)",
                                                tint = if (model.mmprojPath != null) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }

                                        Spacer(Modifier.width(4.dp))
                                        if (isLoaded) {
                                            OutlinedButton(onClick = controller::unloadModel) { Text("Unload") }
                                        } else {
                                            Button(onClick = { controller.loadModel(model) }) {
                                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Load")
                                            }
                                        }
                                        IconButton(onClick = { controller.deleteModel(model) }) {
                                            Icon(Icons.Rounded.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            1 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(uiState.arrangedCuratedModels, key = { it.repoId + it.fileName }) { item ->
                    val compat = uiState.compatibilityFor(item.approxSizeBytes, alreadyInstalled = false)
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), border = BorderStroke(1.dp, StudioOutline)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(item.displayName, style = MaterialTheme.typography.titleMedium)
                                    AvailabilityBadge(compat)
                                }
                                Text(compat.detail, style = MaterialTheme.typography.labelSmall, color = availabilityColor(compat.availability))
                                Text(item.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${item.repoId} • ${item.approxSizeLabel} • ${item.quantization}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Button(onClick = { controller.downloadCurated(item) }) {
                                Icon(Icons.Rounded.Download, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Download")
                            }
                        }
                    }
                }
            }
            2 -> Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                if (uiState.selectedRepo != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = controller::clearSelectedRepo) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                        Text(uiState.selectedRepo.repoId, style = MaterialTheme.typography.titleMedium)
                    }
                    if (uiState.isLoadingRepoFiles) {
                        CircularProgressIndicator()
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(uiState.arrangedRepoFiles, key = { it.fileName }) { file ->
                                val compat = uiState.compatibilityFor(file.sizeBytes, alreadyInstalled = false)
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), border = BorderStroke(1.dp, StudioOutline)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(file.fileName, style = MaterialTheme.typography.titleSmall)
                                                AvailabilityBadge(compat)
                                            }
                                            Text(compat.detail, style = MaterialTheme.typography.labelSmall, color = availabilityColor(compat.availability))
                                            Text(
                                                if (file.isProjector) "${formatBytes(file.sizeBytes)} • Vision projector — download it to let this repo's models see images"
                                                else "${formatBytes(file.sizeBytes)} • ${file.quantization ?: "GGUF"}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (file.isProjector) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Button(onClick = { controller.downloadHfFile(file) }) { Text(if (file.isProjector) "Download projector" else "Download") }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = uiState.hfSearchQuery,
                            onValueChange = controller::updateHfQuery,
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("Search Hugging Face GGUF repos (e.g. qwen, gemma, deepseek, llama)") }
                        )
                        Button(onClick = controller::searchHuggingFace, enabled = !uiState.isSearchingHf) {
                            Icon(Icons.Rounded.Search, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Search")
                        }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(uiState.hfSearchResults, key = { it.repoId }) { repo ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { controller.inspectRepo(repo) },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, StudioOutline)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(repo.repoId, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                    Text("Downloads: ${repo.downloads} • Likes: ${repo.likes}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showTokenDialog) {
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = { Text("Hugging Face Access Token") },
            text = {
                OutlinedTextField(
                    value = tokenDraft,
                    onValueChange = { tokenDraft = it },
                    singleLine = true,
                    label = { Text("hf_...") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = { controller.saveHfToken(tokenDraft); showTokenDialog = false }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showTokenDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (renamingModel != null) {
        AlertDialog(
            onDismissRequest = { renamingModel = null },
            title = { Text("Rename Model") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Display Name") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        renamingModel?.let { controller.renameModel(it.id, renameDraft) }
                        renamingModel = null
                    },
                    enabled = renameDraft.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renamingModel = null }) { Text("Cancel") }
            }
        )
    }
}

private fun availabilityColor(availability: ModelAvailability) = when (availability) {
    ModelAvailability.RECOMMENDED -> StudioTeal
    ModelAvailability.TIGHT -> StudioAmber
    ModelAvailability.INSUFFICIENT_STORAGE, ModelAvailability.INSUFFICIENT_RAM -> StudioCoral
}

@Composable
private fun AvailabilityBadge(compat: ModelCompatibility) {
    val color = availabilityColor(compat.availability)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Text(
            text = compat.availability.label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun DesktopUtaPane(
    uiState: DesktopUiState,
    engineState: EngineState,
    controller: DesktopController
) {
    val clipboard = LocalClipboardManager.current
    val srv = uiState.utaServerStatus
    val snap = uiState.utaDaemonSnapshot

    var portText by remember(srv.port) { mutableStateOf(srv.port.toString()) }
    var allowLan by remember(srv.allowLan) { mutableStateOf(srv.allowLan) }
    var tokenDraft by remember(srv.bearerToken) { mutableStateOf(srv.bearerToken) }

    val activeModelName = when (engineState) {
        is EngineState.Ready -> engineState.model.name
        is EngineState.Generating -> engineState.model.name
        else -> uiState.arrangedInstalledModels.firstOrNull()?.name ?: "local-gguf"
    }
    val cliSnippet = buildString {
        append("uta --base-url ${srv.localBaseUrl} --model \"$activeModelName\"")
        if (tokenDraft.isNotBlank()) append(" --api-key \"$tokenDraft\"")
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Agent Network Hub (UTA v7.1 + Hayula Agents)", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "One local GGUF provider server feeding both yahyasaqban-lab/uta and yahyasaqban-lab/hayula-agents.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = {
                    controller.probeUtaDaemon(silent = false)
                    controller.probeHayula()
                }) {
                    Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh Network")
                }
            }
        }

        // Compact topology status strip
        item {
            val hs = uiState.hayulaSnapshot
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Provider :${srv.port} ${if (srv.isRunning) "● ON" else "○ OFF"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (srv.isRunning) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("⇄", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "UTA :8765 ${if (snap.reachable) "● ON" else "○ OFF"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (snap.reachable) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Hayula :5050 ${if (hs.reachable) "● ON" else "○ OFF"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (hs.reachable) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Card 1: Local AI Studio -> UTA Local Provider Server (:8080 / :1234 / :3456)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (srv.isRunning) StudioTeal.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("1. Local AI Studio → UTA Local Provider Server", style = MaterialTheme.typography.titleMedium)
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = (if (srv.isRunning) StudioTeal else MaterialTheme.colorScheme.outline).copy(alpha = 0.18f)
                                ) {
                                    Text(
                                        text = if (srv.isRunning) "RUNNING :${srv.port}" else "STOPPED",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (srv.isRunning) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Text(
                                "Exposes OpenAI-compatible /v1/models and /v1/chat/completions (streaming SSE + GBNF JSON) auto-detected by Uta v7 config.py.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (srv.isRunning) {
                            OutlinedButton(onClick = controller::stopUtaLocalServer) {
                                Icon(Icons.Rounded.Stop, null, modifier = Modifier.size(16.dp), tint = StudioCoral)
                                Spacer(Modifier.width(6.dp))
                                Text("Stop Server")
                            }
                        } else {
                            Button(
                                onClick = {
                                    val p = portText.toIntOrNull() ?: 8080
                                    controller.startUtaLocalServer(p, allowLan, tokenDraft)
                                }
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Start Provider Server")
                            }
                        }
                    }

                    // Port presets matching uta/config.py KNOWN_PROVIDERS
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        Text("UTA Auto-Detect Presets:", style = MaterialTheme.typography.labelMedium)
                        listOf(
                            8080 to "8080 (llamacpp)",
                            1234 to "1234 (lmstudio)",
                            3456 to "3456 (hayula)"
                        ).forEach { (presetPort, label) ->
                            FilterChip(
                                selected = portText == presetPort.toString(),
                                onClick = {
                                    portText = presetPort.toString()
                                    if (srv.isRunning) {
                                        controller.startUtaLocalServer(presetPort, allowLan, tokenDraft)
                                    }
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            modifier = Modifier.width(120.dp)
                        )
                        OutlinedTextField(
                            value = tokenDraft,
                            onValueChange = { tokenDraft = it },
                            label = { Text("Optional Bearer API Key") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Switch(
                                checked = allowLan,
                                onCheckedChange = { checked ->
                                    allowLan = checked
                                    if (srv.isRunning) {
                                        controller.startUtaLocalServer(portText.toIntOrNull() ?: 8080, checked, tokenDraft)
                                    }
                                }
                            )
                            Column {
                                Text("Allow LAN (0.0.0.0)", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    if (allowLan) srv.lanBaseUrl else "127.0.0.1 only",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("UTA CLI Quick Launch", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                                SelectionContainer {
                                    Text(cliSnippet, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(cliSnippet))
                                        controller.showNotice("Copied uta CLI command")
                                    }
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy Command")
                                }
                                FilledTonalButton(onClick = controller::saveLocalStudioToUtaSettingsFile) {
                                    Icon(Icons.Rounded.Key, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Write ~/.uta/settings.json")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Card 2: UTA v7.1 Unified Agent Server Bridge (:8765)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (snap.reachable) StudioBlue.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("2. UTA v7.1 Coding Agent Daemon Bridge (:8765)", style = MaterialTheme.typography.titleMedium)
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = (if (snap.reachable) StudioTeal else StudioAmber).copy(alpha = 0.18f)
                                ) {
                                    Text(
                                        text = if (snap.reachable) "CONNECTED • v${snap.version}" else "OFFLINE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (snap.reachable) StudioTeal else StudioAmber,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Text(
                                "Connects to 'uta api' or 'uta web' (:8765) to configure Uta live or run Uta's 21 agent tools directly inside Workbench.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = uiState.utaDaemonUrl,
                            onValueChange = controller::updateUtaDaemonUrl,
                            label = { Text("UTA Unified Server URL (uta api / uta web)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = { controller.probeUtaDaemon(silent = false) },
                            enabled = !uiState.isProbingUta
                        ) {
                            if (uiState.isProbingUta) {
                                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Connect / Probe")
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Status: ${snap.statusMessage}", style = MaterialTheme.typography.labelMedium)
                            if (snap.reachable) {
                                Text(
                                    "Active Provider: ${snap.activeProvider.ifBlank { "auto" }} • Model: ${snap.activeModel.ifBlank { "none" }} • Base URL: ${snap.configuredBaseUrl.ifBlank { "(default)" }}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "Agent Working Directory: ${snap.cwd}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Tool Permission Mode:", style = MaterialTheme.typography.labelSmall)
                                    listOf("ask", "allow", "deny").forEach { mode ->
                                        FilterChip(
                                            selected = snap.permissionMode == mode,
                                            onClick = { controller.setUtaPermissionMode(mode) },
                                            label = { Text(mode, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }
                                if (snap.tools.isNotEmpty()) {
                                    Text(
                                        "Agent Tools (${snap.tools.size}): ${snap.tools.joinToString(", ")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                Text(
                                    "Tip: Run `uta api` or `uta web` in any project folder to expose Uta's unified agent server on port 8765.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = controller::linkLocalStudioToRunningUta) {
                            Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Link Running UTA to Local AI Studio")
                        }
                        FilledTonalButton(
                            onClick = {
                                controller.setWorkbenchBackend(WorkbenchBackend.UTA_AGENT)
                                controller.selectSection(DesktopSection.WORKBENCH)
                            }
                        ) {
                            Icon(Icons.Rounded.Code, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open UTA Agent in Workbench")
                        }
                        if (snap.reachable) {
                            OutlinedButton(onClick = controller::resetUtaAgentHistory) {
                                Text("Reset UTA History")
                            }
                        }
                    }
                }
            }
        }

        // Card: Hayula Agents network node
        item {
            var task by remember { mutableStateOf("") }
            var plan by remember { mutableStateOf(false) }
            val hs = uiState.hayulaSnapshot
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("3. Hayula Agents (:5050)", style = MaterialTheme.typography.titleMedium)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = (if (hs.reachable) StudioTeal else StudioAmber).copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = if (hs.reachable) "CONNECTED" else "OFFLINE",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hs.reachable) StudioTeal else StudioAmber,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(
                        "Agent network: the same provider server feeds UTA and Hayula. 'Link' writes ~/hayula-agents/config.yaml (provider/base_url/model only) and updates a running dashboard. Paste the `#token=` URL printed by `hayula dashboard` (for LAN access, pass `--host <YOUR_LAN_IP>` — Hayula validates the Host header).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = uiState.hayulaUrl,
                            onValueChange = controller::updateHayulaUrl,
                            label = { Text("Hayula dashboard URL (or paste full #token= URL)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = uiState.hayulaToken,
                            onValueChange = controller::updateHayulaToken,
                            label = { Text("Dashboard token") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text("Status: ${hs.message}" + if (hs.model.isNotBlank()) " • ${hs.provider} / ${hs.model}" else "", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(onClick = controller::probeHayula) { Text("Connect / Probe") }
                        Button(onClick = controller::linkLocalStudioToHayula) { Text("Link Hayula to Local AI Studio") }
                        OutlinedButton(onClick = {
                            controller.setWorkbenchBackend(WorkbenchBackend.HAYULA_AGENT)
                            controller.selectSection(DesktopSection.WORKBENCH)
                        }) {
                            Icon(Icons.Rounded.Code, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open Hayula in Workbench")
                        }
                    }
                    uiState.hayulaPendingApproval?.let { req ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = StudioAmber.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, StudioAmber.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text("Approval needed (${req.kind})", style = MaterialTheme.typography.labelMedium, color = StudioAmber)
                                    Text(req.detail, style = MaterialTheme.typography.bodySmall)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { controller.answerHayulaApproval(false) }) { Text("Deny") }
                                    Button(onClick = { controller.answerHayulaApproval(true) }) { Text("Approve") }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = task,
                        onValueChange = { task = it },
                        label = { Text("Task for Hayula agent (Arabic or English)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { controller.runHayulaTask(task, plan) },
                            enabled = task.isNotBlank() && !uiState.hayulaRunning && uiState.hayulaToken.isNotBlank()
                        ) { Text(if (uiState.hayulaRunning) "Running…" else "Run on Hayula") }
                        if (uiState.hayulaRunning) {
                            OutlinedButton(onClick = controller::cancelHayulaRun) { Text("Cancel") }
                        }
                        Switch(checked = plan, onCheckedChange = { plan = it })
                        Text("Plan first", style = MaterialTheme.typography.labelMedium)
                    }
                    if (uiState.hayulaEvents.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            SelectionContainer {
                                Text(
                                    uiState.hayulaEvents.takeLast(60).joinToString("\n"),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Card 3: Live Incoming Request Logs
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "3. Live UTA Provider Request Log (${uiState.utaLogs.size})",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (uiState.utaLogs.isNotEmpty()) {
                            TextButton(onClick = controller::clearUtaLogs) { Text("Clear") }
                        }
                    }

                    if (uiState.utaLogs.isEmpty()) {
                        Text(
                            "No incoming requests yet. Start the Provider Server above and run `uta` to watch live /v1/models and /v1/chat/completions traffic.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        uiState.utaLogs.take(20).forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "[${entry.timestamp}] ${entry.method} ${entry.path} • ${entry.model}",
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    entry.summary,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioTeal
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Thumbnail of an attached image; shows a placeholder if the file can't be read. */
@Composable
private fun AttachmentThumb(path: String, size: androidx.compose.ui.unit.Dp, onRemove: (() -> Unit)? = null) {
    val bitmap = remember(path) {
        runCatching {
            org.jetbrains.skia.Image.makeFromEncoded(File(path).readBytes()).toComposeImageBitmap()
        }.getOrNull()
    }
    Box(modifier = Modifier.size(size)) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxSize()
        ) {
            if (bitmap != null) {
                androidx.compose.foundation.Image(
                    bitmap = bitmap,
                    contentDescription = File(path).name,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.BrokenImage, "Image missing", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (onRemove != null) {
            FilledIconButton(
                onClick = onRemove,
                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(20.dp)
            ) {
                Icon(Icons.Rounded.Close, "Remove image", modifier = Modifier.size(12.dp))
            }
        }
    }
}
