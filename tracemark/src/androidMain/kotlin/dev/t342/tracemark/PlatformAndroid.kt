// Android platform pieces: Logcat as the console, app folders, MediaStore dumps.
package dev.t342.tracemark

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File

private fun context(context: InstallContext): Context =
    context.platformContext as? Context
        ?: error("Tracemark needs a Context for files on Android: call Tracemark.install(context) { ... }")

internal actual fun environmentValue(name: String): String? =
    System.getenv(name) ?: System.getProperty(name.lowercase().replace('_', '.'))

/** The app's label, such as "QuitLock", or "tracemark" before install(context). */
internal actual fun defaultAppName(): String {
    val ctx = Tracemark.platformContext as? Context ?: return "tracemark"
    return runCatching { ctx.applicationInfo.loadLabel(ctx.packageManager).toString() }.getOrNull()
        ?.replace(Regex("[^A-Za-z0-9._ -]"), "")?.trim()?.ifEmpty { null }
        ?: ctx.packageName
}

internal actual fun platformConsoleSink(spec: ConsoleSpec): Sink = LogcatSink(spec.options)

internal actual fun resolveDirectory(directory: LogDirectory, context: InstallContext): File {
    val ctx = context(context)
    return when (directory) {
        LogDirectory.AppPrivate -> File(ctx.filesDir, "tracemark")
        else -> File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir, "tracemark")
    }
}

/** Saves into the shared Documents/<appName> folder through MediaStore. Needs no permission from Android 10 (API 29). */
internal actual fun writePublicDocument(fileName: String, text: String, context: InstallContext): String {
    val resolver = context(context).contentResolver
    val folder = Environment.DIRECTORY_DOCUMENTS + "/" + context.appName
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
    }
    val uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: error("MediaStore refused the dump")
    (resolver.openOutputStream(uri) ?: error("MediaStore gave no stream")).use { it.write(text.encodeToByteArray()) }
    return "$folder/$fileName"
}

internal actual fun platformInstalled(runtime: LiveConfig) {
    if (runtime.settings.dumpOnCrash) CrashHandler.ensureInstalled()
}

/**
 * Installs Tracemark on Android. The [context] (its application context is kept) lets files
 * and dumps find the app's folders. `console { }` writes to Logcat here.
 */
fun Tracemark.install(context: Context, preset: Preset = Preset.Development, block: TracemarkSettings.() -> Unit = {}) {
    platformContext = context.applicationContext ?: context
    install(preset, block)
}
