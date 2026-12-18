package app.openhikes.core.model

/**
 * A hike recorded on the watch alone and stopped there: what the watch keeps on disk until the
 * phone says it stored it, and what the phone turns into an ordinary hike.
 *
 * [id] is assigned by the watch when the walk starts and never changes. The phone keeps the hike
 * under it, so a walk sent twice (an answer lost on the way back, a delivery repeated by the link)
 * is still one hike. [points] are the fixes the phone's own recording rules kept
 * ([RecordingFixPolicy]); the first point after a pause carries [RecordingPointFlags.RESUMED], so
 * the ground covered while paused is a [RouteBoundary.PAUSED] break and never distance.
 * [trailName] is the trail the hiker was following when the walk began, if any, which names the
 * hike the way the phone's recordings along a trail are named.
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

    companion object {
        /**
         * The most points a walk may carry: a fix every five seconds for eleven days, far beyond a
         * watch battery. A walk claiming more is not read, on either side.
         */
        const val MAX_POINTS = 200_000

        /** The longest [id] either side accepts, as the link's other ids are bounded. */
        const val MAX_ID_LENGTH = 128

        /**
         * Whether [id] can name a walk: ASCII letters, digits and hyphens (a UUID), since both
         * devices name files after it.
         */
        fun isValidId(id: String): Boolean = id.isNotEmpty() &&
            id.length <= MAX_ID_LENGTH &&
            id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }

        /**
         * The longest gap a lost record may leave between two points that still counts as distance:
         * a few of the watch's five-second fixes, never long enough to hide a pause.
         */
        const val MAX_BRIDGED_GAP_MILLIS = 30_000L

        private const val MIN_LATITUDE = -90.0
        private const val MAX_LATITUDE = 90.0
        private const val MIN_LONGITUDE = -180.0
        private const val MAX_LONGITUDE = 180.0
        private const val FULL_TURN_DEGREES = 360.0
        private const val MILLIS_PER_SECOND = 1000.0

        /**
         * Whether [point] is one a walk can carry. The one rule for it: the watch keeps a fix only
         * when its point passes ([WatchRecordingSession.admit]), and the journal and the walk sent
         * to the phone read a point back by it, so nothing the watch kept can fail to read back.
         */
        fun isValidPoint(point: RecordingPoint): Boolean = hasValidPlace(point) && hasValidReadings(point)

        /** Where and when: a place on Earth, at a time since the epoch. */
        private fun hasValidPlace(point: RecordingPoint): Boolean = with(point) {
            latitude.isFinite() &&
                longitude.isFinite() &&
                latitude in MIN_LATITUDE..MAX_LATITUDE &&
                longitude in MIN_LONGITUDE..MAX_LONGITUDE &&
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
         * Whether the ground from [previous] to [next] may count as distance when a record between
         * them was lost (a journal line that no longer reads, or a point the phone could not read):
         * only a short gap crossed at a walking pace, the speed [RecordingFixPolicy] keeps a fix
         * by. Anything else is a break in the line ([RecordingPointFlags.RESUMED]), as a pause is,
         * so a lost record never adds a straight line the hiker may not have walked.
         */
        fun mayBridge(previous: RecordingPoint, next: RecordingPoint): Boolean {
            val intervalMillis = next.timestampEpochMillis - previous.timestampEpochMillis
            if (intervalMillis <= 0L || intervalMillis > MAX_BRIDGED_GAP_MILLIS) return false
            val meters = RouteGeometry.distanceMeters(previous.coordinate, next.coordinate)
            return meters / (intervalMillis / MILLIS_PER_SECOND) <= RecordingFixPolicy.MAXIMUM_SPEED_MPS
        }

        /** [point] as a break in the line: the ground before it is never distance. */
        fun breakAt(point: RecordingPoint): RecordingPoint = point.copy(
            flags =
            point.flags or RecordingPointFlags.RESUMED
        )
    }
}
