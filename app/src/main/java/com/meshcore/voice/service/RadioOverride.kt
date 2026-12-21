package com.meshcore.voice.service

import com.meshcore.voice.mesh.Transport

/** Lets a debug-only demo replace the USB radio with a simulated one. Always null in a release build. */
object RadioOverride {
    @Volatile var factory: (() -> Transport?)? = null
}
