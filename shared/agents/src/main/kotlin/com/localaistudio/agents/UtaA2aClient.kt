package com.localaistudio.agents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class UtaA2aSnapshot(
    val reachable: Boolean,
    val baseUrl: String,
    val message: String,
    val name: String = "",
    val description: String = "",
    val version: String = "",
    val protocol: String = "",
    val auth: String = "",
)

data class UtaA2aTaskResult(
    val ok: Boolean,
    val result: String = "",
    val session: String? = null,
    val error: String = "",
)

/**
 * Client for Uta's A2A agent-to-agent HTTP server (`uta a2a`, default http://127.0.0.1:8650).
 *
 * Endpoints:
 *   GET  /health      -> {"ok": true, "agent": "uta", "version": "..."}
 *   GET  /agent.json  -> agent card (name, description, version, protocol, auth)
 *   POST /a2a/tasks   -> {"message": "...", "session": "optional"} -> {"result": "...", "session": "..."}
 *
 * Auth is a Bearer token from `$UTA_A2A_TOKEN` (optional when `UTA_A2A_OPEN=1`).
 */
class UtaA2aClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val media = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun base(raw: String): String {
        val trimmed = raw.trim().ifBlank { "http://127.0.0.1:8650" }.trimEnd('/')
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
        if (withScheme.startsWith("http://")) {
            val host = withScheme.removePrefix("http://").substringBefore('/').substringBefore(':').lowercase()
            require(isLoopbackOrPrivateLanHost(host)) {
                "Cleartext http:// is restricted to localhost or private LAN IPs; use https:// for remote hosts."
            }
        }
        return withScheme
    }

    suspend fun probe(rawUrl: String): UtaA2aSnapshot = withContext(Dispatchers.IO) {
        try {
            val b = base(rawUrl)
            val card = http.newCall(Request.Builder().url("$b/agent.json").get().build()).execute().use { r ->
                if (!r.isSuccessful) {
                    return@withContext UtaA2aSnapshot(false, b, "HTTP ${r.code} from /agent.json")
                }
                json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
            }
            val name = card.str("name").orEmpty()
            val version = card.str("version").orEmpty()
            val protocol = card.str("protocol").orEmpty()
            val auth = card.str("auth").orEmpty()
            val description = card.str("description").orEmpty()
            UtaA2aSnapshot(
                reachable = true,
                baseUrl = b,
                message = "Connected to $name $version ($protocol)",
                name = name,
                description = description,
                version = version,
                protocol = protocol,
                auth = auth,
            )
        } catch (e: Exception) {
            UtaA2aSnapshot(false, rawUrl.trim(), e.message ?: e::class.simpleName.orEmpty())
        }
    }

    suspend fun sendTask(
        rawUrl: String,
        token: String,
        message: String,
        session: String? = null,
    ): UtaA2aTaskResult = withContext(Dispatchers.IO) {
        if (message.isBlank()) {
            return@withContext UtaA2aTaskResult(ok = false, error = "Message cannot be empty")
        }
        try {
            val b = base(rawUrl)
            val payload = buildJsonObject {
                put("message", message)
                if (!session.isNullOrBlank()) put("session", session)
            }.toString().toRequestBody(media)

            val req = Request.Builder()
                .url("$b/a2a/tasks")
                .apply {
                    val clean = token.trim()
                    if (clean.isNotBlank()) header("Authorization", "Bearer $clean")
                }
                .post(payload)
                .build()

            http.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    val detail = try {
                        val obj = json.parseToJsonElement(body).jsonObject
                        obj.str("error") ?: obj.str("detail") ?: body
                    } catch (_: Exception) {
                        body
                    }
                    return@withContext UtaA2aTaskResult(ok = false, error = "HTTP ${r.code}: ${detail.ifBlank { "request failed" }}")
                }
                val obj = json.parseToJsonElement(body).jsonObject
                UtaA2aTaskResult(
                    ok = true,
                    result = obj.str("result").orEmpty(),
                    session = obj.str("session"),
                )
            }
        } catch (e: Exception) {
            UtaA2aTaskResult(ok = false, error = e.message ?: e::class.simpleName.orEmpty())
        }
    }
}
