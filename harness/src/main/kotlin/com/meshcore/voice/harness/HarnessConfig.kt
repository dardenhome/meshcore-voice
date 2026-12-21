package com.meshcore.voice.harness

import java.io.File
import java.security.SecureRandom
import java.util.Properties

/**
 * Test-channel settings from the untracked `harness/harness.local.properties`.
 * The file is created with a random throwaway secret the first time it is needed.
 */
class HarnessConfig(val channelName: String, val channelSecret: ByteArray) {
    companion object {
        private val FILE_CANDIDATES = listOf("harness/harness.local.properties", "harness.local.properties")

        fun load(): HarnessConfig {
            val file = FILE_CANDIDATES.map(::File).firstOrNull { it.exists() }
                ?: File(FILE_CANDIDATES[0]).also { create(it) }
            val props = Properties().apply { file.inputStream().use(::load) }
            val hex = props.getProperty("test.channel.secret") ?: error("test.channel.secret missing in $file")
            require(hex.length == 32) { "test.channel.secret must be 32 hex characters" }
            val secret = ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            return HarnessConfig(props.getProperty("test.channel.name", "mcv-test"), secret)
        }

        private fun create(file: File) {
            val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
            file.parentFile?.mkdirs()
            file.writeText(
                "# Untracked. Throwaway test channel. Never the real field channel.\n" +
                    "test.channel.name=mcv-test\n" +
                    "test.channel.secret=" + secret.joinToString("") { "%02x".format(it) } + "\n",
            )
            file.setReadable(false, false); file.setReadable(true, true)
            System.err.println("created ${file.path} with a new random test secret")
        }
    }
}
