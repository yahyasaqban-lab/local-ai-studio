package com.localaistudio.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localaistudio.app.data.CuratedModel
import com.localaistudio.app.data.DeviceSpecs
import com.localaistudio.app.data.DownloadTaskState
import com.localaistudio.app.data.HfGgufFile
import com.localaistudio.app.data.HfModelRepo
import com.localaistudio.app.data.LocalModel
import com.localaistudio.app.data.RamFit
import com.localaistudio.app.data.formatBytes
import com.localaistudio.app.engine.EngineState
import com.localaistudio.app.ui.theme.StudioAmber
import com.localaistudio.app.ui.theme.StudioCoral
import com.localaistudio.app.ui.theme.StudioTeal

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
    onSaveHfToken: (String) -> Unit
) {
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var tokenDraft by remember(uiState.hfToken) { mutableStateOf(uiState.hfToken) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            onImportLocalModel(uri)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Hardware telemetry & Quick Import bar
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
            }
        }

        // Active download / import progress cards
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
            "Installed (${uiState.installedModels.size})",
            "Featured",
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
                models = uiState.installedModels,
                deviceSpecs = uiState.deviceSpecs,
                engineState = engineState,
                onLoadModel = onLoadModel,
                onUnloadModel = onUnloadModel,
                onDeleteModel = onDeleteModel,
                onBrowseFeatured = { selectedSubTab = 1 }
            )
            1 -> FeaturedModelsTab(
                curated = uiState.curatedModels,
                installedFileNames = uiState.installedModels.map { it.fileName }.toSet(),
                deviceSpecs = uiState.deviceSpecs,
                onDownload = onDownloadCurated
            )
            2 -> HuggingFaceSearchTab(
                query = uiState.hfSearchQuery,
                isSearching = uiState.isSearchingHf,
                results = uiState.hfSearchResults,
                selectedRepo = uiState.selectedRepo,
                repoFiles = uiState.selectedRepoFiles,
                isLoadingFiles = uiState.isLoadingRepoFiles,
                deviceSpecs = uiState.deviceSpecs,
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
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTokenDialog = false }) {
                    Text("Cancel")
                }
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
                LinearProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier.fillMaxWidth()
                )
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
    deviceSpecs: DeviceSpecs,
    engineState: EngineState,
    onLoadModel: (LocalModel) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (LocalModel) -> Unit,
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
            Text("No local GGUF models yet", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Import a .gguf file from your device or download one from Featured / Hugging Face.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onBrowseFeatured) {
                Text("Browse Featured Models")
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(models, key = { it.id }) { model ->
            val isLoaded = (engineState as? EngineState.Ready)?.model?.id == model.id ||
                (engineState as? EngineState.Generating)?.model?.id == model.id
            val isLoading = (engineState as? EngineState.Loading)?.model?.id == model.id
            val fit = deviceSpecs.estimateFit(model.sizeBytes)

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
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = model.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        RamFitChip(fit = fit)
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MetaBadge(formatBytes(model.sizeBytes))
                        model.quantization?.let { MetaBadge(it) }
                        MetaBadge(if (model.repoId != null) "Hugging Face" else "Local File")
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when {
                            isLoading -> {
                                OutlinedButton(
                                    onClick = {},
                                    enabled = false,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Loading...")
                                }
                            }
                            isLoaded -> {
                                OutlinedButton(
                                    onClick = onUnloadModel,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Unload")
                                }
                            }
                            else -> {
                                Button(
                                    onClick = { onLoadModel(model) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Load into Workbench")
                                }
                            }
                        }

                        IconButton(onClick = { onDeleteModel(model) }) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete model",
                                tint = MaterialTheme.colorScheme.error
                            )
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
    deviceSpecs: DeviceSpecs,
    onDownload: (CuratedModel) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(curated, key = { it.repoId + it.fileName }) { item ->
            val alreadyInstalled = item.fileName in installedFileNames
            val fit = deviceSpecs.estimateFit(item.approxSizeBytes)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        RamFitChip(fit = fit)
                    }
                    Text(
                        text = item.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetaBadge(item.approxSizeLabel)
                        MetaBadge(item.quantization)
                        MetaBadge("${item.minRamGb}GB+ RAM")
                    }
                    Text(
                        text = item.repoId,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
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
    deviceSpecs: DeviceSpecs,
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = onClearSelectedRepo) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to search")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedRepo.repoId,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Select a quantized .gguf file to download",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isLoadingFiles) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(repoFiles, key = { it.fileName }) { file ->
                        val fit = deviceSpecs.estimateFit(file.sizeBytes)
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.fileName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        MetaBadge(formatBytes(file.sizeBytes))
                                        file.quantization?.let { MetaBadge(it) }
                                        RamFitChip(fit = fit)
                                    }
                                }
                                IconButton(onClick = { onDownloadFile(file) }) {
                                    Icon(
                                        Icons.Rounded.Download,
                                        contentDescription = "Download ${file.fileName}",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        // Search box
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onUpdateQuery,
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search Hugging Face GGUF (e.g. qwen, gemma, llama)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() })
            )
            Button(
                onClick = onSearch,
                enabled = !isSearching
            ) {
                if (isSearching) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Search, contentDescription = "Search")
                }
            }
        }

        if (results.isEmpty() && !isSearching) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Search any public GGUF repository on Hugging Face Hub.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(results, key = { it.repoId }) { repo ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onInspectRepo(repo) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = repo.repoId,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Downloads: ${repo.downloads} • Likes: ${repo.likes}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun RamFitChip(fit: RamFit) {
    val (label, color) = when (fit) {
        RamFit.COMFORTABLE -> "Fits RAM" to StudioTeal
        RamFit.TIGHT -> "Tight RAM" to StudioAmber
        RamFit.TOO_LARGE -> "May OOM" to StudioCoral
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
