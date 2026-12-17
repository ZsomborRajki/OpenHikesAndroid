package app.openhikes.core.common.links

import java.text.BreakIterator
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Thrown inside the reader when a field breaks its rule, with the field's path and what was
 * wrong; [SharedHikeDocument.read] turns it into an answer, and nothing outside sees it. The
 * reason is for whoever debugs an encoder, never for a hiker.
 */
internal class UnreadableShareDocument(reason: String) : Exception(reason)

internal fun refuse(path: String, problem: String): Nothing = throw UnreadableShareDocument("$path $problem")

/** The bounds of a text, in characters as a reader sees them (extended grapheme clusters). */
internal data class ShareTextRule(val minimum: Int, val maximum: Int)

/**
 * The fields of one JSON object a stranger wrote, each read against its rule as the web reader
 * (`document-fields.ts`) reads it. A key a rule names must be there, even when `null` is allowed.
 */
internal class ShareFields(private val path: String, element: JsonElement?) {
    private val fields: JsonObject = element as? JsonObject ?: refuse(path, "is not an object")

    operator fun get(key: String): JsonElement? = fields[key]

    fun objectAt(key: String): ShareFields = ShareFields("$path.$key", fields[key])

    fun arrayAt(key: String): JsonArray = fields[key] as? JsonArray ?: refuse("$path.$key", "is not an array")

    fun booleanAt(key: String): Boolean {
        val value = fields[key] as? JsonPrimitive
        return when {
            value == null || value.isString -> null
            value.content == "true" -> true
            value.content == "false" -> false
            else -> null
        } ?: refuse("$path.$key", "is not true or false")
    }

    /** A string as written, untrimmed and uncounted, for a codec to read next. */
    fun rawStringAt(key: String): String = stringOf(fields[key]) ?: refuse("$path.$key", "is not a string")

    fun optionalRawStringAt(key: String): String? = if (isNullAt(key)) null else rawStringAt(key)

    /** A string trimmed as the app trims, within [rule]. */
    fun textAt(key: String, rule: ShareTextRule): String {
        val text = trimmedAsTheAppTrims(rawStringAt(key))
        val length = characterCount(text, rule.maximum)
        if (length < rule.minimum || length > rule.maximum) {
            refuse("$path.$key", "is not ${rule.minimum}–${rule.maximum} characters")
        }
        return text
    }

    fun optionalTextAt(key: String, rule: ShareTextRule): String? = if (isNullAt(key)) null else textAt(key, rule)

    /** A finite number at least [minimum]. */
    fun numberAt(key: String, minimum: Double): Double {
        val value = numberOf(fields[key]) ?: refuse("$path.$key", "is not a number")
        if (value < minimum) refuse("$path.$key", "is below $minimum")
        return value
    }

    fun optionalNumberAt(key: String, minimum: Double): Double? = if (isNullAt(key)) null else numberAt(key, minimum)

    private fun isNullAt(key: String): Boolean {
        if (!fields.containsKey(key)) refuse("$path.$key", "is missing")
        return fields[key] is JsonNull
    }

    companion object {
        /**
         * [text] without what the iOS app trims off before measuring it: Swift's
         * `.whitespacesAndNewlines`, Unicode's separators and U+0009 to U+000D and U+0085, and no
         * more. Walked from each end once: a pattern anchored at the end would try every start of
         * a long run of spaces inside a text in turn, and take minutes over one 512 KiB title.
         */
        fun trimmedAsTheAppTrims(text: String): String {
            var start = 0
            var end = text.length
            while (start < end && isAppWhitespace(text[start])) start += 1
            while (end > start && isAppWhitespace(text[end - 1])) end -= 1
            return text.substring(start, end)
        }

        private fun isAppWhitespace(symbol: Char): Boolean = symbol in '\t'..'\r' ||
            symbol == '\u0085' ||
            symbol.category == CharCategory.SPACE_SEPARATOR ||
            symbol.category == CharCategory.LINE_SEPARATOR ||
            symbol.category == CharCategory.PARAGRAPH_SEPARATOR

        fun stringOf(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

        /**
         * JSON's own grammar for a number. The tree parser hands any bare word through as a
         * literal, and Kotlin's own conversion takes `NaN`, `0x1p3`, and `1d`, none of them JSON.
         */
        private val JSON_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        /** A JSON number that is finite, or `null`: a string, `true`, or `1e999` is no number. */
        fun numberOf(element: JsonElement?): Double? = (element as? JsonPrimitive)
            ?.takeIf { it !is JsonNull && !it.isString && JSON_NUMBER.matches(it.content) }
            ?.content
            ?.toDoubleOrNull()
            ?.takeIf { it.isFinite() }

        /** How many characters a reader sees in [text], counting no further than one past [limit]. */
        fun characterCount(text: String, limit: Int): Int {
            val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
            iterator.setText(text)
            iterator.first()
            var count = 0
            while (count <= limit && iterator.next() != BreakIterator.DONE) count += 1
            return count
        }
    }
}
