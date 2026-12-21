package com.meshcore.voice.mesh

import kotlin.math.abs

/**
 * The radio preset of the mesh this bridge serves. These are the author's values: change them to match
 * your mesh. The bridge refuses to start if the radio is on anything else.
 */
object Preset {
    const val FREQUENCY_MHZ = 910.525
    const val BANDWIDTH_KHZ = 62.5
    const val SPREADING_FACTOR = 7
    const val CODING_RATE = 5

    private const val TOLERANCE = 0.0015 // radios report whole kHz / Hz, so allow rounding

    /** Human-readable mismatches. Empty means the radio is on the preset. */
    fun mismatches(info: SelfInfo): List<String> = buildList {
        if (abs(info.frequencyMhz - FREQUENCY_MHZ) > TOLERANCE) add("frequency ${info.frequencyMhz} MHz, want $FREQUENCY_MHZ")
        if (abs(info.bandwidthKhz - BANDWIDTH_KHZ) > TOLERANCE) add("bandwidth ${info.bandwidthKhz} kHz, want $BANDWIDTH_KHZ")
        if (info.spreadingFactor != SPREADING_FACTOR) add("spreading factor ${info.spreadingFactor}, want $SPREADING_FACTOR")
        if (info.codingRate != CODING_RATE) add("coding rate ${info.codingRate}, want $CODING_RATE")
    }
}
