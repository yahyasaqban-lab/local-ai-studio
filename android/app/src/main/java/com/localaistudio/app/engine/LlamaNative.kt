package com.localaistudio.app.engine

interface TokenCallback {
    fun onTokenBytes(bytes: ByteArray)
    fun onComplete(promptTokens: Int, generatedTokens: Int, ttftMs: Long, totalMs: Long)
    fun onError(message: String)
}

object LlamaNative {

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("llama_studio")
            isLoaded = true
        } catch (t: Throwable) {
            loadError = t.message ?: "Failed to load native llama_studio library"
            isLoaded = false
        }
    }

    external fun nativeLoadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nBatch: Int
    ): Long

    external fun nativeUnloadModel(handle: Long)

    external fun nativeClearKvCache(handle: Long)

    external fun nativeCancelGeneration(handle: Long)

    external fun nativeGetModelInfoJson(handle: Long): String

    external fun nativeGenerateChat(
        handle: Long,
        roles: Array<String>,
        contents: Array<String>,
        stopSequences: Array<String>,
        grammarGbnf: String,
        temperature: Float,
        topP: Float,
        topK: Int,
        minP: Float,
        repeatPenalty: Float,
        maxTokens: Int,
        seed: Int,
        callback: TokenCallback
    ): Int
}
