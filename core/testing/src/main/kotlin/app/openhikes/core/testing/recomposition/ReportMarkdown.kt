package app.openhikes.core.testing.recomposition

private const val APP_PACKAGE = "app.openhikes."
private const val UNDER = "under "

/** A composable's name without the package every one of them shares. */
internal fun shortName(name: String): String = name.removePrefix(APP_PACKAGE)

/** A code span that is safe in a table cell and cannot be closed by the text it holds. */
internal fun code(text: String): String = "`" + text.replace('`', '\'').replace("|", "\\|") + "`"

/** `State<Int>, invalidate() under app.openhikes.X (X.kt:1)` with each name as code. */
internal fun reasonText(reason: String): String {
    val causes = reason.substringBefore(UNDER).trim()
    val above = reason.substringAfter(UNDER, "")
    return listOfNotNull(
        causes.takeIf { it.isNotEmpty() }?.split(", ")?.joinToString(", ", transform = ::code),
        above.takeIf { it.isNotEmpty() }?.let { "under ${code(shortName(it))}" }
    ).joinToString(" ")
}

internal fun StringBuilder.appendMore(left: Int) {
    if (left <= 0) return
    appendLine()
    appendLine("…and $left more, in `recompositions.tsv`.")
}
