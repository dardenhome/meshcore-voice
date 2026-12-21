package com.meshcore.voice.debug

import com.meshcore.voice.BuildConfig
import com.meshcore.voice.service.RadioOverride

/** Called by reflection from the Application in debug builds. Swaps in the simulated radio for the demo app. */
object DemoInstaller {
    @JvmStatic
    fun install() {
        if (BuildConfig.DEMO) RadioOverride.factory = { DemoRadio() }
    }
}
