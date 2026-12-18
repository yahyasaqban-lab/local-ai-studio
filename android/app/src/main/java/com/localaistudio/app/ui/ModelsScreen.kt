package com.localaistudio.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localaistudio.app.data.CuratedModel
import com.localaistudio.app.data.DownloadTaskState
import com.localaistudio.app.data.HfGgufFile
import com.localaistudio.app.data.HfModelRepo
import com.localaistudio.app.data.LocalModel
import com.localaistudio.app.data.ModelAvailability
import com.localaistudio.app.data.ModelCompatibility
import com.localaistudio.app.data.ModelSortOrder
import com.localaistudio.app.data.formatBytes
import com.localaistudio.app.engine.EngineState
import com.localaistudio.app.ui.theme.StudioAmber
import com.localaistudio.app.ui.theme.StudioCoral
import com.localaistudio.app.ui.theme.StudioTeal

private val AndroidRamProfiles: List<Pair<String, Int?>> = listOf(
    "This Phone" to null,
    "4 GB" to 4,
    "6 GB" to 6,
    "8 GB" to 8,
    "12 GB" to 12,
    "16 GB" to 16
)

@Composable
fun ModelsScreen(
    uiState: StudioUiState,
    engineState: EngineState,
    onLoadModel: (LocalModel) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (LocalModel) -> Unit,
    onImportLocalModel: (Uri) -> Unit,
    onDownloadCurated: (CuratedModel) -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onSearchHf: () -> Unit,
    onInspectRepo: (HfModelRepo) -> Unit,
    onClearSelectedRepo: () -> Unit,
    onDownloadHfFile: (HfGgufFile) -> Unit,
    onCancelDownload: (String) -> Unit,
    onSaveHfToken: (String) -> Unit,
    onSetSortOrder: (ModelSortOrder) -> Unit,
    onToggleRunnableOnly: () -> Unit,
    onSetRamOverride: (Int?) -> Unit,
    onTogglePin: (String) -> Unit,
    onMoveModel: (String, Int) -> Unit,
    onRenameModel: (String, String) -> Unit,
    onImportProjector: (LocalModel, Uri) -> Unit = { _, _ -> },
    onRemoveProjector: (LocalModel) -> Unit = {}
) {
    var projectorTarget by remember { mutableStateOf<LocalModel?>(null) }
    val projectorPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val target = projectorTarget
        if (uri != null && target != null) onImportProjector(target, uri)
        projectorTarget = null
    }
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var tokenDraft by remember(uiState.hfToken) { mutableStateOf(uiState.hfToken) }
    var renamingModel by remember { mutableStateOf<LocalModel?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            onImportLocalModel(uri)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Hardware telemetry, Device RAM Profile, Sort/Filter & Quick Import bar
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "RAM: ${formatBytes(uiState.deviceSpecs.availableRamBytes)} free / ${formatBytes(uiState.deviceSpecs.totalRamBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Disk: ${formatBytes(uiState.deviceSpecs.freeStorageBytes)} free",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                        enabled = !uiState.isImportingLocalFile,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import Local .gguf")
                    }
                    OutlinedButton(onClick = { showTokenDialog = true }) {
                        Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (uiState.hfToken.isBlank()) "HF Token" else "Token Set")
                    }
                }

                // Target Device Spec selector
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("RAM:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    AndroidRamProfiles.forEach { (label, gb) ->
                        FilterChip(
                            selected = uiState.ramProfileOverrideGb == gb,
                            onClick = { onSetRamOverride(gb) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Arrange / Sort / Runnable Filter chips
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = uiState.runnableOnly,
                        onClick = onToggleRunnableOnly,
                        label = { Text("Runnable Only", style = MaterialTheme.typography.labelSmall) }
                    )
                    ModelSortOrder.entries.forEach { order ->
                        FilterChip(
                            selected = uiState.modelSortOrder == order,
                            onClick = { onSetSortOrder(order) },
                            label = { Text(order.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }
        }

        if (uiState.activeDownloads.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                uiState.activeDownloads.values.forEach { task ->
                    DownloadProgressCard(
                        task = task,
                        onCancel = { onCancelDownload(task.taskId) }
                    )
                }
            }
        }

        val tabs = listOf(
            "Installed (${uiState.arrangedInstalledModels.size})",
            "Featured (${uiState.arrangedCuratedModels.size})",
            "Hugging Face"
        )
        TabRow(selectedTabIndex = selectedSubTab) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = selectedSubTab == idx,
                    onClick = { selectedSubTab = idx },
                    text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }

        when (selectedSubTab) {
            0 -> InstalledModelsTab(
                models = uiState.arrangedInstalledModels,
                totalInstalledCount = uiState.installedModels.size,
                compatibilityProvider = { uiState.compatibilityFor(it, true) },
                engineState = engineState,
                onLoadModel = onLoadModel,
                onUnloadModel = onUnloadModel,
                onDeleteModel = onDeleteModel,
                onToggleProjector = { m ->
                    if (m.mmprojPath != null) onRemoveProjector(m)
                    else {
                        projectorTarget = m
                        projectorPicker.launch(arrayOf("*/*"))
                    }
                },
                onTogglePin = onTogglePin,
                onMoveModel = onMoveModel,
                onRequestRename = { m ->
                    renamingModel = m
                    renameDraft = m.name
                },
                onBrowseFeatured = { selectedSubTab = 1 }
            )
            1 -> FeaturedModelsTab(
                curated = uiState.arrangedCuratedModels,
                installedFileNames = uiState.installedModels.map { it.fileName }.toSet(),
                compatibilityProvider = { uiState.compatibilityFor(it, false) },
                onDownload = onDownloadCurated
            )
            2 -> HuggingFaceSearchTab(
                query = uiState.hfSearchQuery,
                isSearching = uiState.isSearchingHf,
                results = uiState.hfSearchResults,
                selectedRepo = uiState.selectedRepo,
                repoFiles = uiState.arrangedRepoFiles,
                isLoadingFiles = uiState.isLoadingRepoFiles,
                compatibilityProvider = { uiState.compatibilityFor(it, false) },
                onUpdateQuery = onUpdateSearchQuery,
                onSearch = onSearchHf,
                onInspectRepo = onInspectRepo,
                onClearSelectedRepo = onClearSelectedRepo,
                onDownloadFile = onDownloadHfFile
            )
        }
    }

    if (showTokenDialog) {
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = { Text("Hugging Face Access Token") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Optional. Needed only for gated repositories (such as official Meta Llama or Google Gemma repos). Stored privately on device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = tokenDraft,
                        onValueChange = { tokenDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("hf_...") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onSaveHfToken(tokenDraft)
                    showTokenDialog = false
                }) { Text("Save") }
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
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Display Name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        renamingModel?.let { onRenameModel(it.id, renameDraft) }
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

@Composable
private fun DownloadProgressCard(
    task: DownloadTaskState,
    onCancel: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = task.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cancel download", modifier = Modifier.size(16.dp))
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            if (task.isIndeterminate) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { task.progress }, modifier = Modifier.fillMaxWidth())
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (task.totalBytes > 0L) {
                    "${formatBytes(task.bytesDownloaded)} / ${formatBytes(task.totalBytes)} (${(task.progress * 100).toInt()}%)"
                } else {
                    "${formatBytes(task.bytesDownloaded)} transferred"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun InstalledModelsTab(
    models: List<LocalModel>,
    totalInstalledCount: Int,
    compatibilityProvider: (Long) -> ModelCompatibility,
    engineState: EngineState,
    onLoadModel: (LocalModel) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (LocalModel) -> Unit,
    onToggleProjector: (LocalModel) -> Unit,
    onTogglePin: (String) -> Unit,
    onMoveModel: (String, Int) -> Unit,
    onRequestRename: (LocalModel) -> Unit,
    onBrowseFeatured: () -> Unit
) {
    if (models.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                if (totalInstalledCount == 0) "No local GGUF models yet" else "No models match 'Runnable Only'",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (totalInstalledCount == 0) {
                    "Import a .gguf file from your device or download one from Featured / Hugging Face."
                } else {
                    "Disable 'Runnable Only' or pick a smaller quantized model."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (totalInstalledCount == 0) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = onBrowseFeatured) { Text("Browse Featured Models") }
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        itemsIndexed(models, key = { _, m -> m.id }) { index, model ->
            val isLoaded = (engineState as? EngineState.Ready)?.model?.id == model.id ||
                (engineState as? EngineState.Generating)?.model?.id == model.id
            val isLoading = (engineState as? EngineState.Loading)?.model?.id == model.id
            val compat = compatibilityProvider(model.sizeBytes)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isLoaded) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (model.isPinned) {
                                Icon(Icons.Rounded.Star, null, tint = StudioAmber, modifier = Modifier.size(16.dp))
                            }
                            Text(
                                text = model.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        AvailabilityChip(compat)
                    }

                    Text(
                        text = compat.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = availabilityColor(compat.availability)
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MetaBadge(formatBytes(model.sizeBytes))
                        model.quantization?.let { MetaBadge(it) }
                        MetaBadge(compat.speedTier)
                        if (model.mmprojPath != null) MetaBadge("Vision")
                    }

                    // Arrange / Pin / Rename action strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { onTogglePin(model.id) }, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    if (model.isPinned) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = "Pin",
                                    tint = if (model.isPinned) StudioAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { onMoveModel(model.id, -1) },
                                enabled = index > 0,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = { onMoveModel(model.id, +1) },
                                enabled = index < models.lastIndex,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { onRequestRename(model) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Rename", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { onToggleProjector(model) }, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    if (model.mmprojPath != null) Icons.Rounded.HideImage else Icons.Rounded.Image,
                                    contentDescription = if (model.mmprojPath != null) "Remove vision projector" else "Attach vision projector (mmproj)",
                                    tint = if (model.mmprojPath != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        IconButton(onClick = { onDeleteModel(model) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete model",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    when {
                        isLoading -> {
                            OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Loading...")
                            }
                        }
                        isLoaded -> {
                            OutlinedButton(onClick = onUnloadModel, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Unload")
                            }
                        }
                        else -> {
                            Button(onClick = { onLoadModel(model) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Load into Workbench")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeaturedModelsTab(
    curated: List<CuratedModel>,
    installedFileNames: Set<String>,
    compatibilityProvider: (Long) -> ModelCompatibility,
    onDownload: (CuratedModel) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(curated, key = { it.repoId + it.fileName }) { item ->
            val alreadyInstalled = item.fileName in installedFileNames
            val compat = compatibilityProvider(item.approxSizeBytes)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(item.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        AvailabilityChip(compat)
                    }
                    Text(compat.detail, style = MaterialTheme.typography.labelSmall, color = availabilityColor(compat.availability))
                    Text(item.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetaBadge(item.approxSizeLabel)
                        MetaBadge(item.quantization)
                        MetaBadge(compat.speedTier)
                    }
                    Button(
                        onClick = { onDownload(item) },
                        enabled = !alreadyInstalled,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (alreadyInstalled) "Already Installed" else "Download GGUF")
                    }
                }
            }
        }
    }
}

@Composable
private fun HuggingFaceSearchTab(
    query: String,
    isSearching: Boolean,
    results: List<HfModelRepo>,
    selectedRepo: HfModelRepo?,
    repoFiles: List<HfGgufFile>,
    isLoadingFiles: Boolean,
    compatibilityProvider: (Long) -> ModelCompatibility,
    onUpdateQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onInspectRepo: (HfModelRepo) -> Unit,
    onClearSelectedRepo: () -> Unit,
    onDownloadFile: (HfGgufFile) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (selectedRepo != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = onClearSelectedRepo) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to search")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(selectedRepo.repoId, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Select a quantized .gguf file to download", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (isLoadingFiles) {
                Row(modifier = Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(repoFiles, key = { it.fileName }) { file ->
                        val compat = compatibilityProvider(file.sizeBytes)
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(file.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(compat.detail, style = MaterialTheme.typography.labelSmall, color = availabilityColor(compat.availability))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        MetaBadge(formatBytes(file.sizeBytes))
                                        if (file.isProjector) MetaBadge("Vision projector") else file.quantization?.let { MetaBadge(it) }
                                        if (!file.isProjector) AvailabilityChip(compat)
                                    }
                                }
                                IconButton(onClick = { onDownloadFile(file) }) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Download ${file.fileName}", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = onUpdateQuery,
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search Hugging Face GGUF (qwen, gemma, llama)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() })
            )
            Button(onClick = onSearch, enabled = !isSearching) {
                if (isSearching) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Search, contentDescription = "Search")
            }
        }

        LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { it.repoId }) { repo ->
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { onInspectRepo(repo) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(repo.repoId, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text("Downloads: ${repo.downloads} • Likes: ${repo.likes}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaBadge(text: String) {
    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

private fun availabilityColor(availability: ModelAvailability) = when (availability) {
    ModelAvailability.RECOMMENDED -> StudioTeal
    ModelAvailability.TIGHT -> StudioAmber
    ModelAvailability.INSUFFICIENT_STORAGE, ModelAvailability.INSUFFICIENT_RAM -> StudioCoral
}

@Composable
private fun AvailabilityChip(compat: ModelCompatibility) {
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
