package com.localaistudio.desktop.uta

import com.localaistudio.desktop.data.ChatMessage
import com.localaistudio.desktop.data.ChatRole
import com.localaistudio.desktop.data.LocalModel
import com.localaistudio.desktop.data.RunSettings
import com.localaistudio.desktop.data.StructuredOutputMode
import com.localaistudio.desktop.engine.EngineState
import com.localaistudio.desktop.engine.GenerationEvent
import com.localaistudio.desktop.engine.LlamaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Serializable
data class UtaServerStatus(
    val isRunning: Boolean = false,
    val port: Int = 8080,
    val allowLan: Boolean = false,
    val bearerToken: String = "",
    val lanIp: String = detectLanIpv4(),
    val error: String? = null
) {
    val localBaseUrl: String
        get() = "http://localhost:$port/v1"

    val lanBaseUrl: String
        get() = "http://$lanIp:$port/v1"
}

data class UtaRequestLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String,
    val method: String,
    val path: String,
    val model: String,
    val summary: String
)

data class UtaDaemonSnapshot(
    val reachable: Boolean = false,
    val baseUrl: String = "http://127.0.0.1:8765",
    val version: String = "",
    val cwd: String = "",
    val activeModel: String = "",
    val activeProvider: String = "",
    val configuredBaseUrl: String = "",
    val permissionMode: String = "ask",
    val tools: List<String> = emptyList(),
    val statusMessage: String = "Not checked yet"
)

fun detectLanIpv4(): String {
    return try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return addr.hostAddress ?: continue
                }
            }
        }
        "127.0.0.1"
    } catch (_: Exception) {
        "127.0.0.1"
    }
}

/**
 * Embedded OpenAI-compatible HTTP/1.1 + SSE server designed specifically for Uta v7
 * (`config.py` auto-detects `:8080/v1/models`, `:1234/v1/models`, `:3456/v1/models`).
 */
class UtaLocalServer(
    private val engine: LlamaEngine,
    private val modelsProvider: () -> List<LocalModel>,
    private val settingsProvider: () -> RunSettings,
    private val onLog: (UtaRequestLogEntry) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val timeFmt = SimpleDateFormat("HH:mm:ss")

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val clientPool = Executors.newCachedThreadPool { r ->
        Thread(r, "uta-local-http").apply { isDaemon = true }
    }

    @Volatile
    private var activeBearerToken: String = ""

    fun start(scope: CoroutineScope, port: Int, allowLan: Boolean, bearerToken: String): Result<Unit> {
        stop()
        return try {
            val bindAddr = if (allowLan) InetAddress.getByName("0.0.0.0") else InetAddress.getByName("127.0.0.1")
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindAddr, port), 32)
            serverSocket = socket
            activeBearerToken = bearerToken.trim()

            acceptJob = scope.launch(Dispatchers.IO) {
                while (!socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    clientPool.execute { handleClient(client) }
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 120_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())

            val reqLine = readAsciiLine(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            if (method == "OPTIONS") {
                writeJsonResponse(output, 200, "{}")
                return
            }

            if (activeBearerToken.isNotEmpty()) {
                val auth = headers["authorization"].orEmpty()
                if (auth != "Bearer $activeBearerToken") {
                    writeJsonResponse(output, 401, """{"error":{"message":"Unauthorized"}}""")
                    return
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = if (contentLength > 0) {
                val buf = ByteArray(contentLength.coerceAtMost(16 * 1024 * 1024))
                var readTotal = 0
                while (readTotal < buf.size) {
                    val r = input.read(buf, readTotal, buf.size - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
                buf.copyOf(readTotal)
            } else ByteArray(0)

            when {
                method == "GET" && (rawPath == "/health" || rawPath == "/api/health") -> {
                    val activeModel = (engine.state.value as? EngineState.Ready)?.model?.name ?: "none"
                    val resp = buildJsonObject {
                        put("status", "ok")
                        put("service", "local-ai-studio")
                        put("uta_compatible", true)
                        put("hayula_compatible", true)
                        put("active_model", activeModel)
                    }
                    writeJsonResponse(output, 200, json.encodeToString(resp))
                }

                method == "GET" && rawPath == "/api/version" -> {
                    // Allows `hayula dashboard` (when provider=ollama on :11434 or custom base_url) to see server online
                    writeJsonResponse(output, 200, """{"version":"0.6.0-local-ai-studio"}""")
                }

                method == "GET" && (rawPath == "/v1/models" || rawPath == "/models") -> {
                    val installed = modelsProvider()
                    val loaded = when (val st = engine.state.value) {
                        is EngineState.Ready -> st.model
                        is EngineState.Generating -> st.model
                        else -> null
                    }
                    val ordered = buildList {
                        if (loaded != null) add(loaded)
                        installed.forEach { if (it.id != loaded?.id) add(it) }
                    }
                    val payload = buildJsonObject {
                        put("object", "list")
                        put("data", buildJsonArray {
                            ordered.forEach { m ->
                                add(buildJsonObject {
                                    put("id", m.name)
                                    put("object", "model")
                                    put("owned_by", "local-ai-studio")
                                })
                            }
                        })
                    }
                    logRequest("GET", rawPath, loaded?.name ?: "list", "${ordered.size} model(s)")
                    writeJsonResponse(output, 200, json.encodeToString(payload))
                }

                method == "POST" && (rawPath == "/v1/chat/completions" || rawPath == "/chat/completions") -> {
                    handleChatCompletions(bodyBytes.toString(Charsets.UTF_8), rawPath, output)
                }

                else -> {
                    writeJsonResponse(output, 404, """{"error":{"message":${Json.encodeToString("Not found: $rawPath")}}}""")
                }
            }
        }
    }

    fun shutdown() {
        stop()
        clientPool.shutdownNow()
    }

    private fun handleChatCompletions(bodyStr: String, path: String, output: BufferedOutputStream) {
        val payload = try {
            json.parseToJsonElement(bodyStr).jsonObject
        } catch (e: Exception) {
            writeJsonResponse(output, 400, """{"error":{"message":"Invalid JSON body"}}""")
            return
        }

        val requestedModel = payload["model"]?.jsonPrimitive?.content.orEmpty()
        val stream = payload["stream"]?.jsonPrimitive?.booleanOrNull ?: false
        val toolsArray = payload["tools"] as? JsonArray
        val hasTools = toolsArray != null && toolsArray.isNotEmpty()
        val baseSettings = settingsProvider()

        // Ensure a model is loaded (auto-load matching installed model if needed)
        val installed = modelsProvider()
        val currentLoaded = (engine.state.value as? EngineState.Ready)?.model
        val targetModel = when {
            requestedModel.isNotBlank() && requestedModel != "auto" -> {
                installed.firstOrNull {
                    it.name.equals(requestedModel, ignoreCase = true) ||
                        it.fileName.equals(requestedModel, ignoreCase = true)
                } ?: currentLoaded ?: installed.firstOrNull()
            }
            else -> currentLoaded ?: installed.firstOrNull()
        }

        if (targetModel == null) {
            writeJsonResponse(output, 503, """{"error":{"message":"No GGUF model installed in Local AI Studio."}}""")
            return
        }

        if (currentLoaded?.id != targetModel.id) {
            val loadRes = runBlocking {
                engine.loadModel(
                    model = targetModel,
                    contextLength = baseSettings.contextLength,
                    threads = baseSettings.threads,
                    gpuLayers = baseSettings.gpuLayers
                )
            }
            if (loadRes.isFailure) {
                writeJsonResponse(output, 500, """{"error":{"message":"Failed to load model ${targetModel.name}"}}""")
                return
            }
        }

        val messagesJson = payload["messages"]?.jsonArray ?: JsonArray(emptyList())
        var systemPrompt = ""
        val chatMessages = mutableListOf<ChatMessage>()

        for (el in messagesJson) {
            val obj = el.jsonObject
            val roleStr = obj["role"]?.jsonPrimitive?.content.orEmpty()
            val contentText = extractContentText(obj["content"])
            when (roleStr) {
                "system", "developer" -> {
                    systemPrompt = if (systemPrompt.isEmpty()) contentText else "$systemPrompt\n\n$contentText"
                }
                "assistant" -> {
                    val tcArr = obj["tool_calls"] as? JsonArray
                    val tcText = if (tcArr != null && tcArr.isNotEmpty()) {
                        tcArr.mapNotNull { tc ->
                            val fn = tc.jsonObject["function"]?.jsonObject ?: return@mapNotNull null
                            val name = fn["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                            val argsRaw = fn["arguments"]?.jsonPrimitive?.content ?: "{}"
                            """<tool_call>{"name":${Json.encodeToString(name)},"arguments":$argsRaw}</tool_call>"""
                        }.joinToString("\n")
                    } else ""
                    val combined = listOf(contentText, tcText).filter { it.isNotBlank() }.joinToString("\n")
                    chatMessages += ChatMessage(role = ChatRole.ASSISTANT, content = combined)
                }
                "tool" -> {
                    val callId = obj["tool_call_id"]?.jsonPrimitive?.content.orEmpty()
                    chatMessages += ChatMessage(role = ChatRole.USER, content = "<tool_response id=\"$callId\">\n$contentText\n</tool_response>")
                }
                else -> chatMessages += ChatMessage(role = ChatRole.USER, content = contentText)
            }
        }

        if (hasTools && toolsArray != null) {
            val toolsSpec = buildToolPromptSection(toolsArray)
            systemPrompt = if (systemPrompt.isEmpty()) toolsSpec else "$systemPrompt\n\n$toolsSpec"
        }

        if (chatMessages.isEmpty()) {
            writeJsonResponse(output, 400, """{"error":{"message":"messages array cannot be empty"}}""")
            return
        }

        val reqTemp = payload["temperature"]?.jsonPrimitive?.floatOrNull ?: baseSettings.temperature
        val reqTopP = payload["top_p"]?.jsonPrimitive?.floatOrNull ?: baseSettings.topP
        val reqMaxTok = (payload["max_tokens"]?.jsonPrimitive?.intOrNull
            ?: payload["max_completion_tokens"]?.jsonPrimitive?.intOrNull
            ?: baseSettings.maxTokens).coerceAtMost(4096)
        val wantsJson = payload["response_format"]?.jsonObject?.get("type")?.jsonPrimitive?.content == "json_object"

        val effectiveSettings = baseSettings.copy(
            temperature = reqTemp,
            topP = reqTopP,
            maxTokens = reqMaxTok,
            structuredOutputMode = if (wantsJson) StructuredOutputMode.JSON_OBJECT else baseSettings.structuredOutputMode
        )

        val completionId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val createdEpoch = System.currentTimeMillis() / 1000L

        if (stream) {
            val sseHeaders = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/event-stream; charset=utf-8\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n")
                append("Access-Control-Allow-Origin: *\r\n\r\n")
            }
            output.write(sseHeaders.toByteArray(Charsets.UTF_8))
            output.flush()

            var tokPerSec = 0f
            var outTokens = 0
            runBlocking {
                engine.generateChat(systemPrompt, chatMessages, effectiveSettings).collect { ev ->
                    when (ev) {
                        is GenerationEvent.Token -> {
                            val chunk = buildJsonObject {
                                put("id", completionId)
                                put("object", "chat.completion.chunk")
                                put("created", createdEpoch)
                                put("model", targetModel.name)
                                put("choices", buildJsonArray {
                                    add(buildJsonObject {
                                        put("index", 0)
                                        put("delta", buildJsonObject { put("content", ev.text) })
                                        put("finish_reason", JsonPrimitive(null as String?))
                                    })
                                })
                            }
                            output.write("data: ${json.encodeToString(chunk)}\n\n".toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                        is GenerationEvent.Completed -> {
                            tokPerSec = ev.metrics.tokensPerSecond
                            outTokens = ev.metrics.generatedTokens
                            val stopChunk = buildJsonObject {
                                put("id", completionId)
                                put("object", "chat.completion.chunk")
                                put("created", createdEpoch)
                                put("model", targetModel.name)
                                put("choices", buildJsonArray {
                                    add(buildJsonObject {
                                        put("index", 0)
                                        put("delta", buildJsonObject {})
                                        put("finish_reason", "stop")
                                    })
                                })
                            }
                            output.write("data: ${json.encodeToString(stopChunk)}\n\n".toByteArray(Charsets.UTF_8))
                            output.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                        is GenerationEvent.Failed -> Unit
                    }
                }
            }
            logRequest("POST", path, targetModel.name, "stream • $outTokens tok (${String.format("%.1f", tokPerSec)} tok/s)")
        } else {
            val sb = StringBuilder()
            var promptTok = 0
            var genTok = 0
            var tokPerSec = 0f
            var errMsg: String? = null

            runBlocking {
                engine.generateChat(systemPrompt, chatMessages, effectiveSettings).collect { ev ->
                    when (ev) {
                        is GenerationEvent.Token -> sb.append(ev.text)
                        is GenerationEvent.Completed -> {
                            promptTok = ev.metrics.promptTokens
                            genTok = ev.metrics.generatedTokens
                            tokPerSec = ev.metrics.tokensPerSecond
                        }
                        is GenerationEvent.Failed -> errMsg = ev.message
                    }
                }
            }

            if (errMsg != null && sb.isEmpty()) {
                writeJsonResponse(output, 500, """{"error":{"message":${Json.encodeToString(errMsg)}}}""")
                return
            }

            val rawOutput = sb.toString()
            val (cleanedText, extractedToolCalls) = if (hasTools) {
                extractOpenAiToolCalls(rawOutput, json)
            } else {
                rawOutput to JsonArray(emptyList())
            }

            val hasExtractedCalls = extractedToolCalls.isNotEmpty()
            val resp = buildJsonObject {
                put("id", completionId)
                put("object", "chat.completion")
                put("created", createdEpoch)
                put("model", targetModel.name)
                put("choices", buildJsonArray {
                    add(buildJsonObject {
                        put("index", 0)
                        put("message", buildJsonObject {
                            put("role", "assistant")
                            put("content", if (hasExtractedCalls && cleanedText.isBlank()) JsonPrimitive(null as String?) else JsonPrimitive(cleanedText))
                            if (hasExtractedCalls) {
                                put("tool_calls", extractedToolCalls)
                            }
                        })
                        put("finish_reason", if (hasExtractedCalls) "tool_calls" else "stop")
                    })
                })
                put("usage", buildJsonObject {
                    put("prompt_tokens", promptTok)
                    put("completion_tokens", genTok)
                    put("total_tokens", promptTok + genTok)
                })
            }
            val toolNote = if (hasExtractedCalls) " • ${extractedToolCalls.size} tool_call(s)" else ""
            logRequest("POST", path, targetModel.name, "$genTok tok (${String.format("%.1f", tokPerSec)} tok/s)$toolNote")
            writeJsonResponse(output, 200, json.encodeToString(resp))
        }
    }

    private fun extractContentText(element: JsonElement?): String {
        if (element == null) return ""
        return when (element) {
            is JsonPrimitive -> element.content
            is JsonArray -> element.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                obj["text"]?.jsonPrimitive?.content
            }.joinToString("\n")
            else -> element.toString()
        }
    }

    private fun logRequest(method: String, path: String, model: String, summary: String) {
        onLog(
            UtaRequestLogEntry(
                timestamp = synchronized(timeFmt) { timeFmt.format(Date()) },
                method = method,
                path = path,
                model = model,
                summary = summary
            )
        )
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8)
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 32768) break
        }
        return buf.toString(Charsets.UTF_8)
    }

    private fun writeJsonResponse(output: BufferedOutputStream, status: Int, bodyJson: String) {
        val bytes = bodyJson.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Internal Server Error"
        }
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Authorization, Content-Type\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }
}

/**
 * Client for Uta v7.1 unified server (`uta api` / `uta web` on `:8765`) + `~/.uta/settings.json` writer.
 */
class UtaAgentClient {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    suspend fun probeDaemon(rawUrl: String): UtaDaemonSnapshot = withContext(Dispatchers.IO) {
        try {
            val base = normalizeBaseUrl(rawUrl)
            val healthReq = Request.Builder().url("$base/api/health").get().build()
            val healthObj = client.newCall(healthReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UtaDaemonSnapshot(
                        reachable = false,
                        baseUrl = base,
                        statusMessage = "Uta returned HTTP ${resp.code}"
                    )
                }
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            }

            val configObj = runCatching {
                client.newCall(Request.Builder().url("$base/api/config").get().build()).execute().use { r ->
                    if (r.isSuccessful) json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject else null
                }
            }.getOrNull()

            val toolsList = runCatching {
                client.newCall(Request.Builder().url("$base/api/tools").get().build()).execute().use { r ->
                    if (!r.isSuccessful) emptyList()
                    else {
                        val root = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                        root["tools"]?.jsonArray?.mapNotNull { t ->
                            t.jsonObject["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content
                                ?: t.jsonObject["name"]?.jsonPrimitive?.content
                        } ?: emptyList()
                    }
                }
            }.getOrDefault(emptyList())

            UtaDaemonSnapshot(
                reachable = true,
                baseUrl = base,
                version = healthObj["version"]?.jsonPrimitive?.content.orEmpty(),
                cwd = healthObj["cwd"]?.jsonPrimitive?.content.orEmpty(),
                activeModel = configObj?.get("model")?.jsonPrimitive?.content
                    ?: healthObj["model"]?.jsonPrimitive?.content.orEmpty(),
                activeProvider = configObj?.get("provider")?.jsonPrimitive?.content
                    ?: healthObj["provider"]?.jsonPrimitive?.content.orEmpty(),
                configuredBaseUrl = configObj?.get("base_url")?.jsonPrimitive?.content.orEmpty(),
                permissionMode = configObj?.get("mode")?.jsonPrimitive?.content ?: "ask",
                tools = toolsList,
                statusMessage = "Connected to Uta v${healthObj["version"]?.jsonPrimitive?.content ?: "7"}"
            )
        } catch (e: Exception) {
            UtaDaemonSnapshot(
                reachable = false,
                baseUrl = rawUrl.trim(),
                statusMessage = "Offline (${e.message ?: "start with 'uta api' or 'uta web'"})"
            )
        }
    }

    suspend fun pushLocalStudioConfigToUta(
        utaDaemonUrl: String,
        localStudioBaseUrl: String,
        modelName: String,
        apiKey: String = "",
        mode: String? = null
    ): Result<UtaDaemonSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(utaDaemonUrl)
            val providerName = when {
                localStudioBaseUrl.contains(":3456") -> "hayula"
                localStudioBaseUrl.contains(":1234") -> "lmstudio"
                else -> "llamacpp"
            }
            val payload = buildJsonObject {
                put("provider", providerName)
                put("base_url", localStudioBaseUrl)
                put("model", modelName)
                if (apiKey.isNotBlank()) put("api_key", apiKey)
                if (mode != null) put("mode", mode)
            }
            val req = Request.Builder()
                .url("$base/api/config")
                .post(json.encodeToString(payload).toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Uta /api/config failed (HTTP ${resp.code})")
                }
            }
            probeDaemon(base)
        }
    }

    suspend fun updateUtaPermissionMode(utaDaemonUrl: String, mode: String): Result<UtaDaemonSnapshot> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = normalizeBaseUrl(utaDaemonUrl)
                val payload = buildJsonObject { put("mode", mode) }
                val req = Request.Builder()
                    .url("$base/api/config")
                    .post(json.encodeToString(payload).toRequestBody(jsonMedia))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                }
                probeDaemon(base)
            }
        }

    suspend fun resetUtaHistory(utaDaemonUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(utaDaemonUrl)
            val req = Request.Builder()
                .url("$base/api/chat/reset")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            }
        }
    }

    /**
     * Writes `~/.uta/settings.json` directly so `uta`, `uta tui`, and `uta web` pick up Local AI Studio immediately.
     */
    suspend fun writeLocalUtaSettingsFile(
        localStudioBaseUrl: String,
        modelName: String,
        apiKey: String = ""
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val utaHome = System.getenv("UTA_HOME")?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?: File(System.getProperty("user.home"), ".uta")
            utaHome.mkdirs()
            val settingsFile = File(utaHome, "settings.json")

            val existing = if (settingsFile.exists()) {
                runCatching { json.parseToJsonElement(settingsFile.readText()).jsonObject.toMutableMap() }
                    .getOrDefault(mutableMapOf())
            } else mutableMapOf()

            val providerName = when {
                localStudioBaseUrl.contains(":3456") -> "hayula"
                localStudioBaseUrl.contains(":1234") -> "lmstudio"
                else -> "llamacpp"
            }
            existing["provider"] = JsonPrimitive(providerName)
            existing["base_url"] = JsonPrimitive(localStudioBaseUrl)
            existing["model"] = JsonPrimitive(modelName)
            if (apiKey.isNotBlank()) {
                existing["api_key"] = JsonPrimitive(apiKey)
            } else {
                existing.remove("api_key")
            }

            settingsFile.writeText(json.encodeToString(JsonObject(existing)))
            settingsFile
        }
    }

    /**
     * Streams responses from Uta's `/v1/chat/completions` endpoint (giving Local AI Studio full access to Uta's 21 agent tools).
     */
    fun streamChatViaUta(
        utaDaemonUrl: String,
        messages: List<ChatMessage>
    ): Flow<GenerationEvent> = callbackFlow {
        val base = try {
            normalizeBaseUrl(utaDaemonUrl)
        } catch (e: Exception) {
            trySend(GenerationEvent.Failed(e.message ?: "Invalid UTA server URL"))
            close()
            return@callbackFlow
        }
        val tStart = System.currentTimeMillis()
        var ttft = 0L
        var approxTokens = 0

        val payload = buildJsonObject {
            put("stream", true)
            put("messages", buildJsonArray {
                messages.forEach { m ->
                    add(buildJsonObject {
                        put("role", m.role.apiValue)
                        put("content", m.content)
                    })
                }
            })
        }

        val call = client.newCall(
            Request.Builder()
                .url("$base/v1/chat/completions")
                .post(json.encodeToString(payload).toRequestBody(jsonMedia))
                .build()
        )

        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    trySend(GenerationEvent.Failed("Uta server error (HTTP ${resp.code}). Is 'uta api' running on $base?"))
                    close()
                    return@use
                }
                val reader = resp.body?.charStream()?.buffered()
                if (reader == null) {
                    trySend(GenerationEvent.Failed("Empty stream from Uta server"))
                    close()
                    return@use
                }
                reader.useLines { lines ->
                    for (line in lines) {
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        val chunkObj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                        val delta = chunkObj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                            ?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.content
                        if (!delta.isNullOrEmpty()) {
                            if (approxTokens == 0) ttft = System.currentTimeMillis() - tStart
                            approxTokens++
                            trySend(GenerationEvent.Token(delta))
                        }
                    }
                }
                val totalMs = System.currentTimeMillis() - tStart
                trySend(
                    GenerationEvent.Completed(
                        com.localaistudio.desktop.data.GenerationMetrics(
                            promptTokens = 0,
                            generatedTokens = approxTokens,
                            ttftMs = ttft,
                            totalMs = totalMs
                        )
                    )
                )
            }
        } catch (e: Exception) {
            trySend(GenerationEvent.Failed("Uta connection failed: ${e.message}"))
        } finally {
            close()
        }

        awaitClose { call.cancel() }
    }.flowOn(Dispatchers.IO)

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().ifBlank { "http://127.0.0.1:8765" }.trimEnd('/')
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
        if (withScheme.startsWith("http://")) {
            val host = withScheme.removePrefix("http://").substringBefore('/').substringBefore(':').lowercase()
            require(isLoopbackOrPrivateLanHost(host)) {
                "Cleartext http:// is restricted to localhost or private LAN IPs; use https:// for remote hosts."
            }
        }
        return withScheme
    }
}

internal fun isLoopbackOrPrivateLanHost(host: String): Boolean {
    if (host == "localhost" || host == "::1" || host == "[::1]" || host.endsWith(".local")) return true
    val parts = host.split('.')
    if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        if (a == 127 || a == 10) return true
        if (a == 192 && b == 168) return true
        if (a == 172 && b in 16..31) return true
    }
    return false
}
