package app.openhikes.core.model

import java.time.Instant
import java.time.Year
import java.time.ZoneId
import kotlin.math.max

/**
 * Single outing counted toward [LibraryTotals]: either a clocked hike or an unrecorded share
 * of a followed walk along a saved trail.
 */
data class LibraryOuting(
    val hikeId: HikeId,
    /**
     * When the outing began: a clocked hike's first timestamp, never the date saved with it
     * (a GPX file's metadata time can lie hours or days off its stamps), or a walk's start.
     */
    val dateEpochMillis: Long,
    /** Distance summed into totals and compared for Longest (ground covered once for walks). */
    val distanceMeters: Double,
    /** Distance walked across each direction, used as Steepest's denominator. */
    val walkedMeters: Double,
    /** `null` when a walk's trail was redrawn since it was walked. */
    val climbMeters: Double?,
    /**
     * The highest it reached, which Highest is chosen by: a clocked hike's highest point, and the
     * highest on the stretches a walk covered, never its trail's. `null` where that is not known: no
     * height there, or a trail redrawn since it was walked.
     */
    val highestMeters: Double?,
    val movingSeconds: Double,
    val isWalk: Boolean,
    /**
     * Which walk, for a list that opens it ([LibraryHistory]); `null` for a clocked hike, and for
     * a walk whose facts were not read from a stored walk.
     */
    val walkId: String? = null
)

/**
 * Outing candidate eligible for the Longest, Highest, and Steepest records.
 */
data class LibraryRecordCandidate(
    val hikeId: HikeId,
    val title: String,
    val distanceMeters: Double,
    val walkedMeters: Double,
    val climbMeters: Double?,
    val highestMeters: Double?
) {
    val gradient: Double
        get() = if (walkedMeters > 0.0) (climbMeters ?: 0.0) / walkedMeters else 0.0
}

/**
 * Hike metadata extracted off-main for summing [LibraryTotals].
 */
data class LibraryHikeFacts(
    val hikeId: HikeId,
    val title: String,
    val dateEpochMillis: Long,
    val distanceMeters: Double,
    val climbMeters: Double?,
    val highestMeters: Double?,
    val movingSeconds: Double?,
    val clockStartEpochMillis: Long?,
    val clockEndEpochMillis: Long?,
    val isFromCommunity: Boolean = false,
    val footprint: LibraryFootprint? = null
) {
    val hasClock: Boolean
        get() = clockStartEpochMillis != null && clockEndEpochMillis != null

    companion object {
        /**
         * The facts of a finished hike whose line is [route], and whose clock says when it was
         * walked and for how long.
         *
         * The clock is the line's own, from its first stamp to its last. A recording keeps its
         * clock when its line loses it: Edit Route takes the stamps off a line it turns round or
         * begins elsewhere, and the walk the recording wrote of itself ([recordedWalk]) still says
         * when it was walked and for how long. Such a recording counts by that walk's clock and
         * active time, once, as the hike it is (its own walk is never an outing), and is weighed
         * against followed walks over the ground of its whole line, since no stamp is left to say
         * which part of it the clock was the time of. A line with no stamps and no recording's walk
         * is nobody's walk.
         */
        @Suppress("LongParameterList")
        fun of(
            hikeId: HikeId,
            title: String,
            dateEpochMillis: Long,
            distanceMeters: Double,
            isFromCommunity: Boolean,
            route: List<RouteCoordinate>,
            recordedWalk: HikeWalk? = null
        ): LibraryHikeFacts {
            val stats = HikeRouteStatistics.from(distanceMeters, route)
            val lineStart = stats.startEpochMillis
            val lineEnd = stats.endEpochMillis
            val clock = when {
                stats.durationSeconds != null && lineStart != null && lineEnd != null -> WalkedClock(
                    startEpochMillis = lineStart,
                    endEpochMillis = max(lineStart, lineEnd),
                    movingSeconds = stats.movingDurationSeconds ?: stats.durationSeconds,
                    footprint = LibraryFootprint.clockedPartOf(route)
                )
                recordedWalk != null -> WalkedClock(
                    startEpochMillis = recordedWalk.startedAtEpochMillis,
                    endEpochMillis = max(recordedWalk.startedAtEpochMillis, recordedWalk.endedAtEpochMillis),
                    movingSeconds = recordedWalk.activeSeconds,
                    footprint = LibraryFootprint.fromCoordinates(route.map { it.coordinate })
                )
                else -> null
            }
            return LibraryHikeFacts(
                hikeId = hikeId,
                title = title,
                dateEpochMillis = dateEpochMillis,
                distanceMeters = distanceMeters,
                climbMeters = stats.elevationGainMeters,
                highestMeters = stats.maxElevationMeters,
                movingSeconds = clock?.movingSeconds ?: stats.movingDurationSeconds ?: stats.durationSeconds,
                clockStartEpochMillis = clock?.startEpochMillis,
                clockEndEpochMillis = clock?.endEpochMillis,
                isFromCommunity = isFromCommunity,
                footprint = clock?.footprint
            )
        }
    }

    /** When a hike was walked, for how long, and over which ground: see [of]. */
    private class WalkedClock(
        val startEpochMillis: Long,
        val endEpochMillis: Long,
        val movingSeconds: Double?,
        val footprint: LibraryFootprint?
    )
}

/**
 * Walk metadata extracted off-main for summing [LibraryTotals].
 */
data class LibraryWalkFacts(
    val hikeId: HikeId,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val coveredMeters: Double,
    val walkedMeters: Double,
    val activeSeconds: Double,
    val climbMeters: Double,
    val isRecordingsOwn: Boolean,
    val trailHasChanged: Boolean,
    val footprint: LibraryFootprint? = null,
    /** The stored walk's own id, which an outing of this walk is named by; `null` when not read from one. */
    val walkId: String? = null,
    /**
     * How much of its trail the walk covered, from 0 to 1, by the trail's length at the time
     * ([HikeWalk.coveredFraction]). Read by the History's rows and by no figure.
     */
    val coveredFraction: Double = 0.0,
    /**
     * The highest height on the stretches the walk covered, along the line its trail draws now
     * ([RouteProfile.highestMeters]); `null`, which is never the highest, when no point on them has
     * one, and not read when [trailHasChanged], as [climbMeters] is not.
     */
    val highestMeters: Double? = null
)

/**
 * Yearly, prior-year, monthly, and all-time hiking totals plus personal records computed
 * from portable hikes and walk history with same-ground overlap deduplication.
 *
 * Every figure is summed as of one moment, the injected clock's now: an outing that begins
 * after it has not been walked yet, whether a timed GPX stamped ahead or a walk dated by a
 * clock that ran fast. It stays in the library untouched and counts once now reaches its
 * start, which [refreshAtEpochMillis] names. The cut is made before overlap removal, so a
 * clock that has not begun keeps nothing from a walk, and every figure, month, and record is
 * read from the same eligible outings ([outings] with an `asOfEpochMillis`).
 */
data class LibraryTotals(
    val year: Int,
    val previousYear: Int,
    val thisYear: Figures,
    val lastYear: Figures,
    /**
     * Last year as far as it had got by this moment one year back, in the same zone: what
     * [thisYear] so far is fairly held against, where the whole of [lastYear] is months ahead
     * of a year that has just begun. Read from the same eligible outings as [lastYear], so both
     * sides count the same activities.
     *
     * "One year back" is the calendar's: February 29 steps back to February 28, so an outing on
     * a leap day counts from March 1 of the next year, never before its day has passed.
     */
    val lastYearByNow: Figures,
    val allTime: Figures,
    val monthsThisYear: List<MonthDistance>,
    val monthsLastYear: List<MonthDistance>,
    val longest: LibraryRecordCandidate?,
    val highest: LibraryRecordCandidate?,
    val steepest: LibraryRecordCandidate?,
    /**
     * The first moment after the one summed at when these figures stop being true by the
     * passing of time alone: an outing ahead begins, a new month or year starts, or this
     * moment one year back reaches an outing of last year that [lastYearByNow] leaves out.
     */
    val refreshAtEpochMillis: Long,
    /**
     * The moment these figures are summed at. A month of [monthsThisYear] that begins after it
     * has not begun yet ([hasBegun]): its nothing walked is not yet a figure, and the next month
     * to begin is one of the moments [refreshAtEpochMillis] names.
     */
    val asOfEpochMillis: Long
) {
    /** Whether [month] had begun by [asOfEpochMillis]. */
    fun hasBegun(month: MonthDistance): Boolean = month.startEpochMillis <= asOfEpochMillis

    data class Figures(
        val distanceMeters: Double = 0.0,
        val climbMeters: Double = 0.0,
        val movingSeconds: Double = 0.0,
        val outings: Int = 0,
        val trails: Int = 0,
        val outingsWithoutClimb: Int = 0
    ) {
        companion object {
            fun from(outings: List<LibraryOuting>): Figures {
                var distance = 0.0
                var climb = 0.0
                var moving = 0.0
                var withoutClimb = 0
                val trailIds = HashSet<HikeId>()
                for (outing in outings) {
                    distance += outing.distanceMeters
                    val outingClimb = outing.climbMeters
                    if (outingClimb != null) {
                        climb += outingClimb
                    } else {
                        withoutClimb += 1
                    }
                    moving += outing.movingSeconds
                    trailIds.add(outing.hikeId)
                }
                return Figures(
                    distanceMeters = distance,
                    climbMeters = climb,
                    movingSeconds = moving,
                    outings = outings.size,
                    trails = trailIds.size,
                    outingsWithoutClimb = withoutClimb
                )
            }
        }
    }

    data class MonthDistance(
        val monthNumber: Int,
        val startEpochMillis: Long,
        val endEpochMillis: Long,
        val distanceMeters: Double
    )

    data class MonthColumn(val monthNumber: Int, val thisYear: MonthDistance?, val lastYear: MonthDistance?)

    val monthColumns: List<MonthColumn>
        get() {
            val thisByMonth = monthsThisYear.associateBy { it.monthNumber }
            val lastByMonth = monthsLastYear.associateBy { it.monthNumber }
            val allMonths = (thisByMonth.keys + lastByMonth.keys).sorted()
            return allMonths.map { month ->
                MonthColumn(
                    monthNumber = month,
                    thisYear = thisByMonth[month],
                    lastYear = lastByMonth[month]
                )
            }
        }

    companion object {
        const val SAME_GROUND_MARGIN_METERS = 200.0
        const val STEEPEST_MINIMUM_METERS = 1_000.0
        private const val MILLIS_PER_SECOND = 1000.0
        private const val MONTHS_PER_YEAR = 12

        fun compute(
            hikes: List<LibraryHikeFacts>,
            walks: List<LibraryWalkFacts>,
            asOfEpochMillis: Long,
            zoneId: ZoneId
        ): LibraryTotals {
            val allOutings = outings(hikes = hikes, walks = walks, asOfEpochMillis = asOfEpochMillis)
            val nowZoned = Instant.ofEpochMilli(asOfEpochMillis).atZone(zoneId)
            val currentYear = nowZoned.year
            val priorYear = currentYear - 1
            val currentBounds = yearBounds(currentYear, zoneId)
            val priorBounds = yearBounds(priorYear, zoneId)

            val currentOutings = allOutings.filter {
                it.dateEpochMillis >= currentBounds.first && it.dateEpochMillis < currentBounds.second
            }
            val priorOutings = allOutings.filter {
                it.dateEpochMillis >= priorBounds.first && it.dateEpochMillis < priorBounds.second
            }
            val byNow = nowZoned.minusYears(1).toInstant().toEpochMilli()
                .coerceIn(priorBounds.first, priorBounds.second)
            val priorByNow = priorOutings.filter { it.dateEpochMillis <= byNow }
            val nextPriorReached = priorOutings.asSequence()
                .filter { it.dateEpochMillis > byNow }
                .minOfOrNull { it.dateEpochMillis }
                ?.let { firstMomentAYearAfter(it, zoneId) }
                ?.coerceAtLeast(asOfEpochMillis + 1)
            val candidates = buildRecordCandidates(hikes, allOutings)
            val monthsThisYear = bucketMonths(currentYear, currentOutings, zoneId)
            val nextMonthStart = monthsThisYear.firstOrNull { it.startEpochMillis > asOfEpochMillis }
                ?.startEpochMillis
                ?: currentBounds.second
            return LibraryTotals(
                year = currentYear,
                previousYear = priorYear,
                thisYear = Figures.from(currentOutings),
                lastYear = Figures.from(priorOutings),
                lastYearByNow = Figures.from(priorByNow),
                allTime = Figures.from(allOutings),
                monthsThisYear = monthsThisYear,
                monthsLastYear = bucketMonths(priorYear, priorOutings, zoneId),
                longest = candidates.maxWithOrNull(compareBy { it.distanceMeters }),
                highest = candidates.filter { it.highestMeters != null }
                    .maxWithOrNull(compareBy { it.highestMeters ?: Double.NEGATIVE_INFINITY }),
                steepest = candidates.filter {
                    it.distanceMeters >= STEEPEST_MINIMUM_METERS && (it.climbMeters ?: 0.0) > 0.0
                }.maxWithOrNull(compareBy { it.gradient }),
                refreshAtEpochMillis = listOfNotNull(
                    nextStartAfter(hikes, walks, asOfEpochMillis),
                    nextPriorReached,
                    nextMonthStart
                ).min(),
                asOfEpochMillis = asOfEpochMillis
            )
        }

        /**
         * The outings walked by [asOfEpochMillis]: every one [outings] counts that had begun by
         * then, one beginning at that moment included. Hikes whose clock begins later are left
         * out before overlap removal, so a recording still ahead never takes time from a walk.
         */
        fun outings(
            hikes: List<LibraryHikeFacts>,
            walks: List<LibraryWalkFacts>,
            asOfEpochMillis: Long
        ): List<LibraryOuting> {
            val begun = hikes.filter { hike ->
                val start = hike.clockStartEpochMillis
                start == null || start <= asOfEpochMillis
            }
            return outings(hikes = begun, walks = walks).filter { it.dateEpochMillis <= asOfEpochMillis }
        }

        /** Every outing in the library, whenever it began. */
        fun outings(hikes: List<LibraryHikeFacts>, walks: List<LibraryWalkFacts>): List<LibraryOuting> {
            val countedHikes = hikes.filter { it.hasClock && !it.isFromCommunity }
            val clocks = RecordedClocks(
                countedHikes.mapNotNull { hike ->
                    val start = hike.clockStartEpochMillis ?: return@mapNotNull null
                    val end = hike.clockEndEpochMillis ?: return@mapNotNull null
                    RecordedClocks.Clock(
                        startEpochMillis = start,
                        endEpochMillis = max(start, end),
                        footprint = hike.footprint
                    )
                }
            )
            val clockedOutings = countedHikes.map { hike ->
                LibraryOuting(
                    hikeId = hike.hikeId,
                    // Every counted hike has a clock, so the saved date is never reached.
                    dateEpochMillis = hike.clockStartEpochMillis ?: hike.dateEpochMillis,
                    distanceMeters = hike.distanceMeters,
                    walkedMeters = hike.distanceMeters,
                    climbMeters = hike.climbMeters ?: 0.0,
                    highestMeters = hike.highestMeters,
                    movingSeconds = hike.movingSeconds ?: 0.0,
                    isWalk = false
                )
            }
            val followedOutings = walks.mapNotNull { walk ->
                if (walk.isRecordingsOwn) return@mapNotNull null
                val share = unrecordedShare(walk, clocks)
                if (share <= 0.0) return@mapNotNull null
                LibraryOuting(
                    hikeId = walk.hikeId,
                    dateEpochMillis = walk.startedAtEpochMillis,
                    distanceMeters = walk.coveredMeters * share,
                    walkedMeters = walk.walkedMeters * share,
                    climbMeters = if (walk.trailHasChanged) null else walk.climbMeters * share,
                    // Reached or not, whatever share of its hours a clock took.
                    highestMeters = if (walk.trailHasChanged) null else walk.highestMeters,
                    movingSeconds = walk.activeSeconds * share,
                    isWalk = true,
                    walkId = walk.walkId
                )
            }
            return clockedOutings + followedOutings
        }

        fun couldShareGround(clocked: LibraryFootprint?, walked: LibraryFootprint?): Boolean {
            if (clocked == null || walked == null) return true
            return clocked.meets(walked, SAME_GROUND_MARGIN_METERS)
        }

        /**
         * The first moment after [asOfEpochMillis] at which an outing begins: the moment figures
         * and lists read as of [asOfEpochMillis] stop being true by the passing of time alone.
         */
        internal fun nextStartAfter(
            hikes: List<LibraryHikeFacts>,
            walks: List<LibraryWalkFacts>,
            asOfEpochMillis: Long
        ): Long? {
            val hikeStarts = hikes.asSequence()
                .filter { it.hasClock && !it.isFromCommunity }
                .mapNotNull { it.clockStartEpochMillis }
            val walkStarts = walks.asSequence()
                .filter { !it.isRecordingsOwn }
                .map { it.startedAtEpochMillis }
            return (hikeStarts + walkStarts).filter { it > asOfEpochMillis }.minOrNull()
        }

        private fun unrecordedShare(walk: LibraryWalkFacts, clocks: RecordedClocks): Double {
            val lengthSeconds = (walk.endedAtEpochMillis - walk.startedAtEpochMillis) / MILLIS_PER_SECOND
            if (lengthSeconds <= 0.0) return 1.0
            val overlapSeconds = clocks.overlapSeconds(
                startEpochMillis = walk.startedAtEpochMillis,
                endEpochMillis = walk.endedAtEpochMillis
            ) { clock ->
                couldShareGround(clock.footprint, walk.footprint)
            }
            return max(0.0, 1.0 - overlapSeconds / lengthSeconds)
        }

        private fun buildRecordCandidates(
            hikes: List<LibraryHikeFacts>,
            outings: List<LibraryOuting>
        ): List<LibraryRecordCandidate> {
            val byId = LinkedHashMap<HikeId, LibraryHikeFacts>(hikes.size)
            for (hike in hikes) {
                byId.putIfAbsent(hike.hikeId, hike)
            }
            return outings.mapNotNull { outing ->
                val hike = byId[outing.hikeId] ?: return@mapNotNull null
                LibraryRecordCandidate(
                    hikeId = hike.hikeId,
                    title = hike.title,
                    distanceMeters = outing.distanceMeters,
                    walkedMeters = outing.walkedMeters,
                    climbMeters = if (hike.climbMeters == null) null else outing.climbMeters,
                    highestMeters = outing.highestMeters
                )
            }
        }

        /**
         * The first moment whose same moment one year back is [epochMillis] or later: a year on;
         * for a leap day that the next year lacks, the start of the day after it; and for a time
         * of day the clocks skip a year on, the moment they skip it.
         */
        private fun firstMomentAYearAfter(epochMillis: Long, zoneId: ZoneId): Long {
            val then = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
            val yearOn = then.plusYears(1)
            if (yearOn.minusYears(1).isBefore(then)) {
                return yearOn.toLocalDate().plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            // A year on, the same wall-clock time can fall in the hour the clocks skip, and
            // plusYears moves it past the skip: every moment from the skip on is already a year
            // after it, so the figures change when the clocks go forward.
            val gap = zoneId.rules.getTransition(then.toLocalDateTime().plusYears(1))
            return if (gap?.isGap == true) gap.instant.toEpochMilli() else yearOn.toInstant().toEpochMilli()
        }

        private fun yearBounds(year: Int, zoneId: ZoneId): Pair<Long, Long> {
            val start = Year.of(year).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val end = Year.of(year + 1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            return start to end
        }

        private fun bucketMonths(year: Int, outings: List<LibraryOuting>, zoneId: ZoneId): List<MonthDistance> {
            val starts = LongArray(MONTHS_PER_YEAR)
            val ends = LongArray(MONTHS_PER_YEAR)
            val sums = DoubleArray(MONTHS_PER_YEAR)
            var cursor = Year.of(year).atDay(1).atStartOfDay(zoneId)
            for (monthIdx in 0 until MONTHS_PER_YEAR) {
                val next = cursor.plusMonths(1)
                starts[monthIdx] = cursor.toInstant().toEpochMilli()
                ends[monthIdx] = next.toInstant().toEpochMilli()
                cursor = next
            }
            for (outing in outings) {
                for (monthIdx in 0 until MONTHS_PER_YEAR) {
                    if (outing.dateEpochMillis >= starts[monthIdx] && outing.dateEpochMillis < ends[monthIdx]) {
                        sums[monthIdx] += outing.distanceMeters
                        break
                    }
                }
            }
            return List(MONTHS_PER_YEAR) { monthIdx ->
                MonthDistance(
                    monthNumber = monthIdx + 1,
                    startEpochMillis = starts[monthIdx],
                    endEpochMillis = ends[monthIdx],
                    distanceMeters = sums[monthIdx]
                )
            }
        }
    }
}
