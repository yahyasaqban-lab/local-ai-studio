package com.localaistudio.desktop.uta

import com.localaistudio.desktop.data.GenerationMetrics
import com.localaistudio.desktop.engine.GenerationEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

data class HayulaApprovalRequest(
    val requestId: String,
    val kind: String,
    val detail: String,
    val reasons: List<String> = emptyList(),
)

/**
 * Builds an approval request from a Hayula `approval_request` event. Reads JSON string
 * values directly so quotes, escapes and non-ASCII text in `detail` survive intact.
 */
internal fun parseHayulaApproval(obj: JsonObject): HayulaApprovalRequest {
    fun s(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull
    return HayulaApprovalRequest(
        requestId = s("request_id").orEmpty(),
        kind = s("kind") ?: "action",
        detail = s("detail").orEmpty(),
        reasons = (obj["reasons"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: emptyList(),
    )
}

data class HayulaSnapshot(
    val reachable: Boolean,
    val baseUrl: String,
    val message: String,
    val provider: String = "",
    val model: String = "",
    val version: String = "",
    val approvalPolicy: String = "",
)

/**
 * Splits a pasted Hayula startup URL (`http://127.0.0.1:5050/#token=abc...`) into `(baseUrl, token)`.
 * Also supports pasting `#token=...` directly into the token field.
 */
internal fun extractHayulaUrlAndToken(rawUrl: String, rawToken: String): Pair<String, String> {
    var cleanUrl = rawUrl.trim()
    var cleanToken = rawToken.trim()

    if (cleanUrl.contains("#")) {
        val hashPart = cleanUrl.substringAfter("#")
        cleanUrl = cleanUrl.substringBefore("#").trimEnd('/')
        if (cleanToken.isBlank() && hashPart.contains("token=")) {
            cleanToken = hashPart.substringAfter("token=").substringBefore("&").trim()
        }
    }
    if (cleanToken.contains("#token=")) {
        cleanToken = cleanToken.substringAfter("#token=").substringBefore("&").trim()
    } else if (cleanToken.startsWith("token=")) {
        cleanToken = cleanToken.substringAfter("token=").substringBefore("&").trim()
    }
    return cleanUrl to cleanToken
}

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
        val (urlOnly, _) = extractHayulaUrlAndToken(raw, "")
        val trimmed = urlOnly.ifBlank { "http://127.0.0.1:5050" }.trimEnd('/')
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
        val (_, cleanToken) = extractHayulaUrlAndToken("", token)
        if (cleanToken.isNotBlank()) header("Authorization", "Bearer $cleanToken")
    }

    suspend fun probe(rawUrl: String, token: String): HayulaSnapshot = withContext(Dispatchers.IO) {
        try {
            val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(rawUrl, token)
            val b = base(cleanUrl)
            http.newCall(req("$b/api/status", cleanToken).get().build()).execute().use { r ->
                if (r.code == 401 || r.code == 403) {
                    val hint = if (r.code == 403) "Host or token rejected (HTTP 403 — check --host <LAN_IP>)" else "Hayula rejected the token (HTTP 401)"
                    return@withContext HayulaSnapshot(false, b, hint)
                }
                if (!r.isSuccessful) return@withContext HayulaSnapshot(false, b, "Hayula returned HTTP ${r.code}")
                val statusObj = runCatching { json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject }.getOrNull()
                val cfgRoot = runCatching {
                    http.newCall(req("$b/api/config", cleanToken).get().build()).execute().use { c ->
                        if (c.isSuccessful) json.parseToJsonElement(c.body?.string().orEmpty()).jsonObject else null
                    }
                }.getOrNull()
                val nestedModel = cfgRoot?.get("config")?.jsonObject?.get("model")?.jsonObject
                val version = statusObj?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty()
                val provider = statusObj?.get("provider")?.jsonPrimitive?.contentOrNull
                    ?: nestedModel?.get("provider")?.jsonPrimitive?.contentOrNull
                    ?: cfgRoot?.get("provider")?.jsonPrimitive?.contentOrNull
                    .orEmpty()
                val model = statusObj?.get("model")?.jsonPrimitive?.contentOrNull
                    ?: nestedModel?.get("model")?.jsonPrimitive?.contentOrNull
                    ?: cfgRoot?.get("model")?.jsonPrimitive?.contentOrNull
                    .orEmpty()
                val approvalPolicy = statusObj?.get("approval")?.jsonPrimitive?.contentOrNull.orEmpty()
                val msg = if (version.isNotBlank()) "Connected to Hayula v$version" else "Hayula dashboard online"
                HayulaSnapshot(
                    reachable = true,
                    baseUrl = b,
                    message = msg,
                    provider = provider,
                    model = model,
                    version = version,
                    approvalPolicy = approvalPolicy,
                )
            }
        } catch (e: Exception) {
            HayulaSnapshot(false, rawUrl, "Hayula unreachable: ${e.message ?: e::class.simpleName}")
        }
    }

    /** Points the running dashboard at Local AI Studio's OpenAI-compatible server. */
    suspend fun pushProvider(rawUrl: String, token: String, model: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(rawUrl, token)
            val b = base(cleanUrl)
            val body = buildJsonObject {
                put("provider", "ollama")
                put("model", model)
            }.toString().toRequestBody(media)
            http.newCall(req("$b/api/config", cleanToken).post(body).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                "Hayula provider updated"
            }
        }
    }

    suspend fun startRun(rawUrl: String, token: String, task: String, plan: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(rawUrl, token)
            val b = base(cleanUrl)
            val body = buildJsonObject { put("task", task); put("plan", plan) }.toString().toRequestBody(media)
            http.newCall(req("$b/api/runs", cleanToken).post(body).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["run_id"]?.jsonPrimitive?.contentOrNull
                    ?: error("no run_id in response")
            }
        }
    }

    /** Streams NDJSON events, invoking [onEvent] with (type, summary, rawObject). Blocks until main run ends or fails. */
    suspend fun followRun(
        rawUrl: String,
        token: String,
        runId: String,
        onEvent: (type: String, summary: String, obj: JsonObject) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(rawUrl, token)
            val b = base(cleanUrl)
            http.newCall(req("$b/api/runs/$runId/events?after=0&follow=1", cleanToken).get().build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                val src = r.body?.source() ?: error("empty body")
                while (!src.exhausted()) {
                    val line = src.readUtf8Line()?.trim().orEmpty()
                    if (line.isEmpty()) continue
                    val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        ?: obj["event"]?.jsonPrimitive?.contentOrNull
                        ?: "event"
                    onEvent(type, summarize(type, obj), obj)
                    val agent = obj["agent"]?.jsonPrimitive?.contentOrNull
                    if (type == "run_end" && (agent == null || agent == "main")) break
                }
            }
        }
    }

    /**
     * Runs a Hayula task as a streaming Workbench assistant turn, forwarding tool calls,
     * inline approval requests, and final output.
     */
    fun streamTaskAsChat(
        rawUrl: String,
        token: String,
        prompt: String,
        plan: Boolean = false,
        onRunStarted: (String) -> Unit = {},
        onApproval: (HayulaApprovalRequest?) -> Unit = {},
    ): Flow<GenerationEvent> = callbackFlow {
        val job = launch(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            var ttftMs = 0L
            var emittedAnyText = false
            var chunks = 0

            fun emitToken(piece: String) {
                if (chunks == 0) ttftMs = System.currentTimeMillis() - startMs
                chunks++
                trySend(GenerationEvent.Token(piece))
            }

            val runResult = startRun(rawUrl, token, prompt, plan)
            val runId = runResult.getOrNull()
            if (runId == null) {
                val msg = runResult.exceptionOrNull()?.message ?: "Unable to start Hayula run"
                trySend(GenerationEvent.Failed("Hayula error: $msg. Is `hayula dashboard` running with your token?"))
                close()
                return@launch
            }
            onRunStarted(runId)

            val followRes = followRun(rawUrl, token, runId) { type, _, obj ->
                fun s(k: String) = obj[k]?.jsonPrimitive?.contentOrNull
                when (type) {
                    "tool_call" -> {
                        val name = s("name") ?: "tool"
                        val args = obj["arguments"]?.toString()?.take(160).orEmpty()
                        emitToken("\n> 🔧 **$name** `$args`\n")
                    }
                    "approval_request" -> {
                        val req = parseHayulaApproval(obj)
                        val kind = req.kind
                        val detail = req.detail
                        onApproval(req)
                        emitToken("\n> ⚠️ **Approval requested ($kind)**: `$detail` — use the Approve / Deny banner.\n")
                    }
                    "approval_decision" -> {
                        onApproval(null)
                    }
                    "model_response" -> {
                        val text = s("text")?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            if (emittedAnyText) emitToken("\n\n")
                            emittedAnyText = true
                            emitToken(text)
                        }
                    }
                    "error" -> {
                        val err = s("error") ?: s("message") ?: "Unknown Hayula error"
                        trySend(GenerationEvent.Failed("Hayula error: $err"))
                    }
                    "run_end" -> {
                        val agent = s("agent")
                        if (agent == null || agent == "main") {
                            val status = s("status") ?: "completed"
                            val resultText = s("result").orEmpty()
                            if (status == "error") {
                                trySend(GenerationEvent.Failed("Hayula run failed: $resultText"))
                            } else if (!emittedAnyText && resultText.isNotBlank()) {
                                emittedAnyText = true
                                emitToken(resultText)
                            }
                        }
                    }
                }
            }
            onApproval(null)
            followRes.onFailure { err ->
                trySend(GenerationEvent.Failed("Hayula stream error: ${err.message}"))
            }
            val totalMs = System.currentTimeMillis() - startMs
            trySend(GenerationEvent.Completed(GenerationMetrics(0, chunks, ttftMs, totalMs)))
            close()
        }
        awaitClose { job.cancel() }
    }.flowOn(Dispatchers.IO)

    suspend fun cancelRun(rawUrl: String, token: String, runId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(rawUrl, token)
            val b = base(cleanUrl)
            http.newCall(req("$b/api/runs/$runId/cancel", cleanToken).post("{}".toRequestBody(media)).build()).execute().use {
                if (!it.isSuccessful) error("HTTP ${it.code}")
            }
        }
    }

    suspend fun answerApproval(rawUrl: String, token: String, runId: String, requestId: String, approve: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (cleanUrl, cleanToken) = extractHayulaUrlAndToken(rawUrl, token)
                val b = base(cleanUrl)
                val body = buildJsonObject { put("approve", approve) }.toString().toRequestBody(media)
                http.newCall(req("$b/api/runs/$runId/approvals/$requestId", cleanToken).post(body).build()).execute().use {
                    if (!it.isSuccessful) error("HTTP ${it.code}")
                }
            }
        }

    private fun summarize(type: String, o: JsonObject): String {
        fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
        return when (type) {
            "run_start" -> "▶ Started task: ${s("task").orEmpty().take(300)}"
            "model_response" -> s("text")?.takeIf { it.isNotBlank() }?.let { "💬 ${it.take(400)}" } ?: "🤖 Model invoked tool(s)"
            "tool_call" -> "🔧 ${s("name").orEmpty()}(${o["arguments"]?.toString()?.take(180).orEmpty()})"
            "tool_result" -> {
                val prefix = if (o["ok"]?.jsonPrimitive?.booleanOrNull == false) "❌" else "✓"
                "$prefix ${s("name").orEmpty()}: ${(s("preview") ?: s("content")).orEmpty().take(240)}"
            }
            "approval_request" -> "⚠ Approval needed [${s("kind").orEmpty()}]: ${s("detail").orEmpty().take(240)}"
            "approval_decision" -> {
                val label = if (o["approved"]?.jsonPrimitive?.booleanOrNull == true) "✅ Approved" else "🚫 Declined"
                "$label (${s("request_id").orEmpty()})"
            }
            "error" -> "❌ Error: ${(s("error") ?: s("message")).orEmpty().take(300)}"
            "run_end" -> "🏁 Finished (${s("status") ?: "done"}): ${s("result").orEmpty().take(300)}"
            else -> "[$type] ${(s("text") ?: s("detail") ?: s("result") ?: s("content") ?: s("message") ?: s("name")).orEmpty().take(300)}".trim()
        }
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
