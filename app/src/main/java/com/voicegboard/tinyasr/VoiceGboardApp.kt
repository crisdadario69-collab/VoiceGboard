package com.voicegboard.tinyasr

import android.app.Application
import com.voicegboard.tinyasr.asr.ModelManager
import com.voicegboard.tinyasr.asr.TinyAsrEngine

class VoiceGboardApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var engine: TinyAsrEngine
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        modelManager = ModelManager(this)
        engine = TinyAsrEngine(modelManager, prefs)
    }
}
