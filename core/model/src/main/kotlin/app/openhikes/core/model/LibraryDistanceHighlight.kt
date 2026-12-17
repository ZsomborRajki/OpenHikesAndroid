package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.max

/**
 * Whether this year so far is ahead of last year as far as last year had got by this day.
 *
 * A year of hiking is a sum, and a sum in March held against a whole year says only that it is
 * March. So last year is cut at this moment one year back ([LibraryTotals.lastYearByNow]), as
 * this year is at the moment it is summed ([LibraryTotals.thisYear]), and the two distances are
 * what was walked by the same day of each.
 *
 * A value, so that what the sentence claims is asserted without a screen: when there is nothing
 * to say, and how near two years have to be before they are called level.
 */
data class LibraryDistanceHighlight(
    val standing: Standing,
    /** This year so far: nothing dated after the moment it was summed at. */
    val thisYearMeters: Double,
    /** Last year by this day. */
    val lastYearMeters: Double
) {
    enum class Standing {
        AHEAD,
        BEHIND,
        LEVEL
    }

    /** How much of the longer bar's length each year's bar is, from 0 to 1. */
    val thisYearShare: Double
        get() = thisYearMeters / max(thisYearMeters, lastYearMeters)

    val lastYearShare: Double
        get() = lastYearMeters / max(thisYearMeters, lastYearMeters)

    companion object {
        /**
         * How near the shorter year has to come to the longer before the two are called level,
         * as a share of the longer. A hike more or less in several hundred kilometers is not a
         * year ahead or behind.
         */
        const val LEVEL_TOLERANCE = 0.05

        /**
         * `null` when there is nothing to hold against anything: a hiker with nothing walked last
         * year, and a day by which neither year has an outing in it.
         */
        fun of(totals: LibraryTotals): LibraryDistanceHighlight? {
            if (totals.lastYear.outings == 0) return null
            val now = totals.thisYear.distanceMeters
            val then = totals.lastYearByNow.distanceMeters
            val longer = max(now, then)
            if (!(longer > 0.0)) return null
            val standing = when {
                abs(now - then) <= LEVEL_TOLERANCE * longer -> Standing.LEVEL
                now > then -> Standing.AHEAD
                else -> Standing.BEHIND
            }
            return LibraryDistanceHighlight(standing = standing, thisYearMeters = now, lastYearMeters = then)
        }
    }
}
