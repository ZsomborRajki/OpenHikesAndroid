package app.openhikes.core.model

/**
 * A hike the hiker took off the watch, remembered only by its id and the stamp of the copy removed,
 * so a copy of it already on its way cannot bring it back. Holds nothing of the trail.
 */
data class RemovedWatchTrail(val hikeId: String, val sentAtEpochMillis: Long, val removedAtEpochMillis: Long)

/** What [WatchTrailShelf.accept] did with a trail that arrived. */
enum class WatchTrailArrival {
    /** Kept: new on the watch, or a newer copy of one it held. */
    KEPT,

    /** The watch already holds this copy or a newer one: a doubled or out-of-order message. */
    ALREADY_HELD,

    /** Sent before the hiker removed it from the watch: a late copy, dropped. */
    REMOVED,

    /** Not a line to follow. */
    NOT_FOLLOWABLE,

    /** A refresh for a trail the watch no longer keeps: refreshes never add one. */
    NOT_HELD
}

/**
 * The trails sent from the phone that the watch keeps, newest first, at most [CAPACITY].
 *
 * Messages can arrive twice, late, or out of order, so a trail is ordered by the stamp the phone
 * packed it with ([WatchTrail.sentAtEpochMillis]), which only ever rises, even when the phone's
 * clock is put back: an older copy never replaces a newer one, and a copy sent before the hiker
 * removed the trail never brings it back ([RemovedWatchTrail], kept for [REMOVAL_MEMORY_MILLIS] of
 * the watch's clock and at most [CAPACITY] of them). Sending it again from the phone is a newer copy
 * and is kept.
 *
 * A refresh ([WatchTrailMessage.isRefresh]) only updates a trail still kept.
 *
 * A phone app from before stamps only rose, or one whose data was cleared, can have left a copy here
 * stamped while its clock was ahead. The hiker's own send with a stamp from about now replaces that
 * copy; a refresh does not, nor does this bring back a trail the hiker removed.
 *
 * A trail beyond [CAPACITY] drops the one sent longest ago, never the one being followed.
 */
data class WatchTrailShelf(
    val trails: List<WatchTrail> = emptyList(),
    val removed: List<RemovedWatchTrail> = emptyList()
) {
    fun trail(hikeId: String): WatchTrail? = trails.firstOrNull { it.hikeId == hikeId }

    fun accept(
        trail: WatchTrail,
        nowEpochMillis: Long,
        followingHikeId: String? = null,
        isRefresh: Boolean = false
    ): Pair<WatchTrailShelf, WatchTrailArrival> {
        val remembered = removedAt(nowEpochMillis)
        val held = trail(trail.hikeId)
        val removal = remembered.firstOrNull { it.hikeId == trail.hikeId }
        val arrival = when {
            !trail.isFollowable -> WatchTrailArrival.NOT_FOLLOWABLE
            isRefresh && held == null -> WatchTrailArrival.NOT_HELD
            !isRefresh && trail.replacesCopyFromAhead(held, nowEpochMillis) -> WatchTrailArrival.KEPT
            held != null && held.sentAtEpochMillis >= trail.sentAtEpochMillis -> WatchTrailArrival.ALREADY_HELD
            removal != null && removal.sentAtEpochMillis >= trail.sentAtEpochMillis -> WatchTrailArrival.REMOVED
            else -> WatchTrailArrival.KEPT
        }
        if (arrival != WatchTrailArrival.KEPT) return copy(removed = remembered) to arrival
        val others = trails.filter { it.hikeId != trail.hikeId }
        val overflow = others.size + 1 - CAPACITY
        val kept = if (overflow > 0) {
            val evicted = others
                .filter { it.hikeId != followingHikeId }
                .sortedBy { it.sentAtEpochMillis }
                .take(overflow)
                .map { it.hikeId }
                .toSet()
            others.filter { it.hikeId !in evicted }
        } else {
            others
        }
        val shelf = WatchTrailShelf(
            trails = (listOf(trail) + kept).sortedByDescending { it.sentAtEpochMillis },
            removed = remembered.filter { it.hikeId != trail.hikeId }
        )
        return shelf to arrival
    }

    /** Whether [held] was stamped by a clock that was ahead, and this copy by one that is right. */
    private fun WatchTrail.replacesCopyFromAhead(held: WatchTrail?, nowEpochMillis: Long): Boolean {
        val latestTrueStamp = nowEpochMillis + CLOCK_DIFFERENCE_MILLIS
        return held != null && held.sentAtEpochMillis > latestTrueStamp && sentAtEpochMillis <= latestTrueStamp
    }

    /** The hiker removed [hikeId] from the watch, or the phone no longer has it. */
    fun remove(hikeId: String, nowEpochMillis: Long): WatchTrailShelf {
        val held = trail(hikeId) ?: return copy(removed = removedAt(nowEpochMillis))
        val removal = RemovedWatchTrail(hikeId, held.sentAtEpochMillis, nowEpochMillis)
        return WatchTrailShelf(
            trails = trails.filter { it.hikeId != hikeId },
            removed = (listOf(removal) + removedAt(nowEpochMillis).filter { it.hikeId != hikeId }).take(CAPACITY)
        )
    }

    private fun removedAt(nowEpochMillis: Long): List<RemovedWatchTrail> = removed.filter {
        nowEpochMillis - it.removedAtEpochMillis in 0..REMOVAL_MEMORY_MILLIS
    }

    companion object {
        const val CAPACITY = 10
        const val REMOVAL_MEMORY_MILLIS = 24L * 60L * 60L * 1_000L

        /** How far a stamp may be past the watch's clock before the phone's was wrong, not just a little off. */
        private const val CLOCK_DIFFERENCE_MILLIS = 60_000L
    }
}
