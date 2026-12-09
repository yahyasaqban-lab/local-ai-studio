package com.localaistudio.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.localaistudio.app.data.BuiltInGrammars
import com.localaistudio.app.data.DeviceSpecs
import com.localaistudio.app.data.RunSettings
import com.localaistudio.app.data.StructuredOutputMode
import com.localaistudio.app.data.formatBytes
import com.localaistudio.app.engine.EngineState
import kotlin.math.roundToInt

private val ContextOptions = listOf(2048, 4096, 8192, 16384)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunSettingsSheet(
    settings: RunSettings,
    deviceSpecs: DeviceSpecs,
    engineState: EngineState,
    onDismiss: () -> Unit,
    onApplySettings: (RunSettings) -> Unit,
    onResetDefaults: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var temperature by remember(settings) { mutableFloatStateOf(settings.temperature) }
    var topP by remember(settings) { mutableFloatStateOf(settings.topP) }
    var topK by remember(settings) { mutableIntStateOf(settings.topK) }
    var minP by remember(settings) { mutableFloatStateOf(settings.minP) }
    var repeatPenalty by remember(settings) { mutableFloatStateOf(settings.repeatPenalty) }
    var maxTokens by remember(settings) { mutableIntStateOf(settings.maxTokens) }
    var contextLength by remember(settings) { mutableIntStateOf(settings.contextLength) }
    var threads by remember(settings) { mutableIntStateOf(settings.threads) }
    var stopSeqText by remember(settings) {
        mutableStateOf(settings.stopSequences.joinToString(", "))
    }
    var structuredMode by remember(settings) { mutableStateOf(settings.structuredOutputMode) }
    var customGrammar by remember(settings) {
        mutableStateOf(settings.customGrammar.ifBlank { BuiltInGrammars.KEY_VALUE_LIST_GBNF })
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Run Settings", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = {
                    onResetDefaults()
                    onDismiss()
                }) {
                    Text("Reset Defaults")
                }
            }

            if (engineState is EngineState.Ready) {
                val info = engineState.info
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = engineState.model.name,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${info.description.ifBlank { "GGUF model" }} • ${formatBytes(info.sizeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "llama.cpp ${info.llamaVersion} • Train ctx: ${info.trainContext} • Template: ${if (info.hasChatTemplate) "embedded" else "ChatML fallback"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SettingSlider(
                label = "Temperature",
                valueLabel = String.format("%.2f", temperature),
                value = temperature,
                range = 0f..2f,
                onValueChange = { temperature = (it * 20).roundToInt() / 20f }
            )

            SettingSlider(
                label = "Top-P",
                valueLabel = String.format("%.2f", topP),
                value = topP,
                range = 0.05f..1f,
                onValueChange = { topP = (it * 20).roundToInt() / 20f }
            )

            SettingSlider(
                label = "Top-K",
                valueLabel = if (topK == 0) "Off" else "$topK",
                value = topK.toFloat(),
                range = 0f..100f,
                onValueChange = { topK = it.roundToInt() }
            )

            SettingSlider(
                label = "Min-P",
                valueLabel = String.format("%.2f", minP),
                value = minP,
                range = 0f..0.5f,
                onValueChange = { minP = (it * 20).roundToInt() / 20f }
            )

            SettingSlider(
                label = "Repeat Penalty",
                valueLabel = String.format("%.2f", repeatPenalty),
                value = repeatPenalty,
                range = 1.0f..1.5f,
                onValueChange = { repeatPenalty = (it * 20).roundToInt() / 20f }
            )

            SettingSlider(
                label = "Max Output Tokens",
                valueLabel = "$maxTokens",
                value = maxTokens.toFloat(),
                range = 128f..4096f,
                onValueChange = { maxTokens = ((it / 64f).roundToInt() * 64).coerceIn(128, 4096) }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Structured Output (Grammar-constrained decoding)
            Text(
                text = "Structured Output (GBNF Grammar)",
                style = MaterialTheme.typography.titleSmall
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = structuredMode == StructuredOutputMode.NONE,
                    onClick = { structuredMode = StructuredOutputMode.NONE },
                    label = { Text("Off") }
                )
                FilterChip(
                    selected = structuredMode == StructuredOutputMode.JSON_OBJECT,
                    onClick = { structuredMode = StructuredOutputMode.JSON_OBJECT },
                    label = { Text("JSON Object") }
                )
                FilterChip(
                    selected = structuredMode == StructuredOutputMode.CUSTOM_GBNF,
                    onClick = { structuredMode = StructuredOutputMode.CUSTOM_GBNF },
                    label = { Text("Custom GBNF") }
                )
            }

            if (structuredMode == StructuredOutputMode.JSON_OBJECT) {
                Text(
                    text = "Forces valid RFC-8259 JSON object output at the sampler level.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            if (structuredMode == StructuredOutputMode.CUSTOM_GBNF) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(
                        onClick = { customGrammar = BuiltInGrammars.JSON_OBJECT_GBNF },
                        label = { Text("JSON", style = MaterialTheme.typography.labelSmall) }
                    )
                    AssistChip(
                        onClick = { customGrammar = BuiltInGrammars.KEY_VALUE_LIST_GBNF },
                        label = { Text("Key: Value", style = MaterialTheme.typography.labelSmall) }
                    )
                    AssistChip(
                        onClick = { customGrammar = BuiltInGrammars.YES_NO_GBNF },
                        label = { Text("Yes/No", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                OutlinedTextField(
                    value = customGrammar,
                    onValueChange = { customGrammar = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 7,
                    label = { Text("GBNF Grammar (must define root ::= ...)") },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = "Context Window (reloads model if changed)",
                style = MaterialTheme.typography.titleSmall
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ContextOptions.forEach { ctx ->
                    FilterChip(
                        selected = contextLength == ctx,
                        onClick = { contextLength = ctx },
                        label = { Text("${ctx / 1024}K") }
                    )
                }
            }

            SettingSlider(
                label = "CPU Threads (device has ${deviceSpecs.cpuCores} cores)",
                valueLabel = "$threads",
                value = threads.toFloat(),
                range = 1f..deviceSpecs.cpuCores.coerceAtLeast(2).toFloat(),
                onValueChange = { threads = it.roundToInt().coerceAtLeast(1) }
            )

            OutlinedTextField(
                value = stopSeqText,
                onValueChange = { stopSeqText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Stop Sequences (comma-separated)") },
                placeholder = { Text("e.g. END, ###") },
                singleLine = true
            )

            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = {
                    val stops = stopSeqText
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    onApplySettings(
                        settings.copy(
                            temperature = temperature,
                            topP = topP,
                            topK = topK,
                            minP = minP,
                            repeatPenalty = repeatPenalty,
                            maxTokens = maxTokens,
                            contextLength = contextLength,
                            threads = threads,
                            stopSequences = stops,
                            structuredOutputMode = structuredMode,
                            customGrammar = customGrammar
                        )
                    )
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Apply Settings")
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SettingSlider(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range
        )
    }
}
