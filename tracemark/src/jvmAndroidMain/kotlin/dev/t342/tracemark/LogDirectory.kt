// Where log files and dumps are written. Chosen in code; Documents is the default.
package dev.t342.tracemark

import java.io.File
import java.io.OutputStream

/** A folder for log files. */
sealed interface LogDirectory {
    /**
     * The default. Android: the app's own Documents folder
     * (`Android/data/<package>/files/Documents/tracemark`), no permission needed.
     * JVM: `~/Documents/<appName>/logs`.
     */
    data object Documents : LogDirectory

    /** Private to the app. Android: `files/tracemark`. JVM: `~/.local/state/<appName>/logs` (or `%LOCALAPPDATA%` on Windows). */
    data object AppPrivate : LogDirectory

    /** Any folder. */
    data class Custom(val path: String) : LogDirectory
}

/** Where [Tracemark.dump] writes. */
sealed interface DumpTarget {
    /** Same folder as [LogDirectory.Documents]. */
    data object Documents : DumpTarget

    /** Same folder as [LogDirectory.AppPrivate]. */
    data object AppPrivate : DumpTarget

    /**
     * Android: the shared `Documents/<appName>` folder, through MediaStore, where file managers and
     * a computer over USB can see it. No permission needed from Android 10. On the JVM, the same as [Documents].
     */
    data object PublicDocuments : DumpTarget

    /** A folder of your choosing. */
    data class Custom(val path: String) : DumpTarget

    /** Any stream, such as a socket or a share sheet's output. Not closed afterwards. */
    class Stream(val out: OutputStream) : DumpTarget
}

/** The folder for [directory] on this platform, created if missing. */
internal expect fun resolveDirectory(directory: LogDirectory, context: InstallContext): File

internal fun LogDirectory.resolve(context: InstallContext): File = when (this) {
    is LogDirectory.Custom -> File(path)
    else -> resolveDirectory(this, context)
}.also { it.mkdirs() }
