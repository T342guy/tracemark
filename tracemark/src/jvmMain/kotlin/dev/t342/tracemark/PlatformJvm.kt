// JVM-only platform pieces: environment, folders, the terminal and the shutdown hook.
package dev.t342.tracemark

import java.io.File

internal actual fun environmentValue(name: String): String? =
    System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))

internal actual fun defaultAppName(): String = System.getProperty("tracemark.app") ?: "tracemark"

internal actual fun platformConsoleSink(spec: ConsoleSpec): Sink = ConsoleSink(spec.options, spec.stderr)

internal actual fun resolveDirectory(directory: LogDirectory, context: InstallContext): File {
    val home = File(System.getProperty("user.home"))
    val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
    return when (directory) {
        LogDirectory.AppPrivate ->
            if (windows) File(System.getenv("LOCALAPPDATA") ?: home.path, "${context.appName}/logs")
            else File(System.getenv("XDG_STATE_HOME") ?: File(home, ".local/state").path, "${context.appName}/logs")
        else -> File(home, "Documents/${context.appName}/logs")
    }
}

internal actual fun writePublicDocument(fileName: String, text: String, context: InstallContext): String {
    val dir = LogDirectory.Documents.resolve(context)
    return File(dir, fileName).apply { writeText(text) }.absolutePath
}

private var shutdownHookAdded = false

internal actual fun platformInstalled(runtime: LiveConfig) {
    if (runtime.settings.dumpOnCrash) CrashHandler.ensureInstalled()
    synchronized(Tracemark) {
        if (shutdownHookAdded) return
        shutdownHookAdded = true
    }
    // Flush buffered files and async queues when the JVM exits normally.
    java.lang.Runtime.getRuntime().addShutdownHook(Thread({ Tracemark.flush() }, "tracemark-shutdown"))
}
