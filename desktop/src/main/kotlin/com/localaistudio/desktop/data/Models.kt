package com.localaistudio.desktop.data
import com.localaistudio.agents.GenerationMetrics

import com.sun.management.OperatingSystemMXBean
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.lang.management.ManagementFactory
import java.util.UUID

@Serializable
enum class ChatRole(val apiValue: String) {
    SYSTEM("system"),
    USER("user"),
    ASSISTANT("assistant")
}

@Serializable
enum class StructuredOutputMode {
    NONE,
    JSON_OBJECT,
    CUSTOM_GBNF
}

object BuiltInGrammars {
    val JSON_OBJECT_GBNF: String = """
        root   ::= object
        value  ::= object | array | string | number | ("true" | "false" | "null") ws

        object ::=
          "{" ws (
                    string ":" ws value
            ("," ws string ":" ws value)*
          )? "}" ws

        array  ::=
          "[" ws (
                    value
            ("," ws value)*
          )? "]" ws

        string ::=
          "\"" (
            [^"\\\x7F\x00-\x1F] |
            "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4})
          )* "\"" ws

        number ::= ("-"? ([0-9] | [1-9] [0-9]{0,15})) ("." [0-9]+)? ([eE] [-+]? [0-9] [1-9]{0,15})? ws
        ws ::= | " " | "\n" [ \t]{0,20}
    """.trimIndent()

    val KEY_VALUE_LIST_GBNF: String = """
        root ::= line+
        line ::= key ": " value "\n"
        key  ::= [A-Za-z][A-Za-z0-9 _-]{1,30}
        value ::= [^\n]{1,160}
    """.trimIndent()

    val YES_NO_GBNF: String = """
        root ::= ("yes" | "no")
    """.trimIndent()
}

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val metrics: GenerationMetrics? = null,
    /** Absolute paths of attached images (copied into the app's attachments folder). */
    val images: List<String> = emptyList()
)

@Serializable
data class RunSettings(
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val maxTokens: Int = 2048,
    val contextLength: Int = 8192,
    val threads: Int = defaultCpuThreads(),
    val gpuLayers: Int = defaultGpuLayers(),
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
    val systemInstruction: String = "You are a helpful, concise AI assistant running locally on desktop hardware.",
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

enum class RamFit { COMFORTABLE, TIGHT, TOO_LARGE }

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

data class HostSpecs(
    val osName: String,
    val arch: String,
    val totalRamBytes: Long,
    val freeRamBytes: Long,
    val cpuCores: Int,
    val freeStorageBytes: Long
) {
    fun effectiveRamBytes(overrideGb: Int?): Long =
        overrideGb?.let { it.toLong() * 1024L * 1024L * 1024L } ?: totalRamBytes

    fun evaluateCompatibility(
        modelBytes: Long,
        contextLength: Int = 4096,
        alreadyInstalled: Boolean = true,
        ramOverrideGb: Int? = null
    ): ModelCompatibility {
        val targetRam = effectiveRamBytes(ramOverrideGb)
        // Estimate weights + runtime overhead (~1.20x) + KV cache scaling with context
        val kvEstimate = (contextLength.toLong() * 96L * 1024L)
        val estimatedRam = (modelBytes * 1.20).toLong() + kvEstimate
        val speedTier = when {
            modelBytes <= 1_500_000_000L -> "Very Fast"
            modelBytes <= 3_200_000_000L -> "Fast"
            modelBytes <= 6_500_000_000L -> "Balanced"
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
            estimatedRam <= (targetRam * 0.58).toLong() -> ModelAvailability.RECOMMENDED
            estimatedRam <= (targetRam * 0.80).toLong() -> ModelAvailability.TIGHT
            else -> ModelAvailability.INSUFFICIENT_RAM
        }

        val detail = when (availability) {
            ModelAvailability.RECOMMENDED ->
                "Est. ${formatBytes(estimatedRam)} RAM • $speedTier on ${formatBytes(targetRam)}"
            ModelAvailability.TIGHT ->
                "Est. ${formatBytes(estimatedRam)} RAM • Close heavy apps or lower ctx"
            ModelAvailability.INSUFFICIENT_RAM ->
                "Est. ${formatBytes(estimatedRam)} RAM • Exceeds ${formatBytes(targetRam)} limit"
            ModelAvailability.INSUFFICIENT_STORAGE ->
                "Insufficient free disk space"
        }

        return ModelCompatibility(
            availability = availability,
            estimatedRamBytes = estimatedRam,
            speedTier = speedTier,
            detail = detail
        )
    }

    fun estimateFit(modelBytes: Long): RamFit {
        return when (evaluateCompatibility(modelBytes).availability) {
            ModelAvailability.RECOMMENDED -> RamFit.COMFORTABLE
            ModelAvailability.TIGHT -> RamFit.TIGHT
            else -> RamFit.TOO_LARGE
        }
    }
}

data class HfModelRepo(
    val repoId: String,
    val downloads: Long,
    val likes: Int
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
    val bytesDownloaded: Long,
    val totalBytes: Long
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

object SessionExporter {
    private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

    fun toMarkdown(session: ChatSession): String = buildString {
        appendLine("# ${session.title}")
        appendLine()
        if (session.systemInstruction.isNotBlank()) {
            appendLine("## System Instructions")
            appendLine()
            appendLine(session.systemInstruction.trim())
            appendLine()
        }
        appendLine("## Conversation")
        appendLine()
        session.messages.forEach { msg ->
            appendLine(if (msg.role == ChatRole.USER) "### User" else "### Model")
            appendLine()
            appendLine(msg.content)
            appendLine()
        }
    }.trim()

    fun toJson(session: ChatSession): String = prettyJson.encodeToString(session)
}

fun isMacOs(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("mac")
fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

fun defaultCpuThreads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 12)
fun defaultGpuLayers(): Int = if (isMacOs()) -1 else 0

fun queryHostSpecs(storageDir: File): HostSpecs {
    val osBean = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
    val totalRam = osBean?.totalMemorySize ?: (8L * 1024 * 1024 * 1024)
    val freeRam = osBean?.freeMemorySize ?: (4L * 1024 * 1024 * 1024)
    return HostSpecs(
        osName = System.getProperty("os.name").orEmpty(),
        arch = System.getProperty("os.arch").orEmpty(),
        totalRamBytes = totalRam,
        freeRamBytes = freeRam,
        cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
        freeStorageBytes = storageDir.usableSpace
    )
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
