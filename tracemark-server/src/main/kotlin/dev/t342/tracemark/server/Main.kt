// Command line for tracemark-server: parse flags, then either listen until stopped or print
// a saved file (`view`).
package dev.t342.tracemark.server

import dev.t342.tracemark.Colors
import dev.t342.tracemark.Format
import dev.t342.tracemark.FormatOptions
import dev.t342.tracemark.Filter
import dev.t342.tracemark.Level
import dev.t342.tracemark.Rule
import dev.t342.tracemark.RuleText
import dev.t342.tracemark.Terminal
import dev.t342.tracemark.TextFormatter
import dev.t342.tracemark.Time
import dev.t342.tracemark.Tracemark
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

private const val HELP = """tracemark-server: shows logs that apps send over OTLP/HTTP, in color.

Usage: tracemark-server [options]
       tracemark-server view FILE [options]    print a file saved with --save

  --port N            port to listen on (default 4318, OTLP/HTTP's usual port)
  --host ADDRESS      address to bind (default 127.0.0.1, this computer only).
                      Use 0.0.0.0 to accept phones on your network (192.168.x.x).
  --token TEXT        require "Authorization: Bearer TEXT" (set the same token in otlp { })
  --save FILE         also append everything received to FILE as JSON lines
  --format NAME       full (default), compact, pretty or json
  --color WHEN        auto (default), always or never
  --time WHICH        local (default), utc or none
  --level LEVEL       hide records below LEVEL (trace, debug, info, warn, error)
  --filter RULES      levels per nickname and span, as in TRACEMARK_LOG:
                      "info,net=warn,core.Bundle=trace,[connect]=debug"
  --service NAME      only accept the app whose service.name is NAME
  --threads           show thread names
  --spans             also show finished spans
  --metrics           also show metric values as they arrive
  --status WHEN       footer showing the connected app: auto (default, in a terminal),
                      always or never. Connects and losses are printed either way.
  --help              this text

A phone on USB can reach this computer without the network:
  adb reverse tcp:4318 tcp:4318
then use endpoint = "http://127.0.0.1:4318" in the app's otlp { } settings.

One app is connected at a time. While it sends or heartbeats (otlp { heartbeat =
5.seconds }), other apps are refused; they get in once it leaves or goes quiet for
three heartbeats. GET /status lists the connection as JSON."""

/** When to show the status footer. */
private enum class StatusMode { Auto, Always, Never }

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
    options.view?.let { exitProcess(view(it, options)) }
    // The footer is first drawn after the server exists.
    lateinit var server: LogServer
    val footer = { StatusLine.render(server.connections.snapshot(), System.currentTimeMillis(), options.ansi) }
    val console = ServerConsole(System.out, footer.takeIf { options.statusBar })
    server = try {
        LogServer(options, events = { console.line(StatusLine.event(it, options.ansi)) }, output = console::line)
    } catch (e: java.io.IOException) {
        System.err.println("tracemark-server: cannot listen on ${options.host}:${options.port}: ${e.message}")
        exitProcess(1)
    }
    // Banner first: once started, an app already sending would draw the footer mid-banner.
    banner(options, server.port)
    server.start()
    console.redraw()
    val ticker = if (options.statusBar) {
        // Keeps "2s ago" and the lost marks current while nothing is arriving.
        Executors.newSingleThreadScheduledExecutor { Thread(it, "tracemark-server-footer").apply { isDaemon = true } }
            .apply { scheduleAtFixedRate({ runCatching { console.redraw() } }, 1, 1, TimeUnit.SECONDS) }
    } else {
        null
    }
    Runtime.getRuntime().addShutdownHook(
        Thread {
            ticker?.shutdownNow()
            server.stop()
            console.close()
        },
    )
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
    var status = StatusMode.Auto
    var rules = emptyList<Rule>()
    var service: String? = null
    var view: File? = null
    val rest = if (args.firstOrNull() == "view") {
        view = File(args.getOrNull(1)?.takeIf { !it.startsWith("--") } ?: throw IllegalArgumentException("view needs a file: tracemark-server view out.jsonl"))
        args.drop(2)
    } else {
        args
    }
    val it = rest.iterator()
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
            "--status" -> status = enumValue<StatusMode>(flag, value(flag))
            "--service" -> service = value(flag)
            "--filter" -> {
                val parsed = RuleText.parse(value(flag))
                if (parsed.errors.isNotEmpty()) throw IllegalArgumentException("--filter: ${parsed.errors.joinToString("; ")}")
                parsed.level?.let { level = it }
                rules = parsed.rules
            }
            else -> throw IllegalArgumentException("unknown option $flag")
        }
    }
    val ansi = when (colors) {
        Colors.Always -> true
        Colors.Never -> false
        Colors.Auto -> Terminal.supportsColor()
    }
    val statusBar = when (status) {
        StatusMode.Always -> true
        StatusMode.Never -> false
        // The footer moves the cursor, so it needs a real terminal even when colors are off.
        StatusMode.Auto -> view == null && Terminal.isInteractive() && System.getenv("TERM") != "dumb"
    }
    return ServerOptions(
        host = host, port = port, token = token,
        format = FormatOptions(format = format, colors = colors, time = time, showThreads = threads),
        ansi = ansi, level = level, rules = rules, service = service, view = view,
        showSpans = spans, showMetrics = metrics, save = save, statusBar = statusBar,
    )
}

/** Prints [file] with the format and filters in [options]. Returns the exit code. */
private fun view(file: File, options: ServerOptions): Int {
    if (!file.isFile) {
        System.err.println("tracemark-server: no such file: $file")
        return 1
    }
    val filter = Filter(options.level, options.rules)
    var skipped = 0
    file.useLines { lines ->
        for (line in lines) {
            val record = SavedRecords.parse(line)
            if (record == null) {
                if (line.isNotBlank()) skipped++
            } else if (shows(filter, record)) {
                println(TextFormatter.format(record, options.format, options.ansi))
            }
        }
    }
    if (skipped > 0) System.err.println("tracemark-server: skipped $skipped lines that were not saved records")
    return 0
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
    options.service?.let { println("${dim}  only accepting $it$reset") }
    if (options.host != "0.0.0.0") println("${dim}  phone on USB: adb reverse tcp:$port tcp:$port$reset")
    options.save?.let { println("${dim}  saving to ${it.absolutePath}$reset") }
    println("${dim}  connections as JSON: GET http://${if (options.host == "0.0.0.0") "127.0.0.1" else options.host}:$port/status$reset")
    println()
}

private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .map { it.hostAddress }
}.getOrDefault(emptyList())
