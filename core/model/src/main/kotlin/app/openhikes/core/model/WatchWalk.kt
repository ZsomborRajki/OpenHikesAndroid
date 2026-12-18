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
    }
}
