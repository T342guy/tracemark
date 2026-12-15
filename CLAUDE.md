# CLAUDE.md

Guidance for AI coding agents working on Tracemark, a tracing-style logging library for Kotlin Multiplatform. The README covers how to use it; this file covers how to change it.

## Layout

| Path | What |
|---|---|
| `tracemark/src/commonMain` | All logic: loggers, spans, filters, settings DSL, formatters, metrics, ring buffer. **No platform APIs.** Platform needs go through the expects in `Platform.kt`. |
| `tracemark/src/jvmAndroidMain` | Shared by JVM and Android: actuals, file sink, rotation, dumps, crash handler, async sink |
| `tracemark/src/jvmMain`, `androidMain` | Terminal console and folders (JVM); Logcat, MediaStore and `install(context)` (Android) |
| `tracemark-otlp` | OTLP/HTTP JSON exporter. The only module with client networking code |
| `tracemark-coroutines` | Spans that follow coroutines (`withSpan`, `withAttempt`). The only module that depends on kotlinx.coroutines |
| `tracemark-server` | JVM CLI: OTLP collector that prints with `TextFormatter`, one app at a time; `view` replays saved files |
| `samples/demo` | Runnable tour; keep it working when the API changes |

## Rules

- **Lightweight:** add no runtime dependencies beyond the Kotlin stdlib. JSON and HTTP are hand-written on purpose. The one exception is `tracemark-coroutines`, which exists to hold kotlinx.coroutines so the rest never needs it.
- **Logging must never break the app:**
  - Sinks catch their own errors, and failures are counted, not thrown.
  - Queues drop records rather than block.
  - Nothing in the library logs through Tracemark from inside a sink, because that would loop.
- **The disabled path stays cheap:**
  - `Logger.isEnabled` is a cached lookup keyed by the config version.
  - Do not add locks or allocations before the level check.
- **`commonMain` stays portable,** so iOS, native, JS and Wasm can be added later with only new actuals.
- **QuitLock (`../Quitlock`) uses the core artifact in an Android app that must hold no networking code.** Never add networking to `:tracemark`.
- **Style:**
  - Each file starts with a comment saying what it is for, and public API has KDoc.
  - Files stay small, one concern each.
  - Comments explain why, not what.
- **Tests come with every change.**
  - Use `commonTest` for logic and `jvmTest` for files, dumps and threads.
  - Use `tracemark-server`'s tests for anything that goes over the wire.

## Checks

```sh
./gradlew build                 # JVM + Android compile, all tests, allWarningsAsErrors
./gradlew :samples:demo:run     # look at the output (FORCE_COLOR=1 for colors)
```

Android code compiles against SDK 37 but has not run on a device here. Say so rather than claiming it works.

## Releasing

Releases go out through JitPack (`jitpack.yml`). The git tag is the version consumers write.

1. Set `version` in `build.gradle.kts` to the new version, such as `0.2.0`.
2. Make sure `./gradlew build` passes and CI is green.
3. Tag that commit with the bare version (`git tag 0.2.0`, no `v`) and push the tag.
4. Ask JitPack for the tag at https://jitpack.io/#T342guy/tracemark, or let the first consumer's build trigger it, and check its build log.

On JitPack the group is `com.github.T342guy.tracemark`; everywhere else it is `dev.t342.tracemark`. The root `build.gradle.kts` explains why.

