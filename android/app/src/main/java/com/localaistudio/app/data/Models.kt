package com.localaistudio.app.data
import com.localaistudio.agents.GenerationMetrics

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ChatRole(val apiValue: String) {
    SYSTEM("system"),
    USER("user"),
    ASSISTANT("assistant")
}

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val metrics: GenerationMetrics? = null,
    /** Absolute paths of attached images (copied into app storage). */
    val images: List<String> = emptyList()
)

@Serializable
enum class StructuredOutputMode {
    NONE,
    JSON_OBJECT,
    CUSTOM_GBNF
}

@Serializable
data class RunSettings(
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val maxTokens: Int = 1024,
    val contextLength: Int = 4096,
    val threads: Int = 4,
    val seed: Int = -1,
    val stopSequences: List<String> = emptyList(),
    val structuredOutputMode: StructuredOutputMode = StructuredOutputMode.NONE,
    val customGrammar: String = ""
) {
    fun resolveGrammarGbnf(): String = when (structuredOutputMode) {
        StructuredOutputMode.NONE -> ""
        StructuredOutputMode.JSON_OBJECT -> BuiltInGrammars.JSON_OBJECT_GBNF
        StructuredOutputMode.CUSTOM_GBNF -> customGrammar.trim()
    }
}

@Serializable
data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "Untitled Prompt",
    val systemInstruction: String = "You are a helpful, concise AI assistant running locally on an Android device.",
    val messages: List<ChatMessage> = emptyList(),
    val settings: RunSettings = RunSettings(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
enum class ModelSource {
    HUGGING_FACE,
    LOCAL_IMPORT
}

@Serializable
data class LocalModel(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val source: ModelSource,
    val repoId: String? = null,
    val quantization: String? = null,
    val addedAtMs: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false,
    val sortIndex: Int = 0,
    /** Vision projector (mmproj GGUF) that gives this model image input, if any. */
    val mmprojPath: String? = null
)

/** Vision projector files ship next to models as `mmproj-*.gguf`; they are not chat models. */
fun isProjectorFileName(name: String): Boolean = name.contains("mmproj", ignoreCase = true)

@Serializable
data class NativeModelInfo(
    val description: String = "",
    val sizeBytes: Long = 0L,
    val paramCount: Long = 0L,
    val trainContext: Int = 0,
    val activeContext: Int = 0,
    val hasChatTemplate: Boolean = false,
    val supportsVision: Boolean = false,
    val llamaVersion: String = ""
)

enum class RamFit {
    COMFORTABLE,
    TIGHT,
    TOO_LARGE
}

enum class ModelAvailability(val label: String, val rank: Int) {
    RECOMMENDED("Ready to Run", 0),
    TIGHT("Tight RAM", 1),
    INSUFFICIENT_STORAGE("Low Disk", 2),
    INSUFFICIENT_RAM("Exceeds RAM", 3)
}

enum class ModelSortOrder(val label: String) {
    CUSTOM("My Order"),
    BEST_FIT("Best for Device"),
    SMALLEST("Smallest"),
    LARGEST("Largest"),
    NAME("Name A–Z")
}

data class ModelCompatibility(
    val availability: ModelAvailability,
    val estimatedRamBytes: Long,
    val speedTier: String,
    val detail: String
) {
    val isRunnable: Boolean
        get() = availability == ModelAvailability.RECOMMENDED || availability == ModelAvailability.TIGHT
}

data class DeviceSpecs(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val cpuCores: Int,
    val freeStorageBytes: Long
) {
    val recommendedThreads: Int
        get() = (cpuCores / 2).coerceIn(2, 6)

    fun effectiveRamBytes(overrideGb: Int?): Long =
        overrideGb?.let { it.toLong() * 1024L * 1024L * 1024L } ?: totalRamBytes

    fun evaluateCompatibility(
        modelBytes: Long,
        contextLength: Int = 4096,
        alreadyInstalled: Boolean = true,
        ramOverrideGb: Int? = null
    ): ModelCompatibility {
        val targetRam = effectiveRamBytes(ramOverrideGb)
        val kvEstimate = (contextLength.toLong() * 80L * 1024L)
        val estimatedRam = (modelBytes * 1.25).toLong() + kvEstimate
        val speedTier = when {
            modelBytes <= 1_000_000_000L -> "Very Fast"
            modelBytes <= 2_200_000_000L -> "Fast"
            modelBytes <= 4_500_000_000L -> "Balanced"
            else -> "Heavy"
        }

        if (!alreadyInstalled && ramOverrideGb == null && freeStorageBytes > 0L && modelBytes > (freeStorageBytes * 0.90).toLong()) {
            return ModelCompatibility(
                availability = ModelAvailability.INSUFFICIENT_STORAGE,
                estimatedRamBytes = estimatedRam,
                speedTier = speedTier,
                detail = "Needs ${formatBytes(modelBytes)} disk • Only ${formatBytes(freeStorageBytes)} free"
            )
        }

        val availability = when {
            estimatedRam <= (targetRam * 0.50).toLong() -> ModelAvailability.RECOMMENDED
            estimatedRam <= (targetRam * 0.72).toLong() -> ModelAvailability.TIGHT
            else -> ModelAvailability.INSUFFICIENT_RAM
        }

        val detail = when (availability) {
            ModelAvailability.RECOMMENDED -> "Est. ${formatBytes(estimatedRam)} RAM • $speedTier on ${formatBytes(targetRam)}"
            ModelAvailability.TIGHT -> "Est. ${formatBytes(estimatedRam)} RAM • Close background apps or use 2K ctx"
            ModelAvailability.INSUFFICIENT_RAM -> "Est. ${formatBytes(estimatedRam)} RAM • Exceeds ${formatBytes(targetRam)} limit"
            ModelAvailability.INSUFFICIENT_STORAGE -> "Insufficient free storage"
        }

        return ModelCompatibility(availability, estimatedRam, speedTier, detail)
    }

    fun estimateFit(modelBytes: Long): RamFit {
        // Rule of thumb: GGUF weights + KV cache + Android overhead (~1.35x model size)
        val estimatedRequired = (modelBytes * 1.35).toLong()
        return when {
            estimatedRequired <= totalRamBytes * 0.50 -> RamFit.COMFORTABLE
            estimatedRequired <= totalRamBytes * 0.72 -> RamFit.TIGHT
            else -> RamFit.TOO_LARGE
        }
    }
}

data class HfModelRepo(
    val repoId: String,
    val author: String,
    val downloads: Long,
    val likes: Int,
    val tags: List<String>
)

data class HfGgufFile(
    val repoId: String,
    val fileName: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val quantization: String?
) {
    val isProjector: Boolean get() = isProjectorFileName(fileName)
}

data class CuratedModel(
    val displayName: String,
    val repoId: String,
    val fileName: String,
    val approxSizeLabel: String,
    val approxSizeBytes: Long,
    val quantization: String,
    val summary: String,
    val minRamGb: Int
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repoId/resolve/main/$fileName?download=true"
}

data class DownloadTaskState(
    val taskId: String,
    val displayName: String,
    val repoId: String,
    val fileName: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val isIndeterminate: Boolean = totalBytes <= 0L,
    val error: String? = null
) {
    val progress: Float
        get() = if (totalBytes > 0L) {
            (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun extractQuantizationTag(fileName: String): String? {
    val regex = Regex("""(?i)(IQ[1-4]_[A-Z0-9_]+|Q[2-8]_[0-9A-Z_]+|F16|BF16|FP16)""")
    return regex.find(fileName)?.value?.uppercase()
}
