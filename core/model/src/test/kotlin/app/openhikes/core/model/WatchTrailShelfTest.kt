package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchTrailShelfTest {
    private fun trail(hikeId: String, sentAt: Long, title: String = "Trail") = WatchTrail(
        hikeId = hikeId,
        title = title,
        points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.01, 8.0)),
        pauseIndices = emptyList(),
        junctions = emptyList(),
        lengthMeters = 1_112.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = sentAt
    )

    @Test
    fun aDoubledOrOlderCopyNeverReplacesTheOneHeld() {
        val (shelf, kept) = WatchTrailShelf().accept(trail("a", sentAt = 20L, title = "New"), nowEpochMillis = 0L)
        val (doubled, again) = shelf.accept(trail("a", sentAt = 20L, title = "New"), nowEpochMillis = 0L)
        val (crossed, older) = shelf.accept(trail("a", sentAt = 10L, title = "Old"), nowEpochMillis = 0L)

        assertThat(kept).isEqualTo(WatchTrailArrival.KEPT)
        assertThat(again).isEqualTo(WatchTrailArrival.ALREADY_HELD)
        assertThat(older).isEqualTo(WatchTrailArrival.ALREADY_HELD)
        assertThat(doubled.trails).hasSize(1)
        assertThat(crossed.trail("a")?.title).isEqualTo("New")
    }

    @Test
    fun aNewerCopyReplacesTheOneHeld() {
        val shelf = WatchTrailShelf().accept(trail("a", 10L, "Old"), 0L).first

        val (updated, arrival) = shelf.accept(trail("a", 20L, "New"), 0L)

        assertThat(arrival).isEqualTo(WatchTrailArrival.KEPT)
        assertThat(updated.trails.map { it.title }).containsExactly("New")
    }

    @Test
    fun aLateCopyCannotBringBackATrailTheHikerRemoved() {
        val removed = WatchTrailShelf().accept(trail("a", 10L), 0L).first.remove("a", nowEpochMillis = 100L)

        assertThat(removed.trails).isEmpty()
        assertThat(removed.accept(trail("a", 10L), 200L).second).isEqualTo(WatchTrailArrival.REMOVED)
        assertThat(removed.accept(trail("a", 11L), 200L).second).isEqualTo(WatchTrailArrival.KEPT)
    }

    @Test
    fun aRefreshUpdatesAKeptTrailButNeverAddsOne() {
        val shelf = WatchTrailShelf().accept(trail("a", 10L, "Old"), 0L).first

        assertThat(shelf.accept(trail("a", 20L, "New"), 0L, isRefresh = true).second).isEqualTo(WatchTrailArrival.KEPT)
        val removed = shelf.remove("a", nowEpochMillis = 50L)
        assertThat(removed.accept(trail("a", 60L), 70L, isRefresh = true).second).isEqualTo(WatchTrailArrival.NOT_HELD)
        assertThat(WatchTrailShelf().accept(trail("b", 1L), 0L, isRefresh = true).second)
            .isEqualTo(WatchTrailArrival.NOT_HELD)
    }

    /** An hour ahead when the held copy was sent, and right since. */
    @Test
    fun aCopyStampedWhileThePhonesClockWasAheadGivesWayToTheHikersOwnSendOnly() {
        val now = 10_000_000L
        val shelf = WatchTrailShelf().accept(trail("a", now + HOUR_MILLIS, "Old"), now).first
        val edited = trail("a", now + 1_000L, "New")

        val (refreshed, refresh) = shelf.accept(edited, now, isRefresh = true)
        assertThat(refresh).isEqualTo(WatchTrailArrival.ALREADY_HELD)
        assertThat(refreshed.trail("a")).isEqualTo(shelf.trail("a"))

        val (sent, send) = shelf.accept(edited, now)
        assertThat(send).isEqualTo(WatchTrailArrival.KEPT)
        assertThat(sent.trails).containsExactly(edited)
        assertThat(sent.accept(trail("a", now + 2_000L, "Newer"), now, isRefresh = true).second)
            .isEqualTo(WatchTrailArrival.KEPT)

        assertThat(shelf.remove("a", now).accept(edited, now).second).isEqualTo(WatchTrailArrival.REMOVED)
    }

    /** A phone that counts up from a stamp far ahead still has its copies kept in order. */
    @Test
    fun anOlderCopyFromAheadNeverReplacesANewerOneFromAhead() {
        val shelf = WatchTrailShelf().accept(trail("a", HOUR_MILLIS + 1L, "New"), 0L).first

        val (late, arrival) = shelf.accept(trail("a", HOUR_MILLIS, "Old"), 0L)

        assertThat(arrival).isEqualTo(WatchTrailArrival.ALREADY_HELD)
        assertThat(late.trail("a")?.title).isEqualTo("New")
    }

    @Test
    fun theRemovalIsForgottenAfterADay() {
        val removed = WatchTrailShelf().accept(trail("a", 10L), 0L).first.remove("a", nowEpochMillis = 100L)

        val later = removed.accept(trail("a", 10L), 100L + WatchTrailShelf.REMOVAL_MEMORY_MILLIS + 1)

        assertThat(later.second).isEqualTo(WatchTrailArrival.KEPT)
        assertThat(later.first.removed).isEmpty()
    }

    @Test
    fun aFullShelfDropsTheTrailSentLongestAgoButNotTheOneBeingFollowed() {
        var shelf = WatchTrailShelf()
        repeat(WatchTrailShelf.CAPACITY) { index -> shelf = shelf.accept(trail("t$index", index.toLong()), 0L).first }

        val (full, arrival) = shelf.accept(trail("new", 100L), 0L, followingHikeId = "t0")

        assertThat(arrival).isEqualTo(WatchTrailArrival.KEPT)
        assertThat(full.trails).hasSize(WatchTrailShelf.CAPACITY)
        assertThat(full.trails.map { it.hikeId }).containsAtLeast("t0", "new")
        assertThat(full.trails.map { it.hikeId }).doesNotContain("t1")
        assertThat(full.trails.first().hikeId).isEqualTo("new")
    }

    @Test
    fun aSinglePointIsNotATrail() {
        val point = trail("a", 1L).copy(points = listOf(GeoCoordinate(46.0, 8.0)))

        assertThat(WatchTrailShelf().accept(point, 0L).second).isEqualTo(WatchTrailArrival.NOT_FOLLOWABLE)
    }

    private companion object {
        const val HOUR_MILLIS = 3_600_000L
    }
}
