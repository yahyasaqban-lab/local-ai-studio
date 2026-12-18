package com.localaistudio.desktop.uta

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

data class HayulaSnapshot(
    val reachable: Boolean,
    val baseUrl: String,
    val message: String,
    val provider: String = "",
    val model: String = "",
)

/**
 * Client for the Hayula Agents dashboard (`hayula dashboard`, default http://127.0.0.1:5050).
 * Auth is a Bearer token that Hayula prints at startup. The token is kept in memory only.
 */
class HayulaAgentClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val media = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private fun base(raw: String): String {
        val trimmed = raw.trim().ifBlank { "http://127.0.0.1:5050" }.trimEnd('/')
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
        if (withScheme.startsWith("http://")) {
            val host = withScheme.removePrefix("http://").substringBefore('/').substringBefore(':').lowercase()
            require(isLoopbackOrPrivateLanHost(host)) {
                "Cleartext http:// is restricted to localhost or private LAN IPs; use https:// for remote hosts."
            }
        }
        return withScheme
    }

    private fun req(url: String, token: String) = Request.Builder().url(url).apply {
        if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}")
    }

    suspend fun probe(rawUrl: String, token: String): HayulaSnapshot = withContext(Dispatchers.IO) {
        try {
            val b = base(rawUrl)
            http.newCall(req("$b/api/status", token).get().build()).execute().use { r ->
                if (r.code == 401 || r.code == 403) return@withContext HayulaSnapshot(false, b, "Hayula rejected the token (HTTP ${r.code})")
                if (!r.isSuccessful) return@withContext HayulaSnapshot(false, b, "Hayula returned HTTP ${r.code}")
                val o = runCatching { json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject }.getOrNull()
                val cfg = runCatching {
                    http.newCall(req("$b/api/config", token).get().build()).execute().use { c ->
                        if (c.isSuccessful) json.parseToJsonElement(c.body?.string().orEmpty()).jsonObject else null
                    }
                }.getOrNull()
                HayulaSnapshot(
                    true, b, "Hayula dashboard online",
                    provider = cfg?.get("provider")?.jsonPrimitive?.content ?: o?.get("provider")?.jsonPrimitive?.content.orEmpty(),
                    model = cfg?.get("model")?.jsonPrimitive?.content ?: o?.get("model")?.jsonPrimitive?.content.orEmpty(),
                )
            }
        } catch (e: Exception) {
            HayulaSnapshot(false, rawUrl, "Hayula unreachable: ${e.message ?: e::class.simpleName}")
        }
    }

    /** Points the running dashboard at Local AI Studio's OpenAI-compatible server. */
    suspend fun pushProvider(rawUrl: String, token: String, model: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val b = base(rawUrl)
            val body = buildJsonObject {
                put("provider", "ollama")
                put("model", model)
            }.toString().toRequestBody(media)
            http.newCall(req("$b/api/config", token).post(body).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                "Hayula provider updated"
            }
        }
    }

    suspend fun startRun(rawUrl: String, token: String, task: String, plan: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val b = base(rawUrl)
            val body = buildJsonObject { put("task", task); put("plan", plan) }.toString().toRequestBody(media)
            http.newCall(req("$b/api/runs", token).post(body).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["run_id"]?.jsonPrimitive?.content
                    ?: error("no run_id in response")
            }
        }
    }

    /** Streams NDJSON events, invoking [onEvent] with (type, summary, rawObject). Blocks until run ends or fails. */
    suspend fun followRun(
        rawUrl: String,
        token: String,
        runId: String,
        onEvent: (type: String, summary: String, obj: JsonObject) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val b = base(rawUrl)
            http.newCall(req("$b/api/runs/$runId/events?after=0&follow=1", token).get().build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                val src = r.body?.source() ?: error("empty body")
                while (!src.exhausted()) {
                    val line = src.readUtf8Line()?.trim().orEmpty()
                    if (line.isEmpty()) continue
                    val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                    val type = obj["type"]?.jsonPrimitive?.content ?: obj["event"]?.jsonPrimitive?.content ?: "event"
                    onEvent(type, summarize(type, obj), obj)
                    if (type == "run_end") break
                }
            }
        }
    }

    suspend fun cancelRun(rawUrl: String, token: String, runId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val b = base(rawUrl)
            http.newCall(req("$b/api/runs/$runId/cancel", token).post("{}".toRequestBody(media)).build()).execute().use {
                if (!it.isSuccessful) error("HTTP ${it.code}")
            }
        }
    }

    suspend fun answerApproval(rawUrl: String, token: String, runId: String, requestId: String, approve: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val b = base(rawUrl)
                val body = buildJsonObject { put("approve", approve) }.toString().toRequestBody(media)
                http.newCall(req("$b/api/runs/$runId/approvals/$requestId", token).post(body).build()).execute().use {
                    if (!it.isSuccessful) error("HTTP ${it.code}")
                }
            }
        }

    private fun summarize(type: String, o: JsonObject): String {
        fun s(k: String) = o[k]?.jsonPrimitive?.content
        val detail = s("content") ?: s("text") ?: s("message") ?: s("name") ?: s("tool") ?: s("task") ?: ""
        return "[$type] ${detail.take(400)}".trim()
    }

    /**
     * Merges `model:` settings into ~/hayula-agents/config.yaml (or $HAYULA_HOME) so the Hayula CLI uses
     * Local AI Studio. Only the provider/base_url/model keys are touched; no secrets are written.
     */
    suspend fun writeHayulaConfig(baseUrlV1: String, model: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val home = System.getenv("HAYULA_HOME")?.takeIf { it.isNotBlank() }
                ?: File(System.getProperty("user.home"), "hayula-agents").path
            val dir = File(home).apply { mkdirs() }
            val file = File(dir, "config.yaml")
            val old = if (file.exists()) file.readText().lines() else emptyList()
            val out = mutableListOf<String>()
            var inModel = false
            for (l in old) {
                if (l.startsWith("model:")) { inModel = true; continue }
                if (inModel) {
                    if (l.isBlank() || l.startsWith(" ") || l.startsWith("\t")) {
                        val t = l.trim()
                        if (t.startsWith("provider:") || t.startsWith("base_url:") || t.startsWith("model:")) continue
                        // keep other nested keys (e.g., max_tokens) under the rewritten block later
                        out += "\u0000" + l
                        continue
                    }
                    inModel = false
                }
                out += l
            }
            val kept = out.filter { it.startsWith("\u0000") }.map { it.removePrefix("\u0000") }.filter { it.isNotBlank() }
            val rest = out.filterNot { it.startsWith("\u0000") }.toMutableList()
            val block = listOf(
                "model:",
                "  provider: ollama",
                "  base_url: ${baseUrlV1.trimEnd('/')}",
                "  model: \"${model.replace("\"", "")}\"",
            ) + kept
            val text = (block + rest).joinToString("\n").trimEnd() + "\n"
            file.writeText(text)
            file.path
        }
    }
}
