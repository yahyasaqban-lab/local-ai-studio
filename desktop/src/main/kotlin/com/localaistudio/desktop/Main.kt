package com.localaistudio.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.localaistudio.desktop.data.DesktopRepository
import com.localaistudio.desktop.data.HuggingFaceClient
import com.localaistudio.desktop.engine.LlamaEngine
import com.localaistudio.desktop.ui.DesktopController
import com.localaistudio.desktop.ui.DesktopStudioApp
import com.localaistudio.desktop.ui.DesktopStudioTheme

fun main() = application {
    val controller = remember {
        val repository = DesktopRepository()
        val hfClient = HuggingFaceClient(repository)
        val engine = LlamaEngine()
        DesktopController(repository, hfClient, engine)
    }

    DisposableEffect(Unit) {
        onDispose { controller.dispose() }
    }

    Window(
        onCloseRequest = {
            controller.dispose()
            exitApplication()
        },
        title = "Local AI Studio",
        state = rememberWindowState(width = 1280.dp, height = 840.dp)
    ) {
        DesktopStudioTheme {
            DesktopStudioApp(controller)
        }
    }
}
