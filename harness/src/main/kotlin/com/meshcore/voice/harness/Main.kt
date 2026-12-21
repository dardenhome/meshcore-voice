package com.meshcore.voice.harness

import kotlin.system.exitProcess

private fun usage(): Nothing {
    System.err.println(
        """
        usage: harness <command> [--port /dev/cu.usbmodemXXXX] [options]

          ports                      list serial devices that look like radios
          bridge --port P [--seconds N] [--gmail accept|fail|auth]
                                     run the real bridge on the Mac against a real radio, fake Gmail
          fieldsim --port P [--bridge-name N] [--timeout S]
                                     act as a field companion and check the bridge's replies
          probe info                 handshake, print node/firmware/radio, check the preset (read-only)
          probe listen [--seconds N] print channel messages as they arrive
          probe configure [--name N] put the radio on the preset (dev tool; the app never does this)
          probe setup-test-channel [--slot N] [--send "text"]
                                     set the radio clock and write the throwaway test channel (default slot 1)
          probe pair-test --sender PORT --receiver PORT [--slot N] [--low-power DBM]
                                     two radios: prove receiving and measure the line-length cap
          probe say --text "…" [--wait S]
                                     send one line on the test channel, then print replies
          probe raw [--send "3c 02 00 16 03"] [--seconds N] [--dtr true|false]
                                     debug: send raw bytes and print everything received
        """.trimIndent(),
    )
    exitProcess(2)
}

fun main(args: Array<String>) {
    if (args.isEmpty()) usage()
    val opts = args.toList()
    fun opt(name: String): String? = opts.indexOf(name).takeIf { it >= 0 }?.let { opts.getOrNull(it + 1) }
    val port = opt("--port")
    try {
        when (args[0]) {
            "ports" -> JvmSerialTransport.candidates().forEach(::println)
            "bridge" -> BridgeRunner.run(port, opt("--seconds")?.toInt() ?: 300, opt("--gmail") ?: "accept")
            "fieldsim" -> exitProcess(FieldSim(port, opt("--bridge-name") ?: "bridge", (opt("--timeout") ?: "30").toLong() * 1000).runAll())
            "probe" -> when (args.getOrNull(1)) {
                "info" -> Probe.info(port)
                "raw" -> Probe.raw(port, opt("--send"), opt("--seconds")?.toInt() ?: 5, opt("--dtr")?.toBooleanStrictOrNull())
                "pair-test" -> Probe.pairTest(
                    opt("--sender") ?: error("--sender <port> required"),
                    opt("--receiver") ?: error("--receiver <port> required"),
                    opt("--slot")?.toInt() ?: 1,
                    opt("--low-power")?.toInt(),
                )
                "say" -> Probe.say(port, opt("--text") ?: error("--text required"), opt("--wait")?.toInt() ?: 30)
                "configure" -> Probe.configure(port, opt("--name"))
                "setup-test-channel" -> Probe.setupTestChannel(port, opt("--slot")?.toInt() ?: 1, opt("--send"))
                "listen" -> Probe.listen(port, opt("--channel")?.toInt() ?: 1, opt("--seconds")?.toInt() ?: 30)
                else -> usage()
            }
            else -> usage()
        }
    } catch (e: Exception) {
        System.err.println("error: ${e.message}")
        exitProcess(1)
    }
    exitProcess(0)
}
