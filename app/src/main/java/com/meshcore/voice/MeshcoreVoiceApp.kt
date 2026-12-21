package com.meshcore.voice

import android.app.Application
import com.meshcore.voice.ui.ThemePrefs

class MeshcoreVoiceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemePrefs.apply(this) // before any screen, so the first frame is already the right theme
    }
}
