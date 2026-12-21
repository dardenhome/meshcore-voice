package com.meshcore.voice

import android.app.Application
import com.meshcore.voice.ui.ThemePrefs

class MeshcoreVoiceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemePrefs.apply(this) // before any screen, so the first frame is already the right theme
        if (BuildConfig.DEBUG) {
            // Debug builds may ship a demo installer. It does not exist in a release build.
            runCatching { Class.forName("com.meshcore.voice.debug.DemoInstaller").getMethod("install").invoke(null) }
        }
    }
}
