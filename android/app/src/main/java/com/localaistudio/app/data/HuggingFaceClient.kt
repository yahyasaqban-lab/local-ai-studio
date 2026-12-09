package com.localaistudio.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

class HuggingFaceClient(
    private val repository: StudioRepository
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val curatedModels: List<CuratedModel> = listOf(
        CuratedModel(
            displayName = "Qwen 2.5 1.5B Instruct",
            repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            approxSizeLabel = "~1.12 GB",
            approxSizeBytes = 1_120_000_000L,
            quantization = "Q4_K_M",
            summary = "Fast, strong coding & general reasoning for almost any modern Android phone.",
            minRamGb = 4
        ),
        CuratedModel(
            displayName = "SmolLM2 1.7B Instruct",
            repoId = "bartowski/SmolLM2-1.7B-Instruct-GGUF",
            fileName = "SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            approxSizeLabel = "~1.06 GB",
            approxSizeBytes = 1_060_000_000L,
            quantization = "Q4_K_M",
            summary = "Lightweight Hugging Face model with great speed and low battery impact.",
            minRamGb = 4
        ),
        CuratedModel(
            displayName = "Llama 3.2 1B Instruct",
            repoId = "bartowski/Llama-3.2-1B-Instruct-GGUF",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            approxSizeLabel = "~0.81 GB",
            approxSizeBytes = 810_000_000L,
            quantization = "Q4_K_M",
            summary = "Ultra-fast mobile assistant tuned for quick on-device summarization & Q&A.",
            minRamGb = 3
        ),
        CuratedModel(
            displayName = "Llama 3.2 3B Instruct",
            repoId = "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            approxSizeLabel = "~2.02 GB",
            approxSizeBytes = 2_020_000_000L,
            quantization = "Q4_K_M",
            summary = "Higher quality reasoning & instruction following for 6 GB+ RAM devices.",
            minRamGb = 6
        ),
        CuratedModel(
            displayName = "Qwen 2.5 3B Instruct",
            repoId = "Qwen/Qwen2.5-3B-Instruct-GGUF",
            fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            approxSizeLabel = "~2.10 GB",
            approxSizeBytes = 2_100_000_000L,
            quantization = "Q4_K_M",
            summary = "Excellent multilingual and structured output model for 6 GB+ RAM devices.",
            minRamGb = 6
        ),
        CuratedModel(
            displayName = "Gemma 3 1B IT",
            repoId = "bartowski/google_gemma-3-1b-it-GGUF",
            fileName = "google_gemma-3-1b-it-Q4_K_M.gguf",
            approxSizeLabel = "~0.81 GB",
            approxSizeBytes = 810_000_000L,
            quantization = "Q4_K_M",
            summary = "Compact Google Gemma 3 instruction-tuned model built for edge devices.",
            minRamGb = 3
        )
    )

    suspend fun searchGgufRepos(
        query: String,
        hfToken: String = ""
    ): List<HfModelRepo> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().ifBlank { "gguf" }
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        val url = "https://huggingface.co/api/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=25"
        val req = buildHfRequest(url, hfToken)

        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Hugging Face search failed (HTTP ${response.code})")
            }
            val body = response.body?.string() ?: return@withContext emptyList()
            val arr = json.parseToJsonElement(body).jsonArray
            arr.mapNotNull { el ->
                val obj = el.jsonObject
                val repoId = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                HfModelRepo(
                    repoId = repoId,
                    author = repoId.substringBefore('/', ""),
                    downloads = obj["downloads"]?.jsonPrimitive?.longOrNull ?: 0L,
                    likes = obj["likes"]?.jsonPrimitive?.intOrNull ?: 0,
                    tags = obj["tags"]?.jsonArray?.mapNotNull { it.jsonPrimitive.content } ?: emptyList()
                )
            }
        }
    }

    suspend fun listGgufFiles(
        repoId: String,
        hfToken: String = ""
    ): List<HfGgufFile> = withContext(Dispatchers.IO) {
        validateRepoId(repoId)
        val url = "https://huggingface.co/api/models/$repoId/tree/main"
        val req = buildHfRequest(url, hfToken)

        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Could not list repo files (HTTP ${response.code}). If gated, add an HF token.")
            }
            val body = response.body?.string() ?: return@withContext emptyList()
            val arr: JsonArray = json.parseToJsonElement(body).jsonArray
            arr.mapNotNull { el ->
                val obj: JsonObject = el.jsonObject
                val path = obj["path"]?.jsonPrimitive?.content ?: return@mapNotNull null
                if (!path.endsWith(".gguf", ignoreCase = true)) return@mapNotNull null
                // Skip split shard parts beyond single-file MVP unless user picks manually
                val size = obj["lfs"]?.jsonObject?.get("size")?.jsonPrimitive?.longOrNull
                    ?: obj["size"]?.jsonPrimitive?.longOrNull
                    ?: 0L
                val downloadUrl = "https://huggingface.co/$repoId/resolve/main/$path?download=true"
                HfGgufFile(
                    repoId = repoId,
                    fileName = path.substringAfterLast('/'),
                    sizeBytes = size,
                    downloadUrl = downloadUrl,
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
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit
    ): LocalModel = withContext(Dispatchers.IO) {
        validateHuggingFaceUrl(downloadUrl)

        val safeFileName = repository.sanitizeModelFileName(fileName)
        val finalFile = File(repository.modelsDir, safeFileName)
        val partFile = File(repository.modelsDir, "$safeFileName.part")

        var existingBytes = if (partFile.exists()) partFile.length() else 0L

        val reqBuilder = Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", "LocalAIStudio-Android/0.1.0")
        if (hfToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${hfToken.trim()}")
        }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        val call = client.newCall(reqBuilder.build())
        call.execute().use { response ->
            val code = response.code
            if (code == 401 || code == 403) {
                throw IOException("Access denied (HTTP $code). This repository may be gated — add a Hugging Face token in Models > HF Token.")
            }
            if (code == 416) {
                // Existing partial file exceeded remote length; restart cleanly
                partFile.delete()
                existingBytes = 0L
                throw IOException("Partial download out of sync; tap download again to restart cleanly.")
            }
            if (!response.isSuccessful) {
                throw IOException("Download failed with HTTP $code")
            }

            val isResumed = (code == 206 && existingBytes > 0L)
            if (!isResumed) {
                existingBytes = 0L
            }

            val body = response.body ?: throw IOException("Empty download response body")
            val contentLength = body.contentLength()
            val totalBytes = if (contentLength > 0L) existingBytes + contentLength else -1L

            var downloaded = existingBytes
            onProgress(downloaded, totalBytes)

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
                            onProgress(downloaded, totalBytes)
                            lastReport = downloaded
                        }
                    }
                    output.flush()
                    onProgress(downloaded, totalBytes.coerceAtLeast(downloaded))
                }
            }
        }

        if (!repository.hasValidGgufHeader(partFile)) {
            partFile.delete()
            throw IOException("Downloaded file is not a valid GGUF model (invalid header).")
        }

        if (finalFile.exists()) {
            finalFile.delete()
        }
        if (!partFile.renameTo(finalFile)) {
            throw IOException("Failed to move downloaded GGUF file into storage.")
        }

        val localModel = LocalModel(
            name = displayName,
            fileName = finalFile.name,
            filePath = finalFile.absolutePath,
            sizeBytes = finalFile.length(),
            source = ModelSource.HUGGING_FACE,
            repoId = repoId,
            quantization = extractQuantizationTag(finalFile.name)
        )
        repository.registerModel(localModel)
        localModel
    }

    private fun buildHfRequest(url: String, hfToken: String): Request {
        validateHuggingFaceUrl(url)
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "LocalAIStudio-Android/0.1.0")
        if (hfToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${hfToken.trim()}")
        }
        return builder.build()
    }

    private fun validateRepoId(repoId: String) {
        if (!Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$").matches(repoId)) {
            throw IllegalArgumentException("Invalid Hugging Face repository ID: $repoId")
        }
    }

    private fun validateHuggingFaceUrl(url: String) {
        val parsed = url.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Malformed URL")
        if (parsed.scheme != "https") {
            throw SecurityException("Only HTTPS URLs are permitted")
        }
        val host = parsed.host.lowercase()
        if (host != "huggingface.co" && !host.endsWith(".huggingface.co")) {
            throw SecurityException("Downloads are restricted to huggingface.co")
        }
    }
}
