package com.localaistudio.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Pre-keyring plaintext secrets file; read once for migration, then deleted. */
@Serializable
private data class LegacySecretsStore(val huggingFaceToken: String = "")

class DesktopRepository(
    private val secrets: SecretStore = KeyringSecretStore.createOrNull() ?: InMemorySecretStore()
) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val appDataDir: File = resolveAppDataDir().apply { mkdirs() }
    val modelsDir: File = File(appDataDir, "models").apply { mkdirs() }

    private val modelsIndexFile = File(appDataDir, "models_index.json")
    private val sessionsFile = File(appDataDir, "sessions.json")
    private val legacySecretsFile = File(appDataDir, "studio_secrets.json")
    private val agentSettingsFile = File(appDataDir, "agent_settings.json")

    /** False when no OS keyring was found and secrets are kept for this session only. */
    val secretsPersistent: Boolean get() = secrets.isPersistent

    suspend fun loadModels(): List<LocalModel> = withContext(Dispatchers.IO) {
        val saved = readJsonOrDefault<List<LocalModel>>(modelsIndexFile) { emptyList() }
        val existing = saved
            .filter { File(it.filePath).exists() && File(it.filePath).length() > 0 }
            .filterNot { isProjectorFileName(it.fileName) }
            .map { m -> if (m.mmprojPath != null && !File(m.mmprojPath).exists()) m.copy(mmprojPath = null) else m }
        val knownPaths = existing.map { it.filePath }.toSet()

        val discovered = modelsDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("gguf", ignoreCase = true) && it.absolutePath !in knownPaths }
            ?.filterNot { isProjectorFileName(it.name) }
            ?.filter { hasValidGgufHeader(it) }
            ?.map { file ->
                LocalModel(
                    name = file.nameWithoutExtension,
                    fileName = file.name,
                    filePath = file.absolutePath,
                    sizeBytes = file.length(),
                    source = ModelSource.LOCAL_IMPORT,
                    quantization = extractQuantizationTag(file.name)
                )
            }
            ?: emptyList()

        val merged = (existing + discovered).sortedWith(
            compareByDescending<LocalModel> { it.isPinned }
                .thenBy { it.sortIndex }
                .thenByDescending { it.addedAtMs }
        )
        if (merged.size != saved.size || discovered.isNotEmpty()) {
            saveModels(merged)
        }
        merged
    }

    suspend fun saveModels(models: List<LocalModel>) = withContext(Dispatchers.IO) {
        writeJsonAtomic(modelsIndexFile, models)
    }

    suspend fun registerModel(model: LocalModel): List<LocalModel> = withContext(Dispatchers.IO) {
        val current = loadModels().filterNot { it.filePath == model.filePath }
        val updated = listOf(model) + current
        saveModels(updated)
        updated
    }

    suspend fun importLocalFile(sourceFile: File): LocalModel = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            throw IOException("File does not exist: ${sourceFile.absolutePath}")
        }
        if (!sourceFile.extension.equals("gguf", ignoreCase = true)) {
            throw IOException("Selected file must end with .gguf")
        }
        if (!hasValidGgufHeader(sourceFile)) {
            throw IOException("Invalid GGUF file: missing GGUF magic header.")
        }
        val model = LocalModel(
            name = sourceFile.nameWithoutExtension,
            fileName = sourceFile.name,
            filePath = sourceFile.canonicalPath,
            sizeBytes = sourceFile.length(),
            source = ModelSource.LOCAL_IMPORT,
            quantization = extractQuantizationTag(sourceFile.name)
        )
        registerModel(model)
        model
    }

    /** Folder for images attached to chat messages. */
    val attachmentsDir: File = File(appDataDir, "attachments").apply { mkdirs() }

    /**
     * Copies an image into the attachments folder so the conversation keeps working if the
     * original moves. Accepts PNG, JPEG, BMP and GIF up to 20 MB.
     */
    suspend fun saveAttachment(source: File): File = withContext(Dispatchers.IO) {
        val ext = source.extension.lowercase()
        require(ext in setOf("png", "jpg", "jpeg", "bmp", "gif")) { "Unsupported image type: .$ext (use PNG, JPEG, BMP or GIF)" }
        require(source.length() in 1..(20L * 1024 * 1024)) { "Image must be under 20 MB" }
        val target = File(attachmentsDir, "${java.util.UUID.randomUUID()}.$ext")
        source.copyTo(target)
        target
    }

    /** Links a vision projector to one model. Pass null to remove it. */
    suspend fun setModelProjector(modelId: String, projectorPath: String?): List<LocalModel> = withContext(Dispatchers.IO) {
        if (projectorPath != null) {
            val f = File(projectorPath)
            require(f.isFile && hasValidGgufHeader(f)) { "Not a valid GGUF projector file" }
        }
        val updated = loadModels().map { if (it.id == modelId) it.copy(mmprojPath = projectorPath) else it }
        saveModels(updated)
        updated
    }

    /**
     * After a projector download (which arrives registered like a model), drops it from the
     * model list and links it to every installed model from the same repo.
     * Returns how many models were linked.
     */
    suspend fun linkDownloadedProjector(projector: LocalModel): Int = withContext(Dispatchers.IO) {
        val all = loadModels()
        var linked = 0
        val updated = all.map {
            if (projector.repoId != null && it.repoId == projector.repoId && it.mmprojPath == null) {
                linked++
                it.copy(mmprojPath = projector.filePath)
            } else it
        }
        saveModels(updated)
        linked
    }

    suspend fun deleteModel(model: LocalModel): List<LocalModel> = withContext(Dispatchers.IO) {
        val file = File(model.filePath)
        // Only delete physical weights we downloaded into our app-managed modelsDir
        if (file.canonicalPath.startsWith(modelsDir.canonicalPath) && file.exists()) {
            file.delete()
        }
        val updated = loadModels().filterNot { it.id == model.id }
        saveModels(updated)
        updated
    }

    suspend fun loadSessions(): List<ChatSession> = withContext(Dispatchers.IO) {
        val loaded = readJsonOrDefault<List<ChatSession>>(sessionsFile) { emptyList() }
        if (loaded.isEmpty()) {
            val initial = listOf(ChatSession(title = "New Prompt"))
            saveSessions(initial)
            initial
        } else {
            loaded.sortedByDescending { it.updatedAtMs }
        }
    }

    suspend fun saveSessions(sessions: List<ChatSession>) = withContext(Dispatchers.IO) {
        writeJsonAtomic(sessionsFile, sessions)
    }

    suspend fun loadHuggingFaceToken(): String = withContext(Dispatchers.IO) {
        migrateLegacySecrets()
        secrets.get(SecretKeys.HUGGING_FACE)
    }

    suspend fun saveHuggingFaceToken(token: String) = withContext(Dispatchers.IO) {
        secrets.put(SecretKeys.HUGGING_FACE, token)
    }

    suspend fun loadSecret(key: String): String = withContext(Dispatchers.IO) { secrets.get(key) }

    suspend fun saveSecret(key: String, value: String) = withContext(Dispatchers.IO) { secrets.put(key, value) }

    suspend fun loadAgentSettings(): AgentSettings = withContext(Dispatchers.IO) {
        readJsonOrDefault(agentSettingsFile) { AgentSettings() }
    }

    suspend fun saveAgentSettings(settings: AgentSettings) = withContext(Dispatchers.IO) {
        writeJsonAtomic(agentSettingsFile, settings)
    }

    /**
     * Moves a plaintext Hugging Face token from the old secrets file into the keyring.
     * The file is deleted only when the keyring persists the token; without a keyring
     * it is left in place so the token isn't lost.
     */
    private fun migrateLegacySecrets() {
        if (!legacySecretsFile.exists()) return
        val legacy = readJsonOrDefault(legacySecretsFile) { LegacySecretsStore() }.huggingFaceToken.trim()
        if (legacy.isNotEmpty() && secrets.get(SecretKeys.HUGGING_FACE).isBlank()) {
            secrets.put(SecretKeys.HUGGING_FACE, legacy)
        }
        if (secrets.isPersistent && (legacy.isEmpty() || secrets.get(SecretKeys.HUGGING_FACE).isNotBlank())) {
            legacySecretsFile.delete()
        }
    }

    fun sanitizeFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return cleaned.ifBlank { "model.gguf" }.removePrefix(".")
    }

    fun hasValidGgufHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                magic[0] == 'G'.code.toByte() &&
                    magic[1] == 'G'.code.toByte() &&
                    magic[2] == 'U'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveAppDataDir(): File {
        val home = System.getProperty("user.home")
        return when {
            isMacOs() -> File(home, "Library/Application Support/LocalAIStudio")
            isWindows() -> {
                val localAppData = System.getenv("LOCALAPPDATA")
                if (!localAppData.isNullOrBlank()) File(localAppData, "LocalAIStudio")
                else File(home, "AppData/Local/LocalAIStudio")
            }
            else -> File(home, ".local/share/local-ai-studio")
        }
    }

    private inline fun <reified T> readJsonOrDefault(file: File, defaultProvider: () -> T): T {
        if (!file.exists()) return defaultProvider()
        return try {
            json.decodeFromString<T>(file.readText())
        } catch (_: Exception) {
            defaultProvider()
        }
    }

    private inline fun <reified T> writeJsonAtomic(target: File, data: T) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(json.encodeToString(data))
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }
}
