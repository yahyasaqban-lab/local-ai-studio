package com.localaistudio.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localaistudio.app.ui.StudioApp
import com.localaistudio.app.ui.StudioViewModel
import com.localaistudio.app.ui.theme.LocalAiStudioTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        val app = application as LocalAiStudioApp
        val factory = StudioViewModel.Factory(
            repository = app.repository,
            hfClient = app.huggingFaceClient,
            engine = app.llamaEngine,
            deviceInfoProvider = app.deviceInfoProvider
        )

        setContent {
            LocalAiStudioTheme {
                val vm: StudioViewModel = viewModel(factory = factory)
                StudioApp(viewModel = vm)
            }
        }
    }
}
