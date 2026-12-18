package app.openhikes.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * What a row of the library's History says under its trail's name, as figures the list writes in
 * the hiker's language: the day, how far and how long, and for a walk along a saved trail how much
 * of the trail it covered. Apart from the row, which only draws them, so they can be asserted
 * without a view.
 *
 * The month is the section's header, so the day is read in the zone the months were cut in
 * ([LibraryHistory.zoneId]) and always falls in the month the row stands under.
 */
data class LibraryHistoryRowFigures(
    /** The day the activity began, in the history's zone. */
    val day: LocalDate,
    val distanceMeters: Double,
    /** How long it took, or `null` for an activity with no time, which says none. */
    val seconds: Double?,
    /** A walk's share of its trail in whole percent, from 0 to 100; `null` for a clocked hike. */
    val coveredPercent: Int?
) {
    companion object {
        private const val PERCENT_SCALE = 100.0
        private const val MAX_PERCENT = 100

        fun of(entry: LibraryHistory.Entry, zoneId: ZoneId): LibraryHistoryRowFigures = LibraryHistoryRowFigures(
            day = Instant.ofEpochMilli(entry.startedAtEpochMillis).atZone(zoneId).toLocalDate(),
            distanceMeters = entry.distanceMeters.coerceAtLeast(0.0),
            seconds = entry.seconds.takeIf { it.isFinite() && it > 0.0 },
            coveredPercent = entry.walk?.let { wholePercent(it.coveredFraction) }
        )

        /** [fraction] as a whole percent, half up; a fraction that is not a number is none of it. */
        private fun wholePercent(fraction: Double): Int = if (fraction.isFinite()) {
            (fraction.coerceIn(0.0, 1.0) * PERCENT_SCALE).roundToInt().coerceIn(0, MAX_PERCENT)
        } else {
            0
        }
    }
}
