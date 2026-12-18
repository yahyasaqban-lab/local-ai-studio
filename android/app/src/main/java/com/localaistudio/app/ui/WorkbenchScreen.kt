package com.localaistudio.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localaistudio.app.data.ChatMessage
import com.localaistudio.app.data.ChatRole
import com.localaistudio.app.data.StructuredOutputMode
import com.localaistudio.app.engine.EngineState

private val SystemPresets = listOf(
    "Assistant" to "You are a helpful, concise AI assistant running locally on an Android device.",
    "Code Expert" to "You are a senior software engineer. Provide clean, idiomatic code with brief explanations.",
    "JSON Strict" to "Return ONLY valid, minified JSON matching the user's requested schema. Do not include markdown fences or extra text.",
    "Tutor" to "Explain concepts step by step using clear analogies and short examples."
)

private val StarterPrompts = listOf(
    "Write a Kotlin coroutine helper with exponential backoff retry.",
    "Summarize the pros and cons of Q4_K_M vs Q8_0 GGUF quantization in a table.",
    "Draft a concise product spec for an offline-first note app."
)

@Composable
fun WorkbenchScreen(
    uiState: StudioUiState,
    engineState: EngineState,
    onUpdateSystemInstruction: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onEditAndRerun: (messageId: String, updatedText: String) -> Unit,
    onRegenerate: () -> Unit,
    onClearSession: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenUta: () -> Unit,
    onSetBackend: (WorkbenchBackend) -> Unit,
    onAnswerHayulaApproval: (Boolean) -> Unit = {},
    onAttachImages: (List<android.net.Uri>) -> Unit = {},
    onRemoveImage: (String) -> Unit = {},
    onOpenRunSettings: () -> Unit
) {
    val pickImages = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(8)
    ) { uris -> if (uris.isNotEmpty()) onAttachImages(uris) }
    val session = uiState.activeSession ?: return
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current

    var composerText by remember { mutableStateOf("") }
    var systemExpanded by remember { mutableStateOf(false) }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var editingDraft by remember { mutableStateOf("") }

    val isUtaMode = uiState.workbenchBackend == WorkbenchBackend.UTA_AGENT
    val isHayulaMode = uiState.workbenchBackend == WorkbenchBackend.HAYULA_AGENT
    val isAgentMode = isUtaMode || isHayulaMode
    val isGenerating = (engineState is EngineState.Generating) || uiState.isUtaStreaming
    val isReady = if (isAgentMode) true else engineState is EngineState.Ready

    LaunchedEffect(session.messages.size, uiState.streamingBuffer.length) {
        val targetIndex = session.messages.size + if (uiState.streamingBuffer.isNotEmpty() || isGenerating) 1 else 0
        if (targetIndex > 0) {
            listState.animateScrollToItem(targetIndex - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Collapsible AI Studio System Instructions header
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { systemExpanded = !systemExpanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "SYSTEM INSTRUCTIONS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (systemExpanded) "" else session.systemInstruction.ifBlank { "(empty)" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (session.messages.isNotEmpty()) {
                        IconButton(
                            onClick = onClearSession,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = "Clear conversation",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        imageVector = if (systemExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle system instructions",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = systemExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(SystemPresets) { (label, prompt) ->
                                AssistChip(
                                    onClick = { onUpdateSystemInstruction(prompt) },
                                    label = { Text(label, style = MaterialTheme.typography.labelMedium) }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = session.systemInstruction,
                            onValueChange = onUpdateSystemInstruction,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 5,
                            placeholder = { Text("Optional tone, role, formatting, or schema instructions...") },
                            textStyle = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }

        // Active parameters & Backend quick-glance bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !isAgentMode,
                    onClick = { onSetBackend(WorkbenchBackend.LOCAL_GGUF) },
                    label = { Text("Local", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = isUtaMode,
                    onClick = { onSetBackend(WorkbenchBackend.UTA_AGENT) },
                    label = { Text("UTA", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = isHayulaMode,
                    onClick = { onSetBackend(WorkbenchBackend.HAYULA_AGENT) },
                    label = { Text("Hayula", style = MaterialTheme.typography.labelSmall) }
                )
                if (!isAgentMode) {
                    ParameterPill("T=${String.format("%.2f", session.settings.temperature)}")
                    ParameterPill("CTX=${session.settings.contextLength / 1024}K")
                }
            }
            if (isAgentMode) {
                TextButton(
                    onClick = onOpenUta,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("Hub →", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                TextButton(
                    onClick = onOpenRunSettings,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Settings", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Inline Hayula tool approval banner
        uiState.hayulaPendingApproval?.let { req ->
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Approval (${req.kind.ifBlank { "tool" }})", style = MaterialTheme.typography.labelMedium)
                        Text(req.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { onAnswerHayulaApproval(false) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                            Text("Deny", style = MaterialTheme.typography.labelSmall)
                        }
                        Button(onClick = { onAnswerHayulaApproval(true) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                            Text("Approve", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Conversation canvas or empty state
        Box(modifier = Modifier.weight(1f)) {
            if (session.messages.isEmpty() && uiState.streamingBuffer.isEmpty() && !isGenerating) {
                WorkbenchEmptyState(
                    engineState = engineState,
                    isUtaMode = isUtaMode,
                    isHayulaMode = isHayulaMode,
                    utaDaemonUrl = uiState.utaDaemonUrl,
                    hayulaUrl = uiState.hayulaUrl,
                    hasInstalledModels = uiState.installedModels.isNotEmpty(),
                    onOpenModels = if (isAgentMode) onOpenUta else onOpenModels,
                    onPickStarter = { prompt ->
                        if (isReady) {
                            onSendMessage(prompt)
                        } else {
                            composerText = prompt
                        }
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(session.messages, key = { it.id }) { msg ->
                        val isLastAssistant = msg.role == ChatRole.ASSISTANT &&
                            msg.id == session.messages.lastOrNull()?.id
                        TurnCard(
                            message = msg,
                            isLastAssistant = isLastAssistant && !isGenerating,
                            onCopy = { clipboard.setText(AnnotatedString(msg.content)) },
                            onEdit = if (msg.role == ChatRole.USER && !isGenerating) {
                                {
                                    editingMessage = msg
                                    editingDraft = msg.content
                                }
                            } else null,
                            onRegenerate = if (isLastAssistant && !isGenerating) onRegenerate else null
                        )
                    }

                    if (isGenerating) {
                        item(key = "streaming-turn") {
                            StreamingTurnCard(text = uiState.streamingBuffer)
                        }
                    }
                }
            }
        }

        // Bottom prompt composer
        val canSend = (composerText.isNotBlank() || uiState.pendingImages.isNotEmpty()) && isReady
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp
        ) {
          Column {
            if (uiState.pendingImages.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    uiState.pendingImages.forEach { path ->
                        AttachmentThumb(path, size = 56.dp, onRemove = { onRemoveImage(path) })
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isAgentMode) {
                    androidx.compose.material3.IconButton(
                        onClick = {
                            pickImages.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        enabled = !isGenerating,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Rounded.Image, contentDescription = "Attach image (vision models)")
                    }
                }
                OutlinedTextField(
                    value = composerText,
                    onValueChange = { composerText = it },
                    modifier = Modifier.weight(1f),
                    maxLines = 5,
                    placeholder = {
                        Text(
                            when {
                                isHayulaMode -> "Assign task to Hayula (Arabic/English)..."
                                isUtaMode -> "Send task to UTA v7.1 Agent..."
                                isReady -> "Type a prompt to run locally..."
                                else -> "Load a local GGUF model to start..."
                            }
                        )
                    },
                    shape = RoundedCornerShape(16.dp)
                )

                if (isGenerating) {
                    FilledIconButton(
                        onClick = onStopGeneration,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop generation")
                    }
                } else {
                    FilledIconButton(
                        onClick = {
                            val toSend = composerText
                            composerText = ""
                            onSendMessage(toSend)
                        },
                        enabled = canSend,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Run prompt")
                    }
                }
            }
          }
        }
    }

    if (editingMessage != null) {
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("Edit & Re-run Turn") },
            text = {
                OutlinedTextField(
                    value = editingDraft,
                    onValueChange = { editingDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 8
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = editingMessage
                        editingMessage = null
                        if (target != null) {
                            onEditAndRerun(target.id, editingDraft)
                        }
                    },
                    enabled = editingDraft.isNotBlank()
                ) {
                    Text("Run from here")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMessage = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ParameterPill(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun WorkbenchEmptyState(
    engineState: EngineState,
    isUtaMode: Boolean = false,
    isHayulaMode: Boolean = false,
    utaDaemonUrl: String = "http://127.0.0.1:8765",
    hayulaUrl: String = "http://192.168.1.10:5050",
    hasInstalledModels: Boolean,
    onOpenModels: () -> Unit,
    onPickStarter: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(42.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = when {
                isHayulaMode -> "Hayula Autonomous Agent"
                isUtaMode -> "UTA v7.1 Coding Agent"
                else -> "On-Device AI Workbench"
            },
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(modifier = Modifier.height(6.dp))

        if (isUtaMode) {
            Text(
                text = "Connected to UTA Agent mode ($utaDaemonUrl). Send a coding or shell task below, or open Agents Hub to configure.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedButton(onClick = onOpenModels) {
                Text("Open Agents Hub")
            }
            return@Column
        }
        if (isHayulaMode) {
            Text(
                text = "Connected to Hayula Agents ($hayulaUrl). Send an Arabic or English task below, or configure the dashboard token in Agents Hub.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedButton(onClick = onOpenModels) {
                Text("Open Agents Hub")
            }
            return@Column
        }

        when (engineState) {
            is EngineState.Loading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Loading ${engineState.model.name} into RAM...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is EngineState.Idle, is EngineState.Error -> {
                Text(
                    text = if (hasInstalledModels) {
                        "Select one of your downloaded GGUF models to start running prompts completely offline."
                    } else {
                        "Download a quantized GGUF model from Hugging Face or import one from device storage."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = onOpenModels) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (hasInstalledModels) "Load a Model" else "Get a Local Model")
                }
            }
            is EngineState.Ready, is EngineState.Generating -> {
                Text(
                    text = "Everything runs locally on your phone with llama.cpp. Try a starter prompt:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StarterPrompts.forEach { prompt ->
                        OutlinedButton(
                            onClick = { onPickStarter(prompt) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TurnCard(
    message: ChatMessage,
    isLastAssistant: Boolean,
    onCopy: () -> Unit,
    onEdit: (() -> Unit)?,
    onRegenerate: (() -> Unit)?
) {
    val isUser = message.role == ChatRole.USER
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isUser) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isUser) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (isUser) "USER" else "MODEL",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onEdit != null) {
                        IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Rounded.Edit,
                                contentDescription = "Edit and rerun",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (isLastAssistant && onRegenerate != null) {
                        IconButton(onClick = onRegenerate, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = "Regenerate",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onCopy, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = "Copy text",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            if (message.images.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    message.images.forEach { AttachmentThumb(it, size = 120.dp) }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            if (isUser) {
                SelectionContainer {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else {
                MarkdownMessageContent(
                    content = message.content,
                    selectable = true
                )
            }

            message.metrics?.let { metrics ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = String.format(
                        "%.1f tok/s • TTFT %dms • %d in / %d out tok",
                        metrics.tokensPerSecond,
                        metrics.ttftMs,
                        metrics.promptTokens,
                        metrics.generatedTokens
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StreamingTurnCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                Text(
                    text = if (text.isEmpty()) "MODEL • PREFILLING PROMPT..." else "MODEL • GENERATING...",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            if (text.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                MarkdownMessageContent(
                    content = text,
                    selectable = false
                )
            }
        }
    }
}

/** Thumbnail of an attached image, decoded at a reduced size; placeholder if unreadable. */
@Composable
internal fun AttachmentThumb(path: String, size: androidx.compose.ui.unit.Dp, onRemove: (() -> Unit)? = null) {
    val bitmap = androidx.compose.runtime.remember(path) {
        runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, bounds)
            val opts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 512)
            }
            android.graphics.BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
        }.getOrNull()
    }
    Box(modifier = Modifier.size(size)) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxSize()
        ) {
            if (bitmap != null) {
                androidx.compose.foundation.Image(
                    bitmap = bitmap,
                    contentDescription = "Attached image",
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.BrokenImage, contentDescription = "Image missing")
                }
            }
        }
        if (onRemove != null) {
            FilledIconButton(onClick = onRemove, modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(20.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Remove image", modifier = Modifier.size(12.dp))
            }
        }
    }
}
