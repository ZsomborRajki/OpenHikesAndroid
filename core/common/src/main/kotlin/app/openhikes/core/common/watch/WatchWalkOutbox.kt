package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import java.io.IOException

/** A stopped walk the watch keeps until the phone has stored it. */
data class WaitingWalk(val walkId: String, val startedAtEpochMillis: Long)

/**
 * The stopped walks this watch keeps for its phone, each written whole before anything tries to
 * send it, and deleted only once the phone says it stored it. Blocking, and failing with
 * [IOException], like the watch's recording journal.
 */
interface WatchWalkOutbox {
    /** Every waiting walk, oldest first. */
    fun waiting(): List<WaitingWalk>

    /** The walk's encoded bytes, fixed since it was saved; `null` when it is not here. */
    fun read(walkId: String): ByteArray?

    /** Keeps [walk], whole or not at all. Keeping one already here changes nothing. */
    fun put(walk: WatchWalk)

    /** Deletes the walk and what is remembered of it: its rejection and its count of attempts. */
    fun remove(walkId: String)

    /** What the watch remembers of the phone rejecting [walkId], or `null`. */
    fun rejection(walkId: String): WatchWalkRejection?

    /** Remembers, across restarts, that the phone rejected [walkId]. */
    fun markRejected(walkId: String, rejection: WatchWalkRejection)

    /** Forgets that the phone rejected [walkId], so it is offered again. */
    fun clearRejection(walkId: String)

    /**
     * The background attempts spent on [walkId] ([app.openhikes.core.model.WatchWalkBackgroundRetry]),
     * or `null` when none were written down.
     */
    fun retryCount(walkId: String): WatchWalkRetryCount?

    /** Writes down, whole or not at all and across restarts, the attempts spent on [walkId]. */
    fun markRetryCount(walkId: String, count: WatchWalkRetryCount)
}
