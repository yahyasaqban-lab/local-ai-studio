package com.localaistudio.agents

import kotlinx.serialization.Serializable

/** Timing and token counts for one generated reply. */
@Serializable
data class GenerationMetrics(
    val promptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val ttftMs: Long = 0,
    val totalMs: Long = 0
) {
    val tokensPerSecond: Float
        get() {
            val decodeMs = (totalMs - ttftMs).coerceAtLeast(1L)
            return if (generatedTokens > 0) (generatedTokens * 1000f) / decodeMs else 0f
        }
}

/** One event in a streamed reply, from the local engine or a remote agent. */
sealed interface GenerationEvent {
    data class Token(val text: String) : GenerationEvent
    data class Completed(val metrics: GenerationMetrics) : GenerationEvent
    data class Failed(val message: String) : GenerationEvent
}
