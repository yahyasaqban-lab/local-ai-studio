package com.localaistudio.app

import android.app.Application
import com.localaistudio.app.data.DeviceInfoProvider
import com.localaistudio.app.data.HuggingFaceClient
import com.localaistudio.app.data.StudioRepository
import com.localaistudio.app.engine.LlamaEngine

class LocalAiStudioApp : Application() {

    lateinit var repository: StudioRepository
        private set

    lateinit var huggingFaceClient: HuggingFaceClient
        private set

    lateinit var deviceInfoProvider: DeviceInfoProvider
        private set

    lateinit var llamaEngine: LlamaEngine
        private set

    override fun onCreate() {
        super.onCreate()
        repository = StudioRepository(this)
        huggingFaceClient = HuggingFaceClient(repository)
        deviceInfoProvider = DeviceInfoProvider(this)
        llamaEngine = LlamaEngine()
    }
}
