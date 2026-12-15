// Command line for tracemark-server: parse flags, print where to send logs, run until stopped.
package dev.t342.tracemark.server

import dev.t342.tracemark.Colors
import dev.t342.tracemark.Format
import dev.t342.tracemark.FormatOptions
import dev.t342.tracemark.Level
import dev.t342.tracemark.Terminal
import dev.t342.tracemark.Time
import dev.t342.tracemark.Tracemark
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.system.exitProcess

private const val HELP = """tracemark-server: shows logs that apps send over OTLP/HTTP, in color.

Usage: tracemark-server [options]

  --port N            port to listen on (default 4318, OTLP/HTTP's usual port)
  --host ADDRESS      address to bind (default 127.0.0.1, this computer only).
                      Use 0.0.0.0 to accept phones on your network (192.168.x.x).
  --token TEXT        require "Authorization: Bearer TEXT" (set the same token in otlp { })
  --save FILE         also append everything received to FILE as JSON lines
  --format NAME       full (default), compact, pretty or json
  --color WHEN        auto (default), always or never
  --time WHICH        local (default), utc or none
  --level LEVEL       hide records below LEVEL (trace, debug, info, warn, error)
  --threads           show thread names
  --spans             also show finished spans
  --metrics           also show metric values as they arrive
  --help              this text

A phone on USB can reach this computer without the network:
  adb reverse tcp:4318 tcp:4318
then use endpoint = "http://127.0.0.1:4318" in the app's otlp { } settings."""

fun main(args: Array<String>) {
    val options = try {
        parse(args.toList())
    } catch (e: IllegalArgumentException) {
        System.err.println("tracemark-server: ${e.message}\nRun with --help to see the options.")
        exitProcess(2)
    } ?: run {
        println(HELP)
        return
    }
    val server = try {
        LogServer(options) { line -> synchronized(System.out) { println(line) } }
    } catch (e: java.io.IOException) {
        System.err.println("tracemark-server: cannot listen on ${options.host}:${options.port}: ${e.message}")
        exitProcess(1)
    }
    server.start()
    banner(options, server.port)
    Runtime.getRuntime().addShutdownHook(Thread { server.stop() })
    Thread.currentThread().join()
}

/** Null when help was asked for. */
internal fun parse(args: List<String>): ServerOptions? {
    var host = "127.0.0.1"
    var port = 4318
    var token: String? = null
    var save: File? = null
    var format = Format.Full
    var colors = Colors.Auto
    var time = Time.Local
    var level = Level.Trace
    var threads = false
    var spans = false
    var metrics = false
    val it = args.iterator()
    fun value(flag: String): String = if (it.hasNext()) it.next() else throw IllegalArgumentException("$flag needs a value")
    while (it.hasNext()) {
        when (val flag = it.next()) {
            "--help", "-h" -> return null
            "--host" -> host = value(flag)
            "--port" -> port = value(flag).toIntOrNull()?.takeIf { p -> p in 0..65535 } ?: throw IllegalArgumentException("--port must be 0 to 65535")
            "--token" -> token = value(flag)
            "--save" -> save = File(value(flag))
            "--format" -> format = enumValue<Format>(flag, value(flag))
            "--color" -> colors = enumValue<Colors>(flag, value(flag))
            "--time" -> time = enumValue<Time>(flag, value(flag))
            "--level" -> level = Level.parse(value(flag)) ?: throw IllegalArgumentException("--level must be trace, debug, info, warn or error")
            "--threads" -> threads = true
            "--spans" -> spans = true
            "--metrics" -> metrics = true
            else -> throw IllegalArgumentException("unknown option $flag")
        }
    }
    val ansi = when (colors) {
        Colors.Always -> true
        Colors.Never -> false
        Colors.Auto -> Terminal.supportsColor()
    }
    return ServerOptions(host, port, token, FormatOptions(format = format, colors = colors, time = time, showThreads = threads), ansi, level, spans, metrics, save)
}

private inline fun <reified E : Enum<E>> enumValue(flag: String, text: String): E =
    enumValues<E>().firstOrNull { it.name.equals(text, ignoreCase = true) }
        ?: throw IllegalArgumentException("$flag must be one of ${enumValues<E>().joinToString { it.name.lowercase() }}")

private fun banner(options: ServerOptions, port: Int) {
    val dim = if (options.ansi) "\u001b[2m" else ""
    val bold = if (options.ansi) "\u001b[1m" else ""
    val reset = if (options.ansi) "\u001b[0m" else ""
    println("${bold}tracemark-server ${Tracemark.VERSION}$reset listening for OTLP/HTTP JSON")
    val addresses = if (options.host == "0.0.0.0") lanAddresses() + "127.0.0.1" else listOf(options.host)
    addresses.forEach { println("  endpoint = \"http://$it:$port\"") }
    if (options.host == "0.0.0.0" && options.token == null) {
        println("${dim}  note: anyone on this network can send logs here; add --token to require a shared secret$reset")
    }
    if (options.host != "0.0.0.0") println("${dim}  phone on USB: adb reverse tcp:$port tcp:$port$reset")
    options.save?.let { println("${dim}  saving to ${it.absolutePath}$reset") }
    println()
}

private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .map { it.hostAddress }
}.getOrDefault(emptyList())
