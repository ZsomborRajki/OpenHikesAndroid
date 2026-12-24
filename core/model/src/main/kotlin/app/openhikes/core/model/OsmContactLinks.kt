package app.openhikes.core.model

private const val DECIMAL_RADIX = 10
private const val FULLWIDTH_PLUS = 0xFF0B
private const val DIALED_PUNCTUATION = "./·'’−"

/** E.164's longest number, without the `00` before it. More digits are two numbers run together. */
private const val MAXIMUM_DIGITS = 15

/** `112` is a number a tag can hold. */
private const val MINIMUM_DIGITS = 3

/**
 * The fewest for a number with its country code, one with something written after it, or one between
 * commas: `+49`, `1-800-HIKING` or `08652, 4350` is cut short, not a number.
 */
private const val MINIMUM_DIGITS_WHEN_DOUBTFUL = 7

private const val INTERNATIONAL_PREFIX = "00"
private const val MAXIMUM_COUNTRY_CODE_DIGITS = 3

/**
 * The countries whose own numbers begin with a zero that is dialed from abroad too: Italy,
 * San Marino, Benin, Ivory Coast and Congo.
 */
private val COUNTRY_CODES_KEEPING_ZERO = setOf("39", "378", "229", "225", "242")

/** A plus right after a digit starts nothing: `4350+12` is an extension. */
private val INTERNATIONAL_NUMBER = Regex("""(?<![0-9])\+[0-9() ]*""")
private val NATIONAL_NUMBER = Regex("""[0-9][0-9() ]*""")
private val BRACKETED_ZERO = Regex("""\( *0 *\)""")

/**
 * What stands between the pages of a list. A semicolon or space that no address follows can be part
 * of the address before it.
 */
private val PAGE_SEPARATOR = Regex("""(?:;\s*|,?\s+)(?=https?://|www\.)""", RegexOption.IGNORE_CASE)

private val WEB_SCHEMES = setOf("http", "https")

/**
 * An address as its scheme and the rest. The host is letters, digits, dots and hyphens of any
 * script: a semicolon there is a list whose second item has no scheme, and a user name before an
 * `@` only ever hides where a page is.
 */
private val ADDRESS = Regex("""([A-Za-z]+)(://[\p{L}\p{N}][\p{L}\p{M}\p{N}._-]*(?::[0-9]+)?(?:[/?#].*)?)""")

/**
 * Where the phone numbers and websites in OpenStreetMap's tags lead.
 *
 * The tags are free text written by strangers, and one tag can hold a list, separated by
 * semicolons. A value that gives no safe link gives none, and is shown as text: that costs a tap,
 * and a wrong number costs a call.
 */
object OsmContactLinks {
    /**
     * The first number of [phoneTag] that can be told from the rest of it, as `tel:` and nothing but
     * ASCII digits and a leading plus. No `*` or `#` ever gets in, so no link is a dial code.
     */
    fun dialLink(phoneTag: String): String? =
        phoneTag.split(';').firstNotNullOfOrNull(::firstNumber)?.let { number -> "tel:$number" }

    /**
     * The first `http` or `https` page of [websiteTag]. Its scheme comes in lowercase, the only case
     * in which Android finds a browser for it.
     */
    fun webPage(websiteTag: String): String? = websiteTag.split(PAGE_SEPARATOR).firstNotNullOfOrNull(::pageAt)

    private fun pageAt(address: String): String? {
        val (scheme, rest) = ADDRESS.matchEntire(address.trim())?.destructured ?: return null
        return scheme.lowercase().takeIf(WEB_SCHEMES::contains)?.plus(rest)
    }

    /** Some lists are written with commas or line breaks, which can also stand inside a number: `08652, 4350`. */
    private fun firstNumber(item: String): String? {
        val parts = item.split(',', '\n')
        return parts.firstNotNullOfOrNull { part -> dialableNumber(part, isPart = parts.size > 1) }
    }

    private fun dialableNumber(text: String, isPart: Boolean): String? {
        val keys = telephoneKeys(text)
        val international = INTERNATIONAL_NUMBER.find(keys)
        val number = international ?: NATIONAL_NUMBER.find(keys) ?: return null
        val start = number.range.first
        // `*3639` is a short code of its own, and `#31#` before a number hides who calls.
        val isDialCode = start > 0 && keys[start - 1] == '*'
        val digits = digits(number.value, isInternational = international != null)

        val isDoubtful = isPart || international != null || number.range.last != keys.lastIndex
        val fewest = if (isDoubtful) MINIMUM_DIGITS_WHEN_DOUBTFUL else MINIMUM_DIGITS
        return when {
            isDialCode || digits.length < fewest -> null
            digits.removePrefix(INTERNATIONAL_PREFIX).length > MAXIMUM_DIGITS -> null
            international != null -> "+$digits"
            else -> digits
        }
    }

    /**
     * The digits of [number], without the `(0)` that some numbers carry after the country code for
     * callers inside the country.
     */
    private fun digits(number: String, isInternational: Boolean): String {
        val zero = BRACKETED_ZERO.find(number)
        val before = number.substring(0, zero?.range?.first ?: number.length).filter(Char::isDigit)
        val countryCode = when {
            isInternational -> before
            before.startsWith(INTERNATIONAL_PREFIX) -> before.removePrefix(INTERNATIONAL_PREFIX)
            else -> ""
        }
        val dropsZero = countryCode.length in 1..MAXIMUM_COUNTRY_CODE_DIGITS &&
            countryCode !in COUNTRY_CODES_KEEPING_ZERO
        val dialed = if (zero != null && dropsZero) number.removeRange(zero.range) else number
        return dialed.filter(Char::isDigit)
    }

    /**
     * [text] with each character as what it means in a phone number: an ASCII digit whatever script
     * it is written in, a plus, a bracket, a space for the punctuation written between digits, a `*`
     * for either key of a dial code, and an `x` for everything that ends a number.
     */
    private fun telephoneKeys(text: String): String = buildString {
        text.codePoints().forEach { codePoint -> append(telephoneKey(codePoint)) }
    }

    private fun telephoneKey(codePoint: Int): Char {
        val digit = Character.digit(codePoint, DECIMAL_RADIX)
        return when {
            digit >= 0 -> '0' + digit
            codePoint == '+'.code || codePoint == FULLWIDTH_PLUS -> '+'
            codePoint == '*'.code || codePoint == '#'.code -> '*'
            DIALED_PUNCTUATION.any { it.code == codePoint } -> ' '
            else -> when (Character.getType(codePoint).toByte()) {
                Character.START_PUNCTUATION -> '('
                Character.END_PUNCTUATION -> ')'
                Character.DASH_PUNCTUATION, Character.FORMAT, Character.SPACE_SEPARATOR -> ' '
                else -> 'x'
            }
        }
    }
}
