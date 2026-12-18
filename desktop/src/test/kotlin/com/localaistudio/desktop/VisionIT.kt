package com.localaistudio.desktop

import com.localaistudio.agents.GenerationEvent
import com.localaistudio.desktop.data.ChatMessage
import com.localaistudio.desktop.data.ChatRole
import com.localaistudio.desktop.data.LocalModel
import com.localaistudio.desktop.data.ModelSource
import com.localaistudio.desktop.data.RunSettings
import com.localaistudio.desktop.engine.LlamaEngine
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs a real vision model end to end. Opt-in: set VISION_MODEL, VISION_MMPROJ and
 * VISION_IMAGES_DIR (containing red.png and blue.png).
 */
class VisionIT {
    @Test
    fun describesImageColorsAndStillChatsAfterwards() = runBlocking {
        val modelPath = System.getenv("VISION_MODEL")
        val mmproj = System.getenv("VISION_MMPROJ")
        val dir = System.getenv("VISION_IMAGES_DIR")
        assumeTrue(modelPath != null && mmproj != null && dir != null)

        val engine = LlamaEngine()
        val model = LocalModel(
            name = "vision-test", fileName = File(modelPath!!).name, filePath = modelPath,
            sizeBytes = File(modelPath).length(), source = ModelSource.LOCAL_IMPORT, mmprojPath = mmproj
        )
        val info = engine.loadModel(model, contextLength = 4096, threads = 4, gpuLayers = 99).getOrThrow()
        assertTrue("projector should load", info.supportsVision)
        val settings = RunSettings(temperature = 0f, maxTokens = 24)

        suspend fun ask(messages: List<ChatMessage>): String {
            val events = engine.generateChat("", messages, settings).toList()
            events.filterIsInstance<GenerationEvent.Failed>().firstOrNull()?.let { error(it.message) }
            return events.filterIsInstance<GenerationEvent.Token>().joinToString("") { it.text }
        }

        val q = "What is the main color of this image? Answer with one word."
        val red = ask(listOf(ChatMessage(role = ChatRole.USER, content = q, images = listOf("$dir/red.png"))))
        println("red.png -> $red")
        val blue = ask(listOf(ChatMessage(role = ChatRole.USER, content = q, images = listOf("$dir/blue.png"))))
        println("blue.png -> $blue")
        assertTrue(red, red.contains("red", ignoreCase = true))
        assertTrue(blue, blue.contains("blue", ignoreCase = true))

        // A text-only turn after image turns still works (prefix cache was reset correctly).
        val text = ask(listOf(ChatMessage(role = ChatRole.USER, content = "Say hello.")))
        println("text -> $text")
        assertTrue(text.isNotBlank())
        engine.unloadModel()
    }
}
