package com.localaistudio.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class HuggingFaceClient(private val repository: DesktopRepository) {

    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val curatedModels: List<CuratedModel> = listOf(
        CuratedModel(
            displayName = "Qwen 2.5 3B Instruct",
            repoId = "Qwen/Qwen2.5-3B-Instruct-GGUF",
            fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            approxSizeLabel = "~2.10 GB",
            approxSizeBytes = 2_100_000_000L,
            quantization = "Q4_K_M",
            summary = "Fast, crisp coding, writing, and JSON reasoning for laptops and desktops.",
            minRamGb = 6
        ),
        CuratedModel(
            displayName = "Qwen 2.5 7B Instruct",
            repoId = "Qwen/Qwen2.5-7B-Instruct-GGUF",
            fileName = "qwen2.5-7b-instruct-q4_k_m.gguf",
            approxSizeLabel = "~4.68 GB",
            approxSizeBytes = 4_680_000_000L,
            quantization = "Q4_K_M",
            summary = "Strong desktop-class reasoning and coding model. Blazing fast on Apple Silicon Metal.",
            minRamGb = 12
        ),
        CuratedModel(
            displayName = "Llama 3.2 3B Instruct",
            repoId = "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            approxSizeLabel = "~2.02 GB",
            approxSizeBytes = 2_020_000_000L,
            quantization = "Q4_K_M",
            summary = "Lightweight Meta Llama model for instant local chat and summarization.",
            minRamGb = 6
        ),
        CuratedModel(
            displayName = "Gemma 3 4B IT",
            repoId = "bartowski/google_gemma-3-4b-it-GGUF",
            fileName = "google_gemma-3-4b-it-Q4_K_M.gguf",
            approxSizeLabel = "~2.49 GB",
            approxSizeBytes = 2_490_000_000L,
            quantization = "Q4_K_M",
            summary = "Google Gemma 3 instruction-tuned model balanced for desktop GPUs and CPUs.",
            minRamGb = 8
        ),
        CuratedModel(
            displayName = "Qwen 2.5 1.5B Instruct",
            repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            approxSizeLabel = "~1.12 GB",
            approxSizeBytes = 1_120_000_000L,
            quantization = "Q4_K_M",
            summary = "Ultra-lightweight model ideal for quick testing or 8 GB RAM machines.",
            minRamGb = 4
        )
    )

    suspend fun searchGgufRepos(query: String, hfToken: String = ""): List<HfModelRepo> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim().ifBlank { "gguf" }, "UTF-8")
            val url = "https://huggingface.co/api/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=25"
            client.newCall(buildHfRequest(url, hfToken)).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Hugging Face search failed (HTTP ${response.code})")
                }
                val body = response.body?.string() ?: return@withContext emptyList()
                json.parseToJsonElement(body).jsonArray.mapNotNull { el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    HfModelRepo(
                        repoId = id,
                        downloads = obj["downloads"]?.jsonPrimitive?.longOrNull ?: 0L,
                        likes = obj["likes"]?.jsonPrimitive?.intOrNull ?: 0
                    )
                }
            }
        }

    suspend fun listGgufFiles(repoId: String, hfToken: String = ""): List<HfGgufFile> =
        withContext(Dispatchers.IO) {
            if (!Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$").matches(repoId)) {
                throw IllegalArgumentException("Invalid repository ID: $repoId")
            }
            val url = "https://huggingface.co/api/models/$repoId/tree/main"
            client.newCall(buildHfRequest(url, hfToken)).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Could not list repo files (HTTP ${response.code})")
                }
                val body = response.body?.string() ?: return@withContext emptyList()
                json.parseToJsonElement(body).jsonArray.mapNotNull { el ->
                    val obj = el.jsonObject
                    val path = obj["path"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    if (!path.endsWith(".gguf", ignoreCase = true)) return@mapNotNull null
                    val size = obj["lfs"]?.jsonObject?.get("size")?.jsonPrimitive?.longOrNull
                        ?: obj["size"]?.jsonPrimitive?.longOrNull
                        ?: 0L
                    HfGgufFile(
                        repoId = repoId,
                        fileName = path.substringAfterLast('/'),
                        sizeBytes = size,
                        downloadUrl = "https://huggingface.co/$repoId/resolve/main/$path?download=true",
                        quantization = extractQuantizationTag(path)
                    )
                }.sortedBy { it.sizeBytes }
            }
        }

    suspend fun downloadModel(
        repoId: String,
        fileName: String,
        downloadUrl: String,
        displayName: String,
        hfToken: String = "",
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): LocalModel = withContext(Dispatchers.IO) {
        validateHuggingFaceUrl(downloadUrl)
        val safeName = repository.sanitizeFileName(fileName)
        val finalFile = File(repository.modelsDir, safeName)
        val partFile = File(repository.modelsDir, "$safeName.part")
        var existingBytes = if (partFile.exists()) partFile.length() else 0L

        val reqBuilder = Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", "LocalAIStudio-Desktop/0.1.0")
        if (hfToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${hfToken.trim()}")
        }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        client.newCall(reqBuilder.build()).execute().use { response ->
            val code = response.code
            if (code == 401 || code == 403) {
                throw IOException("Access denied (HTTP $code). Add a Hugging Face token for gated repos.")
            }
            if (code == 416) {
                partFile.delete()
                throw IOException("Partial download out of sync; click Download again to restart.")
            }
            if (!response.isSuccessful) {
                throw IOException("Download failed (HTTP $code)")
            }

            val isResumed = (code == 206 && existingBytes > 0L)
            if (!isResumed) existingBytes = 0L

            val body = response.body ?: throw IOException("Empty download body")
            val total = if (body.contentLength() > 0L) existingBytes + body.contentLength() else -1L
            var downloaded = existingBytes
            onProgress(downloaded, total)

            body.byteStream().use { input ->
                FileOutputStream(partFile, isResumed).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var lastReport = downloaded
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReport >= 512 * 1024) {
                            onProgress(downloaded, total)
                            lastReport = downloaded
                        }
                    }
                    output.flush()
                    onProgress(downloaded, total.coerceAtLeast(downloaded))
                }
            }
        }

        if (!repository.hasValidGgufHeader(partFile)) {
            partFile.delete()
            throw IOException("Downloaded file failed GGUF header validation.")
        }
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            throw IOException("Failed to finalize downloaded model file.")
        }

        val model = LocalModel(
            name = displayName,
            fileName = finalFile.name,
            filePath = finalFile.canonicalPath,
            sizeBytes = finalFile.length(),
            source = ModelSource.HUGGING_FACE,
            repoId = repoId,
            quantization = extractQuantizationTag(finalFile.name)
        )
        repository.registerModel(model)
        model
    }

    private fun buildHfRequest(url: String, hfToken: String): Request {
        validateHuggingFaceUrl(url)
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "LocalAIStudio-Desktop/0.1.0")
        if (hfToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${hfToken.trim()}")
        }
        return builder.build()
    }

    private fun validateHuggingFaceUrl(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Malformed URL")
        if (parsed.scheme != "https") throw SecurityException("Only HTTPS URLs are allowed")
        val host = parsed.host.lowercase()
        if (host != "huggingface.co" && !host.endsWith(".huggingface.co")) {
            throw SecurityException("Downloads are restricted to huggingface.co")
        }
    }
}
