package app.openhikes.core.testing.recomposition

private const val APP_PACKAGE = "app.openhikes."

/** A composable's name without the package every one of them shares. */
internal fun shortName(name: String): String = name.removePrefix(APP_PACKAGE)

internal fun isOfTheApp(name: String): Boolean = name.startsWith(APP_PACKAGE)

/** A code span that is safe in a table cell and cannot be closed by the text it holds. */
internal fun code(text: String): String = "`" + text.replace('`', '\'').replace("|", "\\|") + "`"

/** `State<Int>, invalidate() under app.openhikes.X (X.kt:1)` with each name as code. */
internal fun reasonText(reason: String): String {
    val causes = reason.substringBefore(RecompositionTrace.UNDER).trim()
    val above = reason.substringAfter(RecompositionTrace.UNDER, "")
    return listOfNotNull(
        causes.takeIf { it.isNotEmpty() }?.split(", ")?.joinToString(", ", transform = ::code),
        above.takeIf { it.isNotEmpty() }?.let { "under ${code(shortName(it))}" }
    ).joinToString(" ")
}

/** `, arguments 2, 4 differ`, or nothing when it is not known. */
internal fun argumentsText(arguments: String): String = when {
    arguments.isEmpty() -> ""
    arguments == RecompositionTrace.NO_ARGUMENT -> ", no argument change reported"
    ',' in arguments -> ", arguments $arguments differ"
    else -> ", argument $arguments differs"
}

/** The composable's own state, or what ran it again and with which arguments. */
internal fun causeText(cause: RunCause): String = reasonText(cause.reason) + argumentsText(cause.arguments)

internal fun StringBuilder.appendMore(left: Int) {
    if (left <= 0) return
    appendLine()
    appendLine("…and $left more, in `recompositions.tsv`.")
}
