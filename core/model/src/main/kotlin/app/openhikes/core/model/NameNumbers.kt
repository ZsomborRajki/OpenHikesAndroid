package app.openhikes.core.model

import java.text.Normalizer

/**
 * The rule every A–Z order of names shares: a number inside a name counts by its value, so
 * "Stage 2" comes before "Stage 10".
 *
 * [key] does the work once per name and leaves an ordinary string, in which each number is written
 * as how many digits it has and then those digits: 2 as `12`, 10 as `210`. Comparing two keys as
 * text, or with a [java.text.Collator], then compares the numbers by value and everything around
 * them as before. A comparator that read the digits itself would have to agree with itself about
 * digits of other scripts, which stand among the letters and yet equal `0`–`9`; text always does.
 *
 * Numbers have no largest length, leading zeros do not count, and a digit of any script counts as
 * its value. "Stage 02" and "Stage 2" therefore get the same key, and the caller's next criterion
 * tells them apart (the date in My Hikes, the same as iOS).
 *
 * Read char by char rather than with regular expressions, which took as long again as the folding:
 * My Hikes makes its keys on the main thread. A name can come from a file or a catalog, so the work
 * grows with its length and no faster.
 */
object NameNumbers {
    private const val DECIMAL = 10
    private const val LONGEST_DIGIT = 9
    private const val LAST_ASCII = '\u007F'

    /** Ends a number without being part of the key. A control character, which no folding touches. */
    private const val APART = '\u001F'

    /** The key that orders [name], folded by [fold], among others made with the same [fold]. */
    fun key(name: String, fold: (String) -> String = { it }): String = numbersByValue(fold(spellOutSigns(name)))

    /**
     * Writes each sign that stands for a number, such as `½`, `²` or `⑩`, out in digits, apart from
     * the digits beside it.
     *
     * Compatibility folding would write them out as well, but against their neighbors, which makes
     * 21 of the 2 in "Stage 2½"; and a caller that does not fold would never see that `⑩` is 10.
     */
    private fun spellOutSigns(name: String): String {
        if (name.all { it <= LAST_ASCII }) return name
        val spelled = StringBuilder(name.length + LONGEST_DIGIT)
        var index = 0
        while (index < name.length) {
            val codePoint = name.codePointAt(index)
            val end = index + Character.charCount(codePoint)
            if (Character.getType(codePoint) == Character.OTHER_NUMBER.toInt()) {
                val digits = Normalizer.normalize(name.substring(index, end), Normalizer.Form.NFKD)
                spelled.append(APART).append(digits).append(APART)
            } else {
                spelled.append(name, index, end)
            }
            index = end
        }
        return spelled.toString()
    }

    private fun numbersByValue(text: String): String {
        val key = StringBuilder(text.length + LONGEST_DIGIT)
        var index = 0
        while (index < text.length) {
            if (Character.digit(text.codePointAt(index), DECIMAL) >= 0) {
                index = key.appendNumber(text, index)
            } else {
                val char = text[index++]
                if (char != APART) key.append(char)
            }
        }
        return key.toString()
    }

    /**
     * Writes the number of [text] that starts at [start], and answers where it ends.
     *
     * The length goes first and says itself where it ends, so a longer number is always the larger
     * one: up to eight digits it is one digit, and each further nine put a `9` in front.
     */
    private fun StringBuilder.appendNumber(text: String, start: Int): Int {
        val lengthAt = length
        var index = start
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val value = Character.digit(codePoint, DECIMAL)
            if (value < 0) break
            if (value > 0 || length > lengthAt) append('0' + value)
            index += Character.charCount(codePoint)
        }
        val digits = length - lengthAt
        insert(lengthAt, "9".repeat(digits / LONGEST_DIGIT) + digits % LONGEST_DIGIT)
        return index
    }
}
