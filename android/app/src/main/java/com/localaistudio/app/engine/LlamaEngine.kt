package com.localaistudio.app.engine

import com.localaistudio.app.data.ChatMessage
import com.localaistudio.app.data.GenerationMetrics
import com.localaistudio.app.data.LocalModel
import com.localaistudio.app.data.NativeModelInfo
import com.localaistudio.app.data.RunSettings
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors

sealed interface EngineState {
    data object Idle : EngineState
    data class Loading(val model: LocalModel) : EngineState
    data class Ready(val model: LocalModel, val info: NativeModelInfo) : EngineState
    data class Generating(val model: LocalModel, val info: NativeModelInfo) : EngineState
    data class Error(val message: String) : EngineState
}

sealed interface GenerationEvent {
    data class Token(val text: String) : GenerationEvent
    data class Completed(val metrics: GenerationMetrics) : GenerationEvent
    data class Failed(val message: String) : GenerationEvent
}

class LlamaEngine {

    private val json = Json { ignoreUnknownKeys = true }

    // llama_context is not thread-safe; serialize all load/generate/unload calls onto one native worker thread
    private val nativeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "llama-studio-native").apply {
            priority = Thread.NORM_PRIORITY + 1
        }
    }
    private val nativeDispatcher = nativeExecutor.asCoroutineDispatcher()

    @Volatile
    private var nativeHandle: Long = 0L

    private var activeModel: LocalModel? = null
    private var activeInfo: NativeModelInfo = NativeModelInfo()

    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    suspend fun loadModel(
        model: LocalModel,
        contextLength: Int,
        threads: Int,
        batchSize: Int = 512
    ): Result<NativeModelInfo> = withContext(nativeDispatcher) {
        if (!LlamaNative.isLoaded) {
            val err = LlamaNative.loadError ?: "Native engine library not available"
            _state.value = EngineState.Error(err)
            return@withContext Result.failure(IllegalStateException(err))
        }

        unloadInternal()
        _state.value = EngineState.Loading(model)

        val handle = LlamaNative.nativeLoadModel(
            modelPath = model.filePath,
            nCtx = contextLength.coerceIn(512, 32768),
            nThreads = threads.coerceIn(1, 16),
            nBatch = batchSize.coerceIn(64, 1024)
        )

        if (handle == 0L) {
            val msg = "Could not load ${model.name}. Check available RAM or verify GGUF compatibility."
            _state.value = EngineState.Error(msg)
            return@withContext Result.failure(RuntimeException(msg))
        }

        nativeHandle = handle
        activeModel = model
        val infoJson = LlamaNative.nativeGetModelInfoJson(handle)
        activeInfo = runCatching { json.decodeFromString<NativeModelInfo>(infoJson) }
            .getOrDefault(NativeModelInfo())

        _state.value = EngineState.Ready(model, activeInfo)
        Result.success(activeInfo)
    }

    suspend fun unloadModel() = withContext(nativeDispatcher) {
        unloadInternal()
        _state.value = EngineState.Idle
    }

    suspend fun clearKvCache() = withContext(nativeDispatcher) {
        val handle = nativeHandle
        if (handle != 0L) {
            LlamaNative.nativeClearKvCache(handle)
        }
    }

    fun cancelGeneration() {
        val handle = nativeHandle
        if (handle != 0L) {
            LlamaNative.nativeCancelGeneration(handle)
        }
    }

    fun generateChat(
        systemInstruction: String,
        messages: List<ChatMessage>,
        settings: RunSettings
    ): Flow<GenerationEvent> = callbackFlow {
        val handle = nativeHandle
        val model = activeModel
        if (handle == 0L || model == null) {
            trySend(GenerationEvent.Failed("No model loaded. Open Models to download or load a GGUF model."))
            close()
            return@callbackFlow
        }

        _state.value = EngineState.Generating(model, activeInfo)

        val roleList = mutableListOf<String>()
        val contentList = mutableListOf<String>()
        if (systemInstruction.isNotBlank()) {
            roleList += "system"
            contentList += systemInstruction.trim()
        }
        messages.forEach { msg ->
            roleList += msg.role.apiValue
            contentList += msg.content
        }

        val utf8Decoder = IncrementalUtf8Decoder()

        val callback = object : TokenCallback {
            override fun onTokenBytes(bytes: ByteArray) {
                val decoded = utf8Decoder.decode(bytes)
                if (decoded.isNotEmpty()) {
                    trySend(GenerationEvent.Token(decoded))
                }
            }

            override fun onComplete(
                promptTokens: Int,
                generatedTokens: Int,
                ttftMs: Long,
                totalMs: Long
            ) {
                val flushed = utf8Decoder.flush()
                if (flushed.isNotEmpty()) {
                    trySend(GenerationEvent.Token(flushed))
                }
                trySend(
                    GenerationEvent.Completed(
                        GenerationMetrics(
                            promptTokens = promptTokens,
                            generatedTokens = generatedTokens,
                            ttftMs = ttftMs,
                            totalMs = totalMs
                        )
                    )
                )
            }

            override fun onError(message: String) {
                trySend(GenerationEvent.Failed(message))
            }
        }

        try {
            LlamaNative.nativeGenerateChat(
                handle = handle,
                roles = roleList.toTypedArray(),
                contents = contentList.toTypedArray(),
                stopSequences = settings.stopSequences.toTypedArray(),
                grammarGbnf = settings.resolveGrammarGbnf(),
                temperature = settings.temperature,
                topP = settings.topP,
                topK = settings.topK,
                minP = settings.minP,
                repeatPenalty = settings.repeatPenalty,
                maxTokens = settings.maxTokens,
                seed = settings.seed,
                callback = callback
            )
        } catch (t: Throwable) {
            trySend(GenerationEvent.Failed(t.message ?: "Native inference crashed"))
        } finally {
            if (nativeHandle != 0L && activeModel != null) {
                _state.value = EngineState.Ready(activeModel!!, activeInfo)
            }
            close()
        }

        awaitClose {
            cancelGeneration()
        }
    }.flowOn(nativeDispatcher)

    private fun unloadInternal() {
        val handle = nativeHandle
        if (handle != 0L) {
            LlamaNative.nativeCancelGeneration(handle)
            LlamaNative.nativeUnloadModel(handle)
            nativeHandle = 0L
        }
        activeModel = null
        activeInfo = NativeModelInfo()
    }

    fun release() {
        cancelGeneration()
        if (!nativeExecutor.isShutdown) {
            runCatching {
                nativeExecutor.execute { unloadInternal() }
                nativeExecutor.shutdown()
            }
        }
    }
}

/**
 * Buffers split multi-byte UTF-8 sequences (e.g., emojis, Arabic, CJK) across BPE tokens
 * so Compose always receives valid Unicode strings.
 */
private class IncrementalUtf8Decoder {
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val pending = ByteArrayOutputStream()

    fun decode(chunk: ByteArray): String {
        if (chunk.isEmpty()) return ""
        pending.write(chunk)
        val raw = pending.toByteArray()
        pending.reset()

        val inBuf = ByteBuffer.wrap(raw)
        val outBuf = CharBuffer.allocate(raw.size * 2 + 8)
        decoder.decode(inBuf, outBuf, false)

        if (inBuf.hasRemaining()) {
            val remaining = ByteArray(inBuf.remaining())
            inBuf.get(remaining)
            pending.write(remaining)
        }
        outBuf.flip()
        return outBuf.toString()
    }

    fun flush(): String {
        val raw = pending.toByteArray()
        pending.reset()
        val inBuf = ByteBuffer.wrap(raw)
        val outBuf = CharBuffer.allocate(raw.size * 2 + 8)
        decoder.decode(inBuf, outBuf, true)
        decoder.flush(outBuf)
        decoder.reset()
        outBuf.flip()
        return outBuf.toString()
    }
}
