// A tour of Tracemark: every level, fields, spans, attempts, rules, formats, metrics,
// coroutines and a dump.
// Run: ./gradlew :samples:demo:run            (FORCE_COLOR=1 for colors through Gradle)
//      ./gradlew :samples:demo:run --args="--otlp http://127.0.0.1:4318"   (with tracemark-server running)
package dev.t342.tracemark.demo

import dev.t342.tracemark.DumpTarget
import dev.t342.tracemark.Format
import dev.t342.tracemark.Level
import dev.t342.tracemark.Metrics
import dev.t342.tracemark.Nicknames
import dev.t342.tracemark.OutcomeLevel
import dev.t342.tracemark.Preset
import dev.t342.tracemark.Tracemark
import dev.t342.tracemark.atMostEvery
import dev.t342.tracemark.attempt
import dev.t342.tracemark.coroutines.withSpan
import dev.t342.tracemark.dump
import dev.t342.tracemark.logger
import dev.t342.tracemark.otlp.otlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

/** Stands in for a class in an app, to show names derived from classes. */
class BundleVerifier {
    private val log = logger<BundleVerifier>()
    private val verified = Metrics.counter("bundles.verified", "Bundles whose signature checked out")
    private val timing = Metrics.histogram("verify.time", "Time to verify one bundle")

    fun verify(id: Int, bytes: Int): Boolean = log.span("verify", "id" to id) { span ->
        timing.time {
            log.trace("checking signature", "bytes" to bytes)
            Thread.sleep(3)
            val ok = id % 4 != 0
            span.record("ok", ok)
            if (ok) {
                verified.inc()
                log.info("verified bundle", "id" to id, "bytes" to bytes)
            } else {
                log.warn("signature did not match", "id" to id, "reason" to "wrong partner key")
            }
            ok
        }
    }
}

fun main(args: Array<String>) {
    val otlpEndpoint = args.indexOf("--otlp").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }

    Tracemark.install(Preset.Development) {
        appName = "tracemark-demo"
        level = Level.Debug
        rootPackage("dev.t342.tracemark.demo")
        rules {
            "BundleVerifier" at Level.Trace
            "net" at Level.Info
        }
        console { nicknameWidth = 14 }
        ringBuffer(200)
        if (otlpEndpoint != null) otlp { endpoint = otlpEndpoint }
    }

    val log = logger("app")
    val net = logger("net.Session")
    log.info("starting", "version" to Tracemark.VERSION, "pid" to ProcessHandle.current().pid())
    log.debug { "built lazily: ${(1..3).joinToString()}" }
    net.debug("hidden: net is at Info")

    net.span("connect", "port" to 4318) {
        net.info("handshake done", "partner" to "desktop")
        val verifier = BundleVerifier()
        (1..4).forEach { verifier.verify(it, bytes = 1_000 + it * 17) }
    }

    try {
        error("partner key expired")
    } catch (e: IllegalStateException) {
        log.error("could not apply bundle", "id" to 4, cause = e)
    }

    section("Attempts: recover or fail, with a badge on the close line")
    val config = log.attempt("load config", "path" to "settings.toml", recover = { "defaults" }) {
        error("no such file")
    }
    log.info("using config", "from" to config)
    runCatching { log.attempt<Unit>("apply bundle", "id" to 4) { error("signature expired") } }
    log.attempt("sync", recoveredLevel = OutcomeLevel.Info) { span ->
        try {
            error("offline")
        } catch (e: IllegalStateException) {
            span.recovered(e, "via" to "retry queue")
        }
    }

    section("Bound fields and rate limits")
    val session = log.withFields("session" to "a1f3")
    session.info("signed in", "user" to 7)
    repeat(1_000) { session.atMostEvery(1.seconds, "busy")?.warn("queue busy", "depth" to it) }

    section("Coroutines: the span follows the coroutine onto another thread")
    runBlocking {
        net.withSpan("download", "bundle" to 9) {
            withContext(Dispatchers.IO) { net.info("on an IO thread", "thread" to Thread.currentThread().name) }
        }
    }

    section("Changing settings while running: Compact format, short nicknames, Info level")
    Tracemark.update {
        level = Level.Info
        console { format = Format.Compact; nicknames = Nicknames.Short; nicknameWidth = 0 }
    }
    BundleVerifier().verify(5, 900)
    log.debug("not shown at Info")

    section("Pretty format, with threads")
    Tracemark.update { console { format = Format.Pretty; showThreads = true } }
    net.span("connect", "port" to 4318) { log.warn("clock moved back", "by" to "3s") }

    section("JSON lines")
    Tracemark.update { console { format = Format.Json } }
    log.info("machine readable", "id" to 7, "ok" to true)

    Tracemark.update { console { format = Format.Full; showThreads = false } }
    section("Metrics and a dump")
    Metrics.snapshot().forEach { log.info(it.toString()) }
    val path = Tracemark.dump(DumpTarget.Custom("build/dumps"), reason = "demo")
    log.info("dump written", "path" to path)

    Tracemark.shutdown()
}

private fun section(title: String) = println("\n── $title ──")
