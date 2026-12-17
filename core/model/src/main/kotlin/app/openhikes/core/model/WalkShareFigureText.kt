package app.openhikes.core.model

/**
 * A figure on the share card split into its numbers and its units, so the card can draw "11" large
 * and "km" small beside it.
 *
 * The figures arrive as the app formats them everywhere else ("11 km", "3h 50m", "2.8 km/h",
 * "62%"), already in the reader's units and language, and nothing here formats again: it only says
 * which characters of that text are the number. A unit drawn at the number's size was the widest
 * thing in the box, and four figures could not stand in one row.
 */
object WalkShareFigureText {
    /** A stretch of a figure's text that is all number or all unit. */
    data class Run(val text: String, val isNumber: Boolean)

    /**
     * What may stand between two digits and still be part of the number: a decimal or grouping
     * mark, or a clock's colon.
     */
    private val joiners: Set<Char> = setOf('.', ',', ':', '’', '\'', '٫', '٬')

    /**
     * [value] as runs, in order, which joined give [value] back.
     *
     * A digit is number. So is a mark or a space with a digit on each side, which keeps "2.8",
     * "1,234" and "1 234" whole, and leaves the space of "11 km" and of "3h 50m" with the unit.
     */
    fun runs(value: String): List<Run> {
        val runs = ArrayList<Run>()
        val builder = StringBuilder()
        var current: Boolean? = null
        for (index in value.indices) {
            val character = value[index]
            val isNumber = character.isDigit() ||
                (
                    (character in joiners || character.isWhitespace()) &&
                        index > 0 &&
                        index < value.lastIndex &&
                        value[index - 1].isDigit() &&
                        value[index + 1].isDigit()
                    )
            if (current != null && current != isNumber) {
                runs.add(Run(text = builder.toString(), isNumber = current))
                builder.clear()
            }
            builder.append(character)
            current = isNumber
        }
        if (current != null) runs.add(Run(text = builder.toString(), isNumber = current))
        return runs
    }
}
