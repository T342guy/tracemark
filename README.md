# Tracemark

Logging for Kotlin Multiplatform that looks like Rust's [`tracing`](https://docs.rs/tracing): colored lines with a timestamp, level, spans, a nickname and `key=value` fields. It also has spans that time your work, filter rules, metrics, log files, dumps and an OTLP exporter with a small log server. The core library has no dependencies beyond the Kotlin standard library.

```
2026-12-14 17:54:47.106  INFO connect{port=4318} net.Session:    handshake done partner=desktop
2026-12-14 17:54:47.119  INFO connect{port=4318}:verify{id=1 ok=true} BundleVerifier: verified bundle id=1 bytes=1017
2026-12-14 17:54:47.134  WARN connect{port=4318}:verify{id=4 ok=false} BundleVerifier: signature did not match id=4 reason="wrong partner key"
2026-12-14 17:54:47.134  INFO connect{port=4318} net.Session:    close elapsed=28.5ms
2026-12-14 17:54:47.134 ERROR app:            could not apply bundle id=4
    java.lang.IllegalStateException: partner key expired
    	at dev.t342.tracemark.demo.DemoKt.main(Demo.kt:70)
```

In a terminal, each part has its own color:
- the timestamp is dim;
- the level is colored: TRACE magenta, DEBUG blue, INFO green, WARN yellow, ERROR bold red;
- span names are bold, the nickname is cyan, and field names are italic;
- an [attempt](#attempts-recover-or-fail)'s outcome is a badge: black on yellow for ` RECOVERED `, white on red for ` FAILED `.

To see it yourself, run `FORCE_COLOR=1 ./gradlew :samples:demo:run`.

| Module | Artifact | What it is |
|---|---|---|
| `tracemark` | `dev.t342.tracemark:tracemark` | The library. JVM and Android. |
| `tracemark-otlp` | `dev.t342.tracemark:tracemark-otlp` | Sends logs, spans and metrics over HTTP (OTLP JSON). **Contains networking code**, so it is separate. |
| `tracemark-coroutines` | `dev.t342.tracemark:tracemark-coroutines` | Spans that follow coroutines across threads. The only module that depends on kotlinx.coroutines. |
| `tracemark-server` | `dev.t342.tracemark:tracemark-server` | A local collector that shows what apps send, in color. |
| `samples/demo` | none | A runnable tour of every feature. |

## Quick start

Tracemark is published through [JitPack](https://jitpack.io/#T342guy/tracemark). Add the repository, limited to Tracemark's group so nothing else is fetched from it:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.T342guy.tracemark") } }
    }
}

// build.gradle.kts
dependencies { implementation("com.github.T342guy.tracemark:tracemark:0.1.0") }
```

The same dependency works in a JVM module, an Android module and a Kotlin Multiplatform `commonMain`: Gradle picks the right variant. Other artifacts are `tracemark-otlp`, `tracemark-coroutines` and `tracemark-server`. The version is the git tag. JitPack builds a tag the first time someone asks for it, so the first download can take a few minutes. Built locally (`publishToMavenLocal`), the group is `dev.t342.tracemark`.

```kotlin
import dev.t342.tracemark.*

private val log = logger<BundleVerifier>()          // nickname from the class: core.BundleVerifier

fun main() {
    Tracemark.install {                             // Android: Tracemark.install(context) { ... }
        level = Level.Info
        rootPackage("org.quitlock")                 // stripped from class names
        rules { "core" at Level.Debug }
        console()                                   // terminal on the JVM, Logcat on Android
        file()                                      // ~/Documents/<app>/logs, rotated daily, 7 kept
        ringBuffer(1_000)                           // recent records in memory, for dumps
    }

    log.info("verified bundle", "id" to 42, "bytes" to 1204)
    log.debug { "only built when Debug is on: ${expensive()}" }
    log.error("could not apply bundle", "id" to 42, cause = e)

    val ok = log.span("connect", "port" to 4318) {  // records inside carry connect{port=4318}
        verify()                                    // and `close elapsed=…` is logged at the end
    }
}
```

`install` with no block at all gives a colored console at Debug level. Before `install`, records go to a console at Info, so nothing logged during startup is lost.

## Nicknames

Every logger has a nickname: the name a line shows and that filter rules match. Nicknames are dotted like Kotlin packages.

| You write | Nickname |
|---|---|
| `logger("Bundle")` | `Bundle` |
| `logger<BundleVerifier>()` in `org.quitlock.core`, with `rootPackage("org.quitlock")` | `core.BundleVerifier` |
| `logger<BundleVerifier>(nickname = "Verifier")` | shows `Verifier`; rules can match `core.BundleVerifier` or `Verifier` |

Dots form a hierarchy: a rule for `core` covers `core.BundleVerifier` and `core.delay.Clock`, but not `corex.Thing`. When several rules match, the longest one wins.

You can also choose how nicknames are shown:
- `nicknames = Nicknames.Full` shows `core.BundleVerifier`.
- `Nicknames.Short` shows `BundleVerifier`.
- `Nicknames.Abbreviated` shows `c.BundleVerifier`.
- `nicknameWidth = 20` pads nicknames so messages line up.

## Settings

Everything goes in one block. Each setting has a default, so you only write what you want to change.

```kotlin
Tracemark.install(Preset.Development) {             // or Preset.Release, or Preset.Bare (no sinks)
    level = Level.Info                              // or verbosity(verbose = 2, quiet = 0) from -v/-q flags
    appName = "QuitLock"                            // folder and dump names (Android: the app label by default)
    rootPackage("org.quitlock")
    spanEvents = SpanEvents.Close                   // None, Close (default), or All (adds `new`)
    dumpOnCrash = true                              // on an uncaught exception: log it, flush, dump
    metricsSummaryEvery = 1.minutes                 // log every metric periodically

    rules {
        "core" at Level.Debug
        "core.BundleVerifier" at Level.Trace
        span("connect") at Level.Trace              // anything logged inside a `connect` span
        span("connect", "port" to 4318) at Level.Trace
        text("net=warn,[upload]=debug")             // the same rules, written as text
    }
    fromEnvironment()                               // TRACEMARK_LOG="info,core=debug" (or -Dtracemark.log=...) wins

    console {
        format = Format.Full                        // Full, Compact, Pretty or Json
        colors = Colors.Auto                        // Auto, Always or Never
        time = Time.Local                           // Local, Utc, Uptime or None
        showThreads = true; showThreadIds = false
        showLocation = false                        // File.kt:42; slow, so off by default
        showLevel = true; showNickname = true; showSpans = true
        nicknames = Nicknames.Full; nicknameWidth = 0
        stderr = false
        level = Level.Warn                          // this sink only: a quiet console...
    }
    file {                                          // ...and a detailed file
        level = Level.Debug
        directory = LogDirectory.Documents          // Documents (default), AppPrivate, Custom("/path")
        name = null                                 // file name; default is the app name
        format = Format.Json                        // writes <name>.jsonl
        rotate = Rotation.Daily or Rotation.Size(5.megabytes)   // Never, Hourly, Daily, Size(n)
        keep = 7
        immediateFlush = true                       // false: buffer, flush on Warn and above
        async = true                                // write on a worker thread; drops, never blocks
    }
    ringBuffer(capacity = 1_000)
    sink("mine", MySink(), level = Level.Error)     // any object implementing Sink
}
```

**Changing settings while the app runs.**
- `Tracemark.update { ... }` takes the same block and starts from the current settings, so `update { console { colors = Colors.Never } }` changes only that one setting.
- Existing loggers see the change at once.
- Sinks whose settings did not change are kept as they are, with their files still open.

For one-line changes:

```kotlin
Tracemark.level = Level.Debug
Tracemark.setLevel("core.delay", Level.Trace)
Tracemark.reset()                                   // back to what install() set
Tracemark.flush(); Tracemark.shutdown()
```

**Text rules** use the syntax of tracing's `RUST_LOG`, with dots instead of `::`:

```
info,core=debug,core.BundleVerifier=trace,[connect]=trace,core[connect{port=4318}]=debug
```

A bad directive is skipped and never throws: `text()` returns the problems, and problems in `TRACEMARK_LOG` are logged once as a Warn record.

## Files and dumps

Log files go to `LogDirectory.Documents` unless you choose another folder in code:

| | Android | JVM |
|---|---|---|
| `Documents` (default) | `Android/data/<package>/files/Documents/tracemark/`. No permission needed; removed with the app. | `~/Documents/<appName>/logs/` |
| `AppPrivate` | `files/tracemark/` | `~/.local/state/<appName>/logs/` (`%LOCALAPPDATA%` on Windows) |
| `Custom(path)` | that path | that path |

`Tracemark.dump()` writes a snapshot to a single file named `<appName>-dump-<time>.log`. The snapshot holds:
- the app name, the time and the reason for the dump;
- the current settings;
- every metric;
- the records in the ring buffer.

It returns the file's path.

```kotlin
Tracemark.dump()                                    // Documents, as above
Tracemark.dump(DumpTarget.PublicDocuments)          // Android: shared Documents/<appName>/ via MediaStore
Tracemark.dump(DumpTarget.Custom("/sdcard/x"))      // or AppPrivate, or Stream(outputStream)
```

`dumpOnCrash = true` writes the same dump from the uncaught-exception handler. It then passes the exception on to the handler that was there before.

## Spans, metrics and test capture

```kotlin
log.span("upload", "bytes" to n, level = Level.Debug) { span ->
    span.record("status", 200)                      // fields added later show from then on
    upload()
}                                                   // throws? the span records error=… and rethrows

val span = log.startSpan("session")                 // manual spans; close with use { }
span.use { ... }
Span.current()                                      // innermost open span on this thread
```

Spans have a trace id and a span id, and `tracemark-otlp` exports them as OpenTelemetry traces.

```kotlin
val verified = Metrics.counter("bundles.verified")
verified.inc()
Metrics.gauge("queue.depth").set(3L)
Metrics.histogram("verify.time").time { verify() } // milliseconds, bucketed
Metrics.snapshot()
```

To check logs in a unit test, `captureLogs` returns the records made on the calling thread, whatever the installed filters say. `assertLogged` and `assertNotLogged` check them, and list what was logged when they fail:

```kotlin
val records = captureLogs { verifier.check(bundle) }
records.assertLogged(Level.Warn, "signature", "id" to 4)  // level, message part, fields; all optional
records.assertNotLogged(Level.Error)
```

### Attempts: recover or fail

Code that tries something and then either falls back or gives up can say so with `attempt`. It is a span whose close line reports how the work ended, with a badge:

```kotlin
val config = log.attempt("load config", "path" to path, recover = { e -> Config.defaults() }) {
    readConfig(path)
}
log.attempt("apply bundle") { apply(bundle) }        // no recover: FAILED, and the exception is rethrown
log.attempt("sync") { span ->                        // code that catches its own exceptions
    try { push() } catch (e: IOException) { span.recovered(e, "via" to "retry queue"); enqueue() }
}
log.attempt("connect", retries = 2, backoff = 200.milliseconds, recover = { offline() }) { dial() }
```

```
 WARN [RECOVERED] load config{path=/x} app: close elapsed=3.1ms error="IOException: no such file"
ERROR [FAILED] apply bundle app: close elapsed=1.2ms error="IllegalStateException: signature expired"
```

| Outcome | When | Logged at |
|---|---|---|
| `OK` | the block returned | the attempt's `level` (default Info), if span events are on |
| `RECOVERED` | the block threw and `recover` returned, or `span.recovered(e)` was called | `recoveredLevel`, default Warn |
| `FAILED` | the block threw with no `recover`, or `recover` threw too | `failedLevel`, default Error |

- **The levels are yours to choose:** set the defaults with `recoveredLevel` and `failedLevel` in `install { }` or `update { }`, or pass them to one call. They take an `OutcomeLevel`: Info, Warn or Error. Trace and Debug are left out on purpose, so an everyday filter never hides that something went wrong.
- **A recovery or failure is always logged** when its level passes the filters, even with `spanEvents = SpanEvents.None` or a span level that is filtered out.
- **Logging never changes what the code does:** `recover` and retries run the same whether or not anything is shown.
- **Cancellation is passed on untouched.** A cancelled coroutine neither failed nor recovered, so its attempt has no outcome.
- The outcome is the record field `outcome`. It is exported over OTLP, so tracemark-server shows the same badge.

### Bound fields and rate limits

```kotlin
val session = log.withFields("session" to id)          // adds session=… to every record it makes
session.info("signed in", "user" to 7)                  // signed in user=7 session=a1f3

log.atMostEvery(5.seconds, "queue full")?.warn("queue full", "depth" to n)  // at most once per 5 s
log.once("legacy-api")?.warn("legacy API used")                            // only the first time
```

`atMostEvery` and `once` return the logger or null, so `?.` skips the call. When records were skipped, the next one carries `suppressed=N`. Keys are per logger name. Use fixed keys, because each one is remembered; `resetRateLimits()` forgets them, for tests.

### Coroutines

Core spans follow the thread. With `tracemark-coroutines`, a span follows the coroutine instead, across suspensions and thread switches, and child coroutines sit inside it:

```kotlin
implementation("com.github.T342guy.tracemark:tracemark-coroutines:0.1.0")

log.withSpan("download", "bundle" to 9) {             // suspend form of span { }
    withContext(Dispatchers.IO) { log.info("on an IO thread") }  // still inside download{bundle=9}
}
log.withAttempt("fetch", retries = 2, backoff = 1.seconds, recover = { cached() }) { fetch() }  // suspend attempt
scope.launch(currentSpanContext()) { … }               // carry a blocking span { } into a new coroutine
scope.launch(span.asContextElement()) { … }            // or any span
```

## Sending logs to the server (OTLP)

**On the computer**, start the server:

```sh
./gradlew :tracemark-server:installDist
tracemark-server/build/install/tracemark-server/bin/tracemark-server            # 127.0.0.1:4318
tracemark-server/build/install/tracemark-server/bin/tracemark-server --host 0.0.0.0 --token s3cret --spans --metrics
```

**In the app**, add the exporter:

```kotlin
implementation("com.github.T342guy.tracemark:tracemark-otlp:0.1.0")

Tracemark.install(context) {
    console()
    otlp {
        endpoint = "http://192.168.1.20:4318"       // or http://127.0.0.1:4318 with adb reverse
        token = "s3cret"
        interval = 2.seconds
        heartbeat = 5.seconds                       // default; Duration.ZERO turns it off
    }
}
```

**How the exporter behaves:**
- It batches records on a worker thread.
- It drops records when its queue is full, and never blocks the app. `Tracemark.otlpSink?.dropped` and `?.failedSends` count what was lost.
- When it has had nothing to send for `heartbeat`, it posts a heartbeat: a logs request with no records, carrying its `dropped` and `failedSends` counts. When it closes, it sends a last one that says goodbye. Any OpenTelemetry collector accepts heartbeats and ignores them. A failed heartbeat loses no data, so it is not counted in `failedSends`.
- Each exporter sends a random `service.instance.id`, so the server can tell two copies of one app apart (for example two emulators behind `adb reverse`) and refuse the second while the first is connected.
- Because it sends standard OTLP/HTTP JSON, any OpenTelemetry collector can receive it too, for example Grafana Alloy, or Jaeger behind an OTel collector.

**How the server behaves:**
- By default it binds to `127.0.0.1`, so only your computer can reach it.
- `--host 0.0.0.0` lets phones on your network reach it. Use `--token` when you do.
- **It accepts one app at a time.** While an app is sending or heartbeating, requests from any other app get `409 Conflict`, and the server prints `✖ refused <app> from <address>: <app> is already connected` (once a minute per app, not on every request). The other app gets in as soon as the first one says goodbye (its exporter closes), or is lost after three missed heartbeats. `--service NAME` goes further: it accepts only the app whose `service.name` is `NAME`, and answers others with `403`.
- It keeps track of the connected app. OTLP/HTTP has no lasting connection, so an app counts as connected while its requests or heartbeats arrive:
  - It prints a line when an app connects, reconnects or disconnects, when it is lost (silent for three heartbeat intervals, or 15 s for senders that send no heartbeats), and when the app reports dropped records.
  - In a terminal, the bottom line stays as a footer showing the app with its address, heartbeat count, records, recovered (⚠) and failed (✖) attempts, and when it was last heard from: `● tracemark-demo 192.168.1.5 ♥42 · 1.2k rec ⚠2 ✖1 · 2s ago`. An app that left or was lost stays listed, dimmed, for a minute. `--status never` turns the footer off; when output is piped there is no footer.
  - `GET /status` returns the same as JSON, and needs the token when one is set.
- Other options:
  - `--save out.jsonl` keeps everything it receives.
  - `--format compact|pretty|json` changes how lines are printed.
  - `--level warn` hides records below that level.
  - `--filter "info,net=warn,core.Bundle=trace,[connect]=debug"` sets levels per nickname and per span, in the same syntax as `TRACEMARK_LOG`, so the server can filter exactly like the app.
  - `tracemark-server view out.jsonl` prints a file saved with `--save` (or written by an app's JSON file sink) in color, with the same `--format`, `--level` and `--filter` options.
  - `--help` lists everything.

**Reaching the server from a phone on USB without the network:** run `adb reverse tcp:4318 tcp:4318` and use `http://127.0.0.1:4318` as the endpoint.

The app needs the `INTERNET` permission. It also needs to allow cleartext HTTP to that host, with a network security config, because Android blocks plain `http://` by default.

## Tracemark compared with tracing

| tracing | Tracemark |
|---|---|
| `info!(id = 42, "verified")` | `log.info("verified", "id" to 42)` |
| `target: "core::bundle"` | nickname `core.BundleVerifier` |
| `#[instrument]`, `span.in_scope` | `log.span("name", fields) { }` |
| `Instrument` for futures | `log.withSpan("name") { }` in `tracemark-coroutines` |
| `Span::current()`, `span.record()` | `Span.current()`, `span.record()` |
| `EnvFilter` / `RUST_LOG` | `rules { }`, `TRACEMARK_LOG` |
| `LevelFilter::OFF`, `-v`/`-q` | `Level.Off`, `verbosity()` |
| per-layer filters | `level` and `rules { }` inside each sink |
| `reload` handle | `Tracemark.update { }` |
| `fmt` full / compact / pretty / json | `Format.Full / Compact / Pretty / Json` |
| `with_thread_names`, `with_file`, `with_ansi`, `without_time`, timers | `showThreads`, `showLocation`, `colors`, `time = Time.None`, `Time.Local / Utc / Uptime` |
| `FmtSpan::CLOSE` | `spanEvents = SpanEvents.Close` |
| `tracing-appender` rolling + `non_blocking` | `file { rotate; keep }`, `async = true` |
| `tracing-test` | `captureLogs { }` |
| `tracing-opentelemetry` | `tracemark-otlp` |

## Using it in QuitLock

- **Adding it:** add the JitPack repository (limited to `com.github.T342guy.tracemark`) and depend on `com.github.T342guy.tracemark:tracemark:0.1.0`. `android/core` gets the JVM artifact, and `android/app` gets the Android one, which writes to Logcat.
- **Nicknames:** call `rootPackage("org.quitlock")` so names read `core.BundleVerifier`.
- **No networking in the app:** QuitLock's app must **never** depend on `tracemark-otlp`. Invariant 4 forbids networking code there, and `scripts/check-invariants.sh` enforces it. The core `tracemark` artifact contains no networking code.
- **No browsing data in logs:** log messages and fields must never include browsing or app-use data. That is also invariant 4.
- **Trying unreleased changes:** use a composite build, so Gradle builds Tracemark from source in place of the JitPack artifact. Do not commit it, because QuitLock's CI has no sibling folder. In `android/settings.gradle.kts` (the path is relative to `Quitlock/android/`):

  ```kotlin
  includeBuild("../../tracemark") {
      // Built locally the group is dev.t342.tracemark, so name the JitPack coordinates explicitly.
      dependencySubstitution {
          substitute(module("com.github.T342guy.tracemark:tracemark")).using(project(":tracemark"))
      }
  }
  ```

## Building

You need JDK 17 or newer and the Android SDK (`sdk.dir` in `local.properties`, which is not committed).

```sh
./gradlew build                        # compiles JVM + Android; runs the tests on the JVM and on the Android variant (host tests)
./gradlew :samples:demo:run            # the tour (FORCE_COLOR=1 for colors through Gradle)
./gradlew publishToMavenLocal          # ~/.m2/repository/dev/t342/tracemark/
```

The versions match QuitLock: Kotlin 2.4.21, Gradle 9.9.1, AGP 9.5.1 (with the `com.android.kotlin.multiplatform.library` plugin), JVM 17, minSdk 29, compileSdk 37.

## Not tested yet

These have not been tested. They are listed here rather than claimed to work.

- **Other Kotlin targets (iOS, macOS, native, JS, Wasm):** `commonMain` uses no platform APIs, so a new target needs only the actuals in `Platform.kt`. None of these targets are built yet, and Apple targets need a Mac. On JS, `logger<T>()` may need `simpleName`, because `qualifiedName` is limited there.
- **Android on a real phone:**
  - The shared tests also run against the Android build, but on the build machine with stub Android classes. Logcat output, files in `Android/data/…/Documents`, and `DumpTarget.PublicDocuments` through MediaStore compile against SDK 37 but have not run on a device.
  - Whether `Android/data` can be seen over USB differs between phones.
- **A phone sending to the server over Wi-Fi.** The exporter and server are tested together on one machine only.
- **`tracemark-coroutines` on Android:** its tests run on the JVM only. The Android variant compiles but has not run on a device.
- **An SLF4J bridge**, for libraries that log through SLF4J, does not exist yet.

## License

Apache-2.0. See [LICENSE](LICENSE).
