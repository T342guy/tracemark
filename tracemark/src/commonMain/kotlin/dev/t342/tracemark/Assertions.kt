// Checks for records in tests, made to read well after captureLogs { }:
// records.assertLogged(Level.Warn, "signature", "id" to 4).
package dev.t342.tracemark

/**
 * The first record at [level] (any level if null) whose message contains [message] (any if null)
 * and that has every one of [fields] with an equal value. Throws [AssertionError] listing what
 * was logged when there is none.
 */
fun List<Record>.assertLogged(level: Level? = null, message: String? = null, vararg fields: Field): Record =
    firstOrNull { it.matches(level, message, fields) }
        ?: throw AssertionError("expected a record ${describe(level, message, fields)}, but got:\n${listing()}")

/** Throws [AssertionError] if any record matches, with the same matching as [assertLogged]. */
fun List<Record>.assertNotLogged(level: Level? = null, message: String? = null, vararg fields: Field) {
    val found = filter { it.matches(level, message, fields) }
    if (found.isNotEmpty()) throw AssertionError("expected no record ${describe(level, message, fields)}, but got:\n${found.listing()}")
}

private fun Record.matches(level: Level?, message: String?, fields: Array<out Field>): Boolean =
    (level == null || this.level == level) &&
        (message == null || this.message.contains(message)) &&
        fields.all { (key, value) -> this.fields.any { it.first == key && it.second == value } }

private fun describe(level: Level?, message: String?, fields: Array<out Field>): String = listOfNotNull(
    level?.let { "at ${it.label}" },
    message?.let { "containing \"$it\"" },
    fields.takeIf { it.isNotEmpty() }?.let { f -> "with " + f.joinToString(" ") { "${it.first}=${it.second}" } },
).joinToString(" ").ifEmpty { "of any kind" }

private fun List<Record>.listing(): String =
    if (isEmpty()) "  (nothing)" else joinToString("\n") { "  " + TextFormatter.format(it, FormatOptions(time = Time.None), ansi = false) }
