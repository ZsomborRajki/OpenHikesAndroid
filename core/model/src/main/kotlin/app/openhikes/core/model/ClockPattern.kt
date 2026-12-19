package app.openhikes.core.model

/**
 * Keeps a clock time's day period (AM/PM) on the same line as its digits.
 *
 * Locale patterns from ICU's best-pattern generator may separate the day period (`a`, `b`, `B`)
 * with a plain space (layoutlib's and Robolectric's ICU do), so a narrow watch line could wrap
 * "8:10 AM" into "8:10" and "AM". Each unquoted space beside a day-period field becomes a narrow
 * no-break space (U+202F), the separator CLDR itself uses on devices; quoted literals and every
 * other space are left alone.
 */
object ClockPattern {
    private const val NARROW_NO_BREAK_SPACE = '\u202F'
    private const val DAY_PERIOD_FIELDS = "abB"

    fun keepDayPeriodTogether(pattern: String): String {
        val result = StringBuilder(pattern)
        var quoted = false
        pattern.forEachIndexed { index, char ->
            when {
                char == '\'' -> quoted = !quoted
                quoted || char != ' ' -> Unit
                pattern.getOrNull(index - 1).isDayPeriod() || pattern.getOrNull(index + 1).isDayPeriod() ->
                    result.setCharAt(index, NARROW_NO_BREAK_SPACE)
            }
        }
        return result.toString()
    }

    private fun Char?.isDayPeriod(): Boolean = this != null && this in DAY_PERIOD_FIELDS
}
