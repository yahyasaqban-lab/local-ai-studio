package com.localaistudio.desktop.engine
import com.localaistudio.agents.GenerationEvent

import com.localaistudio.desktop.data.ChatMessage
import com.localaistudio.agents.GenerationMetrics
import com.localaistudio.desktop.data.LocalModel
import com.localaistudio.desktop.data.NativeModelInfo
import com.localaistudio.desktop.data.RunSettings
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

class LlamaEngine {

    private val json = Json { ignoreUnknownKeys = true }

    private val nativeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "llama-desktop-native")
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
        gpuLayers: Int,
        batchSize: Int = 512
    ): Result<NativeModelInfo> = withContext(nativeDispatcher) {
        if (!LlamaNative.isLoaded) {
            val err = LlamaNative.loadError ?: "Native llama_studio library not loaded"
            _state.value = EngineState.Error(err)
            return@withContext Result.failure(IllegalStateException(err))
        }

        unloadInternal()
        _state.value = EngineState.Loading(model)

        val handle = LlamaNative.nativeLoadModel(
            modelPath = model.filePath,
            nCtx = contextLength.coerceIn(512, 65536),
            nThreads = threads.coerceIn(1, 32),
            nBatch = batchSize.coerceIn(64, 2048),
            nGpuLayers = gpuLayers
        )
        if (handle == 0L) {
            val msg = "Failed to load ${model.name}. Verify available memory and GGUF format."
            _state.value = EngineState.Error(msg)
            return@withContext Result.failure(RuntimeException(msg))
        }

        nativeHandle = handle
        activeModel = model
        model.mmprojPath?.takeIf { java.io.File(it).isFile }?.let { projector ->
            // A projector that fails to load leaves the model usable for text.
            LlamaNative.nativeLoadProjector(handle, projector, threads.coerceIn(1, 32), gpuLayers != 0)
        }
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
            trySend(GenerationEvent.Failed("No model loaded. Open Models to download or import a GGUF file."))
            close()
            return@callbackFlow
        }

        _state.value = EngineState.Generating(model, activeInfo)

        val roles = mutableListOf<String>()
        val contents = mutableListOf<String>()
        if (systemInstruction.isNotBlank()) {
            roles += "system"
            contents += systemInstruction.trim()
        }
        val images = mutableListOf<ByteArray>()
        val marker = if (messages.any { it.images.isNotEmpty() }) LlamaNative.nativeMediaMarker() else ""
        val missing = mutableListOf<String>()
        messages.forEach { msg ->
            roles += msg.role.apiValue
            // One marker per image, ahead of the text, in the order the bytes are passed.
            val readable = msg.images.mapNotNull { path ->
                runCatching { java.io.File(path).readBytes() }.getOrNull().also { if (it == null) missing += path }
            }
            images += readable
            contents += if (readable.isEmpty()) msg.content
            else readable.joinToString("") { "$marker\n" } + msg.content
        }
        if (missing.isNotEmpty()) {
            trySend(GenerationEvent.Failed("${missing.size} attached image(s) are missing from disk."))
            _state.value = EngineState.Ready(model, activeInfo)
            close()
            return@callbackFlow
        }

        val utf8Decoder = IncrementalUtf8Decoder()
        val callback = object : TokenCallback {
            override fun onTokenBytes(bytes: ByteArray) {
                val decoded = utf8Decoder.decode(bytes)
                if (decoded.isNotEmpty()) trySend(GenerationEvent.Token(decoded))
            }

            override fun onComplete(promptTokens: Int, generatedTokens: Int, ttftMs: Long, totalMs: Long) {
                val flushed = utf8Decoder.flush()
                if (flushed.isNotEmpty()) trySend(GenerationEvent.Token(flushed))
                trySend(
                    GenerationEvent.Completed(
                        GenerationMetrics(promptTokens, generatedTokens, ttftMs, totalMs)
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
                roles = roles.toTypedArray(),
                contents = contents.toTypedArray(),
                images = images.toTypedArray(),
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
            trySend(GenerationEvent.Failed(t.message ?: "Native inference failed"))
        } finally {
            if (nativeHandle != 0L && activeModel != null) {
                _state.value = EngineState.Ready(activeModel!!, activeInfo)
            }
            close()
        }

        awaitClose { cancelGeneration() }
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
