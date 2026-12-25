package app.openhikes.core.common

import java.text.BreakIterator
import java.util.Locale

/**
 * Dual ceiling on free text: human-perceived extended grapheme clusters and UTF-8 byte length.
 */
data class TextBound(val characters: Int) {
    val utf8Bytes: Int
        get() = characters * BYTES_PER_CHARACTER

    companion object {
        private const val BYTES_PER_CHARACTER = 4
        private const val TITLE_CHARACTERS = 128
        private const val CREDIT_CHARACTERS = 64
        private const val NOTES_CHARACTERS = 4096
        private const val KEYWORDS_CHARACTERS = 256

        val TITLE = TextBound(TITLE_CHARACTERS)
        val CREDIT = TextBound(CREDIT_CHARACTERS)
        val NOTES = TextBound(NOTES_CHARACTERS)
        val KEYWORDS = TextBound(KEYWORDS_CHARACTERS)
    }
}

/**
 * Trims and bounds free text strictly on extended grapheme cluster boundaries (UAX #29).
 *
 * `java.text.BreakIterator` finds them on JDK 20+ and, through ICU, on Android, so this module
 * needs nothing of Android's for it.
 */
object BoundedText {
    fun bounded(raw: String?, bound: TextBound): String? = bounded(raw, bound.characters, bound.utf8Bytes)

    /**
     * Like the [TextBound] form, with the two ceilings given apart: for text that shares one
     * bound with a fixed part, such as a title's stem before a suffix it must keep.
     */
    fun bounded(raw: String?, maxCharacters: Int, maxUtf8Bytes: Int): String? {
        val trimmed = raw?.trim()
        if (trimmed.isNullOrEmpty()) return null

        val result = trimmed.substring(0, endWithin(trimmed, maxCharacters, maxUtf8Bytes)).trim()
        return result.ifEmpty { null }
    }

    fun boundedOrEmpty(raw: String?, bound: TextBound): String = bounded(raw, bound).orEmpty()

    /** Whether all of [text] is within [bound] as it stands, the whitespace at its ends counted in. */
    fun fits(text: String, bound: TextBound): Boolean =
        endWithin(text, bound.characters, bound.utf8Bytes) == text.length

    /** The end of the editable prefix, preserving whitespace until the text is saved. */
    fun prefixLength(text: String, bound: TextBound): Int = endWithin(text, bound.characters, bound.utf8Bytes)

    /** Where the last whole grapheme cluster of [text] within both ceilings ends. */
    private fun endWithin(text: String, maxCharacters: Int, maxUtf8Bytes: Int): Int {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)

        var clusterCount = 0
        var utf8ByteCount = 0
        var cutEnd = 0
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val cluster = text.substring(start, end)
            val clusterBytes = cluster.toByteArray(Charsets.UTF_8).size
            if (clusterCount >= maxCharacters || utf8ByteCount + clusterBytes > maxUtf8Bytes) {
                break
            }
            clusterCount += 1
            utf8ByteCount += clusterBytes
            cutEnd = end
            start = end
            end = iterator.next()
        }
        return cutEnd
    }
}
