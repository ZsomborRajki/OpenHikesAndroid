package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchWalkTest {
    private val startMillis = 1_767_225_600_000L

    private fun point(seconds: Long, latitude: Double, flags: Int = RecordingPointFlags.NONE) =
        RecordingPoint(latitude, 19.0, startMillis + seconds * 1000L, 5.0, flags = flags)

    private fun walk(points: List<RecordingPoint>) = WatchWalk(
        id = "walk-1",
        startedAtEpochMillis = startMillis,
        endedAtEpochMillis = startMillis + 60_000L,
        trailName = null,
        points = points
    )

    @Test
    fun aWalkWithALegIsWorthKeeping() {
        assertThat(walk(listOf(point(5, 47.0), point(10, 47.0001))).isWorthKeeping).isTrue()
    }

    @Test
    fun aWalkWithoutALegIsTooShortByThePhonesRule() {
        assertThat(walk(emptyList()).isWorthKeeping).isFalse()
        assertThat(walk(listOf(point(5, 47.0))).isWorthKeeping).isFalse()
        // Two points either side of a pause are a break, not a leg.
        assertThat(walk(listOf(point(5, 47.0), point(60, 47.01, RecordingPointFlags.RESUMED))).isWorthKeeping).isFalse()
    }

    @Test
    fun anIdIsAsciiLettersDigitsAndHyphensOnly() {
        assertThat(WatchWalk.isValidId("2b1f0c4e-9a7d-4c3b-8e21-5f6a7b8c9d0e")).isTrue()
        assertThat(WatchWalk.isValidId("")).isFalse()
        assertThat(WatchWalk.isValidId("../walks")).isFalse()
        assertThat(WatchWalk.isValidId("walk one")).isFalse()
        assertThat(WatchWalk.isValidId("wälk")).isFalse()
        assertThat(WatchWalk.isValidId("٣")).isFalse()
        assertThat(WatchWalk.isValidId("a".repeat(WatchWalk.MAX_ID_LENGTH))).isTrue()
        assertThat(WatchWalk.isValidId("a".repeat(WatchWalk.MAX_ID_LENGTH + 1))).isFalse()
    }

    @Test
    fun aWalkCoversAnIdenticalOrPrefixWalkAndNotAShorterDivergentOrWrongIdOne() {
        val two = listOf(point(5, 47.0), point(10, 47.0001))
        val three = two + point(15, 47.0002)
        val divergent = two + point(15, 47.0003)
        val shortWalk = walk(two).copy(endedAtEpochMillis = startMillis + 10_000L)
        val fullWalk = walk(three).copy(endedAtEpochMillis = startMillis + 15_000L)

        assertThat(fullWalk.covers(fullWalk)).isTrue()
        assertThat(fullWalk.copy(endedAtEpochMillis = startMillis + 20_000L).covers(fullWalk)).isTrue()
        assertThat(fullWalk.covers(shortWalk)).isTrue()

        assertThat(shortWalk.covers(fullWalk)).isFalse()
        assertThat(walk(divergent).covers(fullWalk)).isFalse()
        assertThat(fullWalk.copy(id = "other").covers(fullWalk)).isFalse()
        assertThat(fullWalk.copy(id = "other").coversContentsOf(fullWalk)).isTrue()
        assertThat(fullWalk.copy(endedAtEpochMillis = startMillis + 14_000L).covers(fullWalk)).isFalse()
        assertThat(fullWalk.copy(trailName = "Ridge").covers(fullWalk)).isFalse()
        assertThat(fullWalk.copy(startedAtEpochMillis = startMillis + 1_000L).covers(fullWalk)).isFalse()
        assertThat(walk(listOf(point(5, 47.0))).covers(walk(listOf(point(5, 47.0))))).isFalse()
    }

    @Test
    fun aJournalThatLostRecordsIsCoveredWhenItsReplayOnlyMissesFixesAndAddsBreaks() {
        val kept = walk(listOf(point(5, 47.0), point(10, 47.0001), point(15, 47.0002), point(20, 47.0003)))
        // The second fix's line did not read: the replay skips it and breaks the line at the third.
        val replayed = kept.copy(points = listOf(kept.points[0], WatchWalk.breakAt(kept.points[2]), kept.points[3]))

        assertThat(kept.covers(replayed, allowingReplayGaps = true)).isTrue()
        assertThat(kept.covers(replayed)).isFalse()
        // A fix the kept walk lacks, or a break it does not explain, is a different recording.
        val foreign = replayed.copy(points = replayed.points + point(25, 47.0009))
        assertThat(kept.copy(endedAtEpochMillis = startMillis + 90_000L).covers(foreign, allowingReplayGaps = true))
            .isFalse()
        val moved = replayed.copy(
            points = listOf(kept.points[0], WatchWalk.breakAt(kept.points[2].copy(longitude = 19.1)))
        )
        assertThat(kept.covers(moved, allowingReplayGaps = true)).isFalse()
        val reordered = replayed.copy(points = listOf(kept.points[3], kept.points[0]))
        assertThat(kept.covers(reordered, allowingReplayGaps = true)).isFalse()
    }
}
