package com.localaistudio.desktop.engine

import com.localaistudio.desktop.data.isMacOs
import com.localaistudio.desktop.data.isWindows
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
        loadNativeLibrary()
    }

    private fun loadNativeLibrary() {
        val libFileName = when {
            isMacOs() -> "libllama_studio.dylib"
            isWindows() -> "llama_studio.dll"
            else -> "libllama_studio.so"
        }

        // 1. Check packaged classpath resource (/native/<os>/<lib>)
        val resourceSubDir = when {
            isMacOs() -> "macos"
            isWindows() -> "windows"
            else -> "linux"
        }
        val resourceStream = LlamaNative::class.java.getResourceAsStream("/native/$resourceSubDir/$libFileName")
        if (resourceStream != null) {
            try {
                val tempDir = Files.createTempDirectory("local-ai-studio-native").toFile()
                tempDir.deleteOnExit()
                val extracted = File(tempDir, libFileName)
                extracted.deleteOnExit()
                resourceStream.use { input ->
                    Files.copy(input, extracted.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                System.load(extracted.absolutePath)
                isLoaded = true
                return
            } catch (t: Throwable) {
                loadError = t.message
            }
        }

        // 2. Check local CMake build output during development
        val candidatePaths = listOf(
            File("native/build/$libFileName"),
            File("native/build/Release/$libFileName"),
            File("desktop/native/build/$libFileName"),
            File("desktop/native/build/Release/$libFileName")
        )
        for (candidate in candidatePaths) {
            if (candidate.exists()) {
                try {
                    System.load(candidate.canonicalPath)
                    isLoaded = true
                    loadError = null
                    return
                } catch (t: Throwable) {
                    loadError = t.message
                }
            }
        }

        // 3. Fallback to standard java.library.path
        try {
            System.loadLibrary("llama_studio")
            isLoaded = true
            loadError = null
        } catch (t: Throwable) {
            loadError = "Native library $libFileName not found. Run CMake in desktop/native/ first. (${t.message})"
            isLoaded = false
        }
    }

    external fun nativeLoadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nBatch: Int,
        nGpuLayers: Int
    ): Long

    external fun nativeUnloadModel(handle: Long)
    external fun nativeClearKvCache(handle: Long)
    external fun nativeCancelGeneration(handle: Long)
    external fun nativeGetModelInfoJson(handle: Long): String

    /** Loads a vision projector (mmproj) for the loaded model; true when image input is available. */
    external fun nativeLoadProjector(handle: Long, mmprojPath: String, nThreads: Int, useGpu: Boolean): Boolean

    /** Marker that stands for one image inside message text. */
    external fun nativeMediaMarker(): String

    external fun nativeGenerateChat(
        handle: Long,
        roles: Array<String>,
        contents: Array<String>,
        images: Array<ByteArray>,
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
