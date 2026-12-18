package com.localaistudio.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** Pre-vault plaintext secrets file; read once for migration, then deleted. */
@Serializable
private data class LegacySecretsStore(
    val huggingFaceToken: String = ""
)

class StudioRepository(
    private val context: Context,
    cipher: SecretCipher = AndroidKeystoreCipher()
) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    private val modelsIndexFile: File
        get() = File(context.filesDir, "models_index.json")

    private val sessionsFile: File
        get() = File(context.filesDir, "sessions.json")

    private val legacySecretsFile: File
        get() = File(context.filesDir, "studio_secrets.json")

    private val agentSettingsFile: File
        get() = File(context.filesDir, "agent_settings.json")

    private val vault = SecretVault(File(context.filesDir, "secure_secrets.json"), cipher)

    suspend fun loadModels(): List<LocalModel> = withContext(Dispatchers.IO) {
        val saved = readJsonOrDefault<List<LocalModel>>(modelsIndexFile) { emptyList() }
        val existing = saved
            .filter { File(it.filePath).exists() && File(it.filePath).length() > 0 }
            .filterNot { isProjectorFileName(it.fileName) }
            .map { m -> if (m.mmprojPath != null && !File(m.mmprojPath).exists()) m.copy(mmprojPath = null) else m }

        // Discover any .gguf files placed manually into app-private modelsDir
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

    /** Folder for images attached to chat messages. */
    val attachmentsDir: File
        get() = File(context.filesDir, "attachments").apply { mkdirs() }

    /** Copies a picked image into app storage (up to 20 MB) and returns the saved file. */
    suspend fun saveAttachment(uri: Uri): File = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val ext = when (mime) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            else -> throw IOException("Unsupported image type ($mime). Use PNG, JPEG, BMP or GIF.")
        }
        val target = File(attachmentsDir, "${java.util.UUID.randomUUID()}.$ext")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                val copied = input.copyTo(output)
                if (copied > 20L * 1024 * 1024) {
                    target.delete()
                    throw IOException("Image must be under 20 MB")
                }
            }
        } ?: throw IOException("Unable to open the selected image.")
        target
    }

    /** Imports an mmproj GGUF via the file picker and links it to [modelId]. */
    suspend fun importProjector(modelId: String, uri: Uri): List<LocalModel> = withContext(Dispatchers.IO) {
        val (displayName, _) = queryDocumentMeta(uri)
        val safeName = sanitizeModelFileName(displayName).let { if (isProjectorFileName(it)) it else "mmproj-$it" }
        val target = uniqueTargetFile(modelsDir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { input.copyTo(it) }
        } ?: throw IOException("Unable to open the selected file.")
        if (!hasValidGgufHeader(target)) {
            target.delete()
            throw IOException("Not a valid GGUF projector file.")
        }
        setModelProjector(modelId, target.absolutePath)
    }

    /** Links a vision projector to one model. Pass null to remove it. */
    suspend fun setModelProjector(modelId: String, projectorPath: String?): List<LocalModel> = withContext(Dispatchers.IO) {
        val updated = loadModels().map { if (it.id == modelId) it.copy(mmprojPath = projectorPath) else it }
        saveModels(updated)
        updated
    }

    /**
     * After a projector download (which arrives registered like a model), links it to every
     * installed model from the same repo. Returns how many models were linked.
     */
    suspend fun linkDownloadedProjector(projector: LocalModel): Int = withContext(Dispatchers.IO) {
        var linked = 0
        val updated = loadModels().map {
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
        // Only delete files inside our app-private models directory
        if (file.canonicalPath.startsWith(modelsDir.canonicalPath) && file.exists()) {
            file.delete()
        }
        val updated = loadModels().filterNot { it.id == model.id }
        saveModels(updated)
        updated
    }

    suspend fun importLocalGguf(
        uri: Uri,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): LocalModel = withContext(Dispatchers.IO) {
        val (displayName, reportedSize) = queryDocumentMeta(uri)
        val safeName = sanitizeModelFileName(displayName)
        if (!safeName.endsWith(".gguf", ignoreCase = true)) {
            throw IOException("Selected file must have a .gguf extension (got: $safeName)")
        }

        val targetFile = uniqueTargetFile(modelsDir, safeName)
        val tempFile = File(modelsDir, "${targetFile.name}.import.part")

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val header = ByteArray(4)
                val headerRead = input.read(header)
                if (headerRead < 4 || !isGgufMagic(header)) {
                    throw IOException("Invalid GGUF file: missing GGUF magic header.")
                }

                FileOutputStream(tempFile).use { output ->
                    output.write(header, 0, headerRead)
                    var copied = headerRead.toLong()
                    val buffer = ByteArray(256 * 1024)
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (copied - lastReport >= 2 * 1024 * 1024) {
                            onProgress(copied, reportedSize)
                            lastReport = copied
                        }
                    }
                    output.flush()
                    onProgress(copied, reportedSize.coerceAtLeast(copied))
                }
            } ?: throw IOException("Unable to open selected file stream.")

            if (!tempFile.renameTo(targetFile)) {
                throw IOException("Failed to finalize imported model file.")
            }

            val model = LocalModel(
                name = targetFile.nameWithoutExtension,
                fileName = targetFile.name,
                filePath = targetFile.absolutePath,
                sizeBytes = targetFile.length(),
                source = ModelSource.LOCAL_IMPORT,
                quantization = extractQuantizationTag(targetFile.name)
            )
            registerModel(model)
            model
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        }
    }

    suspend fun loadSessions(defaultThreads: Int): List<ChatSession> = withContext(Dispatchers.IO) {
        val loaded = readJsonOrDefault<List<ChatSession>>(sessionsFile) { emptyList() }
        if (loaded.isEmpty()) {
            val initial = listOf(
                ChatSession(
                    title = "New Prompt",
                    settings = RunSettings(threads = defaultThreads)
                )
            )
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
        vault.get(SecretKeys.HUGGING_FACE)
    }

    suspend fun saveHuggingFaceToken(token: String) = withContext(Dispatchers.IO) {
        vault.put(SecretKeys.HUGGING_FACE, token)
    }

    suspend fun loadSecret(key: String): String = withContext(Dispatchers.IO) { vault.get(key) }

    suspend fun saveSecret(key: String, value: String) = withContext(Dispatchers.IO) { vault.put(key, value) }

    suspend fun loadAgentSettings(): AgentSettings = withContext(Dispatchers.IO) {
        readJsonOrDefault(agentSettingsFile) { AgentSettings() }
    }

    suspend fun saveAgentSettings(settings: AgentSettings) = withContext(Dispatchers.IO) {
        writeJsonAtomic(agentSettingsFile, settings)
    }

    /** Moves a plaintext Hugging Face token from the old secrets file into the vault. */
    private fun migrateLegacySecrets() {
        if (!legacySecretsFile.exists()) return
        val legacy = readJsonOrDefault(legacySecretsFile) { LegacySecretsStore() }
        if (legacy.huggingFaceToken.isNotBlank() && vault.get(SecretKeys.HUGGING_FACE).isBlank()) {
            vault.put(SecretKeys.HUGGING_FACE, legacy.huggingFaceToken)
        }
        legacySecretsFile.delete()
    }

    fun sanitizeModelFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val nonEmpty = cleaned.ifBlank { "imported_model.gguf" }
        return nonEmpty.removePrefix(".")
    }

    fun hasValidGgufHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                isGgufMagic(magic)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isGgufMagic(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'G'.code.toByte() &&
            bytes[2] == 'U'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
    }

    private fun uniqueTargetFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val stem = fileName.substringBeforeLast('.')
        var idx = 2
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$idx.gguf")
            idx++
        }
        return candidate
    }

    private fun queryDocumentMeta(uri: Uri): Pair<String, Long> {
        var name = "imported_model.gguf"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    name = cursor.getString(nameIdx)
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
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
