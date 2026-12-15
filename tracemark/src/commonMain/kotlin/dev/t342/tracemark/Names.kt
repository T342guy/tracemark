// Nicknames: how loggers are named, and how those names are shown.
// Names are dotted like Kotlin packages (`core.BundleVerifier`), and the dots
// form a hierarchy for filtering, so a rule for `core` covers everything under it.
package dev.t342.tracemark

/** How a nickname is displayed. Filtering always uses the full name. */
enum class Nicknames {
    /** `core.BundleVerifier` */
    Full,

    /** `BundleVerifier` */
    Short,

    /** `c.BundleVerifier`: every segment but the last cut to its first letter. */
    Abbreviated,
}

internal object Names {
    /**
     * The name of a logger made from a class: its qualified name without the longest
     * matching root package. `org.quitlock.core.BundleVerifier` with root `org.quitlock`
     * becomes `core.BundleVerifier`.
     */
    fun derive(qualifiedName: String, rootPackages: List<String>): String {
        val root = rootPackages
            .filter { qualifiedName.startsWith("$it.") }
            .maxByOrNull { it.length }
            ?: return qualifiedName
        return qualifiedName.substring(root.length + 1)
    }

    /** True if [name] is [prefix] or sits under it (`core` covers `core.delay.Clock`, not `corex`). */
    fun covers(prefix: String, name: String): Boolean =
        name == prefix || (name.length > prefix.length && name.startsWith(prefix) && name[prefix.length] == '.')

    fun display(nickname: String, style: Nicknames): String = when (style) {
        Nicknames.Full -> nickname
        Nicknames.Short -> nickname.substringAfterLast('.')
        Nicknames.Abbreviated -> {
            val parts = nickname.split('.')
            if (parts.size == 1) nickname
            else parts.dropLast(1).joinToString(".", postfix = ".") { it.take(1) } + parts.last()
        }
    }
}
