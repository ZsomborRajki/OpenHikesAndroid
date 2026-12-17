package app.openhikes.core.common.links

/**
 * A shared hike's texts as the screen may draw them. The reader already bounds them, but they come
 * from whoever made the link: a bidirectional embedding, override or isolate is dropped, so a name
 * cannot reorder the words drawn around it, and a control character becomes a space, so a name or
 * title cannot stretch over many lines. Notes keep their line breaks.
 */
object SharedHikeText {
    /** [text] on one line, or `null` when nothing visible is left. */
    fun line(text: String?): String? = clean(text, keepLineBreaks = false)

    /** [text] with its line breaks kept (`\r\n` and `\r` as `\n`), or `null` when nothing visible is left. */
    fun paragraphs(text: String?): String? = clean(text?.replace("\r\n", "\n"), keepLineBreaks = true)

    private fun clean(text: String?, keepLineBreaks: Boolean): String? {
        if (text == null) return null
        val cleaned = buildString(text.length) {
            text.codePoints().forEach { codePoint ->
                when {
                    codePoint in BIDI_EMBEDDINGS || codePoint in BIDI_ISOLATES -> Unit
                    keepLineBreaks && (codePoint == LINE_FEED || codePoint == CARRIAGE_RETURN) -> append('\n')
                    Character.isISOControl(codePoint) || codePoint in LINE_SEPARATORS -> append(' ')
                    else -> appendCodePoint(codePoint)
                }
            }
        }.trim()
        val result = if (keepLineBreaks) cleaned else cleaned.replace(SPACE_RUN, " ")
        return result.ifBlank { null }
    }

    private val BIDI_EMBEDDINGS = 0x202A..0x202E
    private val BIDI_ISOLATES = 0x2066..0x2069
    private val LINE_SEPARATORS = 0x2028..0x2029
    private const val LINE_FEED = 0x0A
    private const val CARRIAGE_RETURN = 0x0D
    private val SPACE_RUN = Regex(" {2,}")
}
