package app.openhikes.core.model

/**
 * A hike recorded on the watch alone and stopped there: what the watch keeps on disk until the
 * phone says it stored it, and what the phone turns into an ordinary hike.
 *
 * [id] is assigned by the watch when the walk starts and never changes. The phone makes the hike's
 * id from it and the digest of the bytes sent, so a walk sent twice (an answer lost on the way
 * back, a delivery repeated by the link) is still one hike. [points] are the fixes the phone's own
 * recording rules kept ([RecordingFixPolicy]); the first point after a pause carries
 * [RecordingPointFlags.RESUMED], so the ground covered while paused is a [RouteBoundary.PAUSED]
 * break and never distance. [trailName] is the trail the hiker was following when the walk began,
 * if any, which names the hike the way the phone's recordings along a trail are named.
 */
data class WatchWalk(
    val id: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val trailName: String?,
    val points: List<RecordingPoint>
) {
    /**
     * Whether the walk has a leg to draw, by the rule the phone's recordings are saved by: a walk
     * without one is too short to keep, on the watch or on the phone.
     */
    val isWorthKeeping: Boolean
        get() = RecordingPreparation.hasDrawableLeg(RecordingPreparation.normalizedPoints(points))

    /**
     * Whether this walk already holds everything in [other]: the same walk ([id],
     * [startedAtEpochMillis], [trailName]), ending at least as late, with [other]'s fixes as an
     * exact prefix of [points], and worth keeping on its own. With [allowingReplayGaps], see
     * [coversContentsOf].
     */
    fun covers(other: WatchWalk, allowingReplayGaps: Boolean = false): Boolean =
        id == other.id && coversContentsOf(other, allowingReplayGaps)

    /**
     * Whether this walk holds every fix and detail of [other] regardless of [id]: used when a
     * divergent copy had to be queued under a derived id ([derivedIdPrefix]) so neither version
     * would displace the other.
     *
     * [allowingReplayGaps] is for an [other] replayed from a journal that lost records: the replay
     * skips each lost record and makes the point after it a break ([breakAt]), so its points need
     * only appear here in order, each as it is or differing only by that break. Without it, a walk
     * that differs from this one in any way at all is not covered.
     */
    fun coversContentsOf(other: WatchWalk, allowingReplayGaps: Boolean = false): Boolean = isWorthKeeping &&
        startedAtEpochMillis == other.startedAtEpochMillis &&
        endedAtEpochMillis >= other.endedAtEpochMillis &&
        trailName == other.trailName &&
        if (allowingReplayGaps) holdsInOrder(other.points) else holdsAsPrefix(other.points)

    /**
     * Whether this walk is what [journaled], replayed from the journal it was recorded in, was kept
     * as at Stop: then the journal is done. It [coversContentsOf] it, but for the points it took back
     * when the walk paused itself ([WatchJournalEntry.AutoPaused]): a journal that lacks the record of
     * that pause, which a full disk refused or damage lost ([allowingReplayGaps]), still has them.
     *
     * Heights do not tell them apart: an app version that recorded them above the ellipsoid may have
     * kept the walk, and its journal is read with the same fixes above sea level.
     */
    fun coversJournal(journaled: WatchWalk, allowingReplayGaps: Boolean = false): Boolean =
        withoutHeights(points).coversContentsOf(
            journaled.withoutHeights(journaled.points.filterNot(::tookBack)),
            allowingReplayGaps
        )

    private fun withoutHeights(points: List<RecordingPoint>): WatchWalk =
        copy(points = points.map { it.copy(elevationMeters = null) })

    /**
     * Whether [point] can only be the scatter of a rest this walk paused itself for: recorded in a
     * break of it, or past its last point, where it stood still for as long as such a pause takes to
     * call ([AutoPausePolicy]), and no farther from where it stood than the rule lets a rest wander.
     * Any other point this walk lacks is one it must not lose.
     */
    private fun tookBack(point: RecordingPoint): Boolean {
        val found = points.binarySearchBy(point.timestampEpochMillis) { it.timestampEpochMillis }
        val nextIndex = -(found + 1)
        val next = points.getOrNull(nextIndex)
        val stoodAt = points.getOrNull(nextIndex - 1)
        return if (found >= 0 || stoodAt == null || next?.hasFlag(RecordingPointFlags.RESUMED) == false) {
            false
        } else {
            val rule = AutoPausePolicy.Standard
            val stoodSeconds =
                ((next?.timestampEpochMillis ?: endedAtEpochMillis) - stoodAt.timestampEpochMillis) / MILLIS_PER_SECOND
            stoodSeconds >= rule.minimumStopSeconds &&
                RouteGeometry.distanceMeters(stoodAt.coordinate, point.coordinate) <=
                rule.stopRadiusMeters + rule.maximumFixAccuracyMeters + point.horizontalAccuracyMeters
        }
    }

    private fun holdsAsPrefix(wanted: List<RecordingPoint>): Boolean =
        points.size >= wanted.size && wanted.indices.all { index -> points[index] == wanted[index] }

    private fun holdsInOrder(wanted: List<RecordingPoint>): Boolean {
        var next = 0
        return wanted.all { point ->
            while (next < points.size && points[next] != point && breakAt(points[next]) != point) next += 1
            (next < points.size).also { next += 1 }
        }
    }

    companion object {
        /**
         * The most points a walk may carry: a fix every five seconds for eleven days, far beyond a
         * watch battery. A walk claiming more is not read, on either side.
         */
        const val MAX_POINTS = 200_000

        /** The longest [id] either side accepts, as the link's other ids are bounded. */
        const val MAX_ID_LENGTH = 128

        /** The characters of content digest that tell a derived id ([derivedIdPrefix]) apart. */
        const val DERIVED_ID_SUFFIX_LENGTH = 16

        private const val DERIVED_ID_MARKER = "--"

        private const val MILLIS_PER_SECOND = 1_000.0

        /**
         * What every id derived from [baseId] starts with: another version of the walk, kept
         * beside the one already waiting under [baseId] so neither is lost. A double hyphen, which
         * no UUID holds, so no walk the watch named itself is ever taken for a derived one.
         */
        fun derivedIdPrefix(baseId: String): String =
            "${baseId.take(MAX_ID_LENGTH - DERIVED_ID_MARKER.length - DERIVED_ID_SUFFIX_LENGTH)}$DERIVED_ID_MARKER"

        /** Whether [id] is [baseId] itself or an id derived from it ([derivedIdPrefix]). */
        fun isSameOrDerivedId(id: String, baseId: String): Boolean =
            id == baseId || id.startsWith(derivedIdPrefix(baseId))

        /**
         * Whether [id] can name a walk: ASCII letters, digits and hyphens (a UUID), since both
         * devices name files after it.
         */
        fun isValidId(id: String): Boolean = id.isNotEmpty() &&
            id.length <= MAX_ID_LENGTH &&
            id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }

        private const val FULL_TURN_DEGREES = 360.0

        /**
         * Whether [point] is one a walk can carry. The one rule for it: the watch keeps a fix only
         * when its point passes ([WatchRecordingSession.admit]), and the journal and the walk sent
         * to the phone read a point back by it, so nothing the watch kept can fail to read back.
         */
        fun isValidPoint(point: RecordingPoint): Boolean = hasValidPlace(point) && hasValidReadings(point)

        /** Where and when: a place on Earth, at a time since the epoch. */
        private fun hasValidPlace(point: RecordingPoint): Boolean = with(point) {
            GeoCoordinate.isOnGlobe(latitude, longitude) &&
                timestampEpochMillis >= 0L &&
                flags >= 0
        }

        /** What the fix measured: an accuracy, and an altitude, direction, and speed if it has them. */
        private fun hasValidReadings(point: RecordingPoint): Boolean = with(point) {
            horizontalAccuracyMeters.isFinite() &&
                horizontalAccuracyMeters >= 0.0 &&
                elevationMeters?.isFinite() != false &&
                courseDegrees?.let { it.isFinite() && it >= 0.0 && it < FULL_TURN_DEGREES } != false &&
                speedMps?.let { it.isFinite() && it >= 0.0 } != false
        }

        /**
         * [point] as a break in the line: the ground before it is never distance. Where a record
         * before it was lost (a journal line that no longer reads, or a point the phone could not
         * read), the point after the loss always is one. The reader cannot know what was lost: a
         * lost record may have been a pause, a resume, or the point that carried a resume's break,
         * and joining across it, however short the gap, could count ground the hiker paused for
         * ([RouteBoundary.PAUSED]). A lost fix costs a few metres of line; a bridged pause breaks
         * the boundary rule.
         */
        fun breakAt(point: RecordingPoint): RecordingPoint = point.copy(
            flags =
            point.flags or RecordingPointFlags.RESUMED
        )
    }
}
