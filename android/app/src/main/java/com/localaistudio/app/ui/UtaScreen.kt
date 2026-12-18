package com.localaistudio.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localaistudio.app.engine.EngineState
import com.localaistudio.app.ui.theme.StudioAmber
import com.localaistudio.app.ui.theme.StudioBlue
import com.localaistudio.app.ui.theme.StudioCoral
import com.localaistudio.app.ui.theme.StudioTeal

@Composable
fun UtaScreen(
    uiState: StudioUiState,
    engineState: EngineState,
    onStartServer: (port: Int, allowLan: Boolean, bearerToken: String) -> Unit,
    onStopServer: () -> Unit,
    onClearLogs: () -> Unit,
    onUpdateDaemonUrl: (String) -> Unit,
    onProbeDaemon: () -> Unit,
    onLinkToRunningUta: () -> Unit,
    onSetPermissionMode: (String) -> Unit,
    onResetUtaHistory: () -> Unit,
    onOpenUtaInWorkbench: () -> Unit,
    onUpdateHayulaUrl: (String) -> Unit,
    onUpdateHayulaToken: (String) -> Unit,
    onProbeHayula: () -> Unit,
    onLinkHayula: () -> Unit,
    onOpenHayulaInWorkbench: () -> Unit,
    onAnswerHayulaApproval: (Boolean) -> Unit,
    onRunHayula: (String, Boolean) -> Unit,
    onCancelHayula: () -> Unit,
    onNotify: (String) -> Unit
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
    val cliEndpoint = if (allowLan && srv.lanIp != "127.0.0.1") {
        "http://${srv.lanIp}:${portText.ifBlank { "8080" }}/v1"
    } else {
        "http://127.0.0.1:${portText.ifBlank { "8080" }}/v1"
    }
    val cliSnippet = buildString {
        append("uta --base-url $cliEndpoint --model \"$activeModelName\"")
        if (tokenDraft.isNotBlank()) append(" --api-key \"$tokenDraft\"")
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Card 1: Local AI Studio -> UTA OpenAI-compatible Provider Server
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (srv.isRunning) StudioTeal.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("1. UTA Local Provider Server", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Serve on-device GGUF models via /v1/models & /v1/chat/completions to Uta (Termux or Desktop LAN).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = (if (srv.isRunning) StudioTeal else MaterialTheme.colorScheme.outline).copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = if (srv.isRunning) "LIVE :${srv.port}" else "STOPPED",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (srv.isRunning) StudioTeal else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        listOf(
                            8080 to "8080 (llamacpp)",
                            1234 to "1234 (lmstudio)",
                            3456 to "3456 (hayula)"
                        ).forEach { (p, label) ->
                            FilterChip(
                                selected = portText == p.toString(),
                                onClick = {
                                    portText = p.toString()
                                    if (srv.isRunning) onStartServer(p, allowLan, tokenDraft)
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            modifier = Modifier.width(96.dp)
                        )
                        OutlinedTextField(
                            value = tokenDraft,
                            onValueChange = { tokenDraft = it },
                            label = { Text("Optional Bearer Key") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow Wi-Fi LAN (0.0.0.0)", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (allowLan) "LAN URL: http://${srv.lanIp}:${portText.ifBlank { "8080" }}/v1"
                                else "Localhost only (127.0.0.1 / Termux)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = allowLan,
                            onCheckedChange = { checked ->
                                allowLan = checked
                                if (srv.isRunning) {
                                    onStartServer(portText.toIntOrNull() ?: 8080, checked, tokenDraft)
                                }
                            }
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("UTA CLI Command:", style = MaterialTheme.typography.labelSmall, color = StudioTeal)
                            SelectionContainer {
                                Text(
                                    cliSnippet,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(cliSnippet))
                                    onNotify("Copied uta CLI command")
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Copy UTA Command")
                            }
                        }
                    }

                    if (srv.isRunning) {
                        OutlinedButton(onClick = onStopServer, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, tint = StudioCoral, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Stop Provider Server")
                        }
                    } else {
                        Button(
                            onClick = { onStartServer(portText.toIntOrNull() ?: 8080, allowLan, tokenDraft) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start UTA Provider Server")
                        }
                    }
                }
            }
        }

        // Card 2: UTA v7.1 Agent Daemon (:8765) Bridge
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (snap.reachable) StudioBlue.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("2. UTA v7.1 Agent Daemon (:8765)", style = MaterialTheme.typography.titleMedium)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = (if (snap.reachable) StudioTeal else StudioAmber).copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = if (snap.reachable) "ONLINE v${snap.version}" else "OFFLINE",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (snap.reachable) StudioTeal else StudioAmber,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = uiState.utaDaemonUrl,
                        onValueChange = onUpdateDaemonUrl,
                        label = { Text("UTA Server URL (Termux or Desktop LAN IP:8765)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = onProbeDaemon,
                            enabled = !uiState.isProbingUta,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (uiState.isProbingUta) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Probe")
                        }
                        Button(
                            onClick = onLinkToRunningUta,
                            modifier = Modifier.weight(1.4f)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Link Phone GGUF")
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(snap.statusMessage, style = MaterialTheme.typography.labelMedium)
                            if (snap.reachable) {
                                Text(
                                    "Provider: ${snap.activeProvider.ifBlank { "auto" }} • Model: ${snap.activeModel}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    "CWD: ${snap.cwd}",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("Mode:", style = MaterialTheme.typography.labelSmall)
                                    listOf("ask", "allow", "deny").forEach { mode ->
                                        FilterChip(
                                            selected = snap.permissionMode == mode,
                                            onClick = { onSetPermissionMode(mode) },
                                            label = { Text(mode, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }
                                if (snap.tools.isNotEmpty()) {
                                    Text(
                                        "${snap.tools.size} tools: ${snap.tools.joinToString(", ")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(onClick = onOpenUtaInWorkbench, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Chat via UTA Agent")
                        }
                        if (snap.reachable) {
                            OutlinedButton(onClick = onResetUtaHistory) {
                                Text("Reset")
                            }
                        }
                    }
                }
            }
        }
        // Card: Hayula Agents (drive `hayula dashboard` over LAN)
        item {
            var task by remember { mutableStateOf("") }
            var plan by remember { mutableStateOf(false) }
            val hs = uiState.hayulaSnapshot
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "3. Hayula Agents (" + (if (hs.reachable) "connected" else "offline") + ")",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "Run `hayula dashboard --host <PC_LAN_IP>` on your computer (not 0.0.0.0 — Hayula validates the Host header), then paste its `#token=` URL here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = uiState.hayulaUrl,
                        onValueChange = onUpdateHayulaUrl,
                        label = { Text("Hayula dashboard URL (or full #token= URL)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = uiState.hayulaToken,
                        onValueChange = onUpdateHayulaToken,
                        label = { Text("Dashboard token") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Status: ${hs.message}" + if (hs.model.isNotBlank()) " • ${hs.provider} / ${hs.model}" else "", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onProbeHayula) { Text("Probe") }
                        Button(onClick = onLinkHayula) { Text("Push Provider") }
                        OutlinedButton(onClick = onOpenHayulaInWorkbench) { Text("Chat") }
                    }
                    uiState.hayulaPendingApproval?.let { req ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = StudioAmber.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, StudioAmber.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Approval needed (${req.kind})", style = MaterialTheme.typography.labelMedium, color = StudioAmber)
                                Text(req.detail, style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { onAnswerHayulaApproval(false) }) { Text("Deny") }
                                    Button(onClick = { onAnswerHayulaApproval(true) }) { Text("Approve") }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = task,
                        onValueChange = { task = it },
                        label = { Text("Task for Hayula (Arabic or English)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onRunHayula(task, plan) },
                            enabled = task.isNotBlank() && !uiState.hayulaRunning && uiState.hayulaToken.isNotBlank()
                        ) { Text(if (uiState.hayulaRunning) "Running…" else "Run") }
                        if (uiState.hayulaRunning) OutlinedButton(onClick = onCancelHayula) { Text("Cancel") }
                        Switch(checked = plan, onCheckedChange = { plan = it })
                        Text("Plan", style = MaterialTheme.typography.labelMedium)
                    }
                    if (uiState.hayulaEvents.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                uiState.hayulaEvents.takeLast(40).joinToString("\n"),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        }

        // Card 3: Live Request Log
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("4. Incoming Provider Requests (${uiState.utaLogs.size})", style = MaterialTheme.typography.titleMedium)
                        if (uiState.utaLogs.isNotEmpty()) {
                            TextButton(onClick = onClearLogs) { Text("Clear") }
                        }
                    }
                    if (uiState.utaLogs.isEmpty()) {
                        Text(
                            "No incoming requests yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        uiState.utaLogs.take(15).forEach { log ->
                            Text(
                                "[${log.timestamp}] ${log.method} ${log.path} • ${log.summary}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}
