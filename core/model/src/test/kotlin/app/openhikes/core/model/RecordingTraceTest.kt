package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingTraceTest {
    @Test
    fun ordinaryAppendsSealChunksShareImmutableReferencesAndNeverMutateEarlierSnapshots() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("hike-1")

        for (i in 0 until 6) {
            builder.appendCommitted(coord(i))
        }
        val firstSnapshot = builder.snapshot(hikeId)
        assertThat(firstSnapshot.pointCount).isEqualTo(6)
        assertThat(firstSnapshot.sealedChunks).hasSize(1)
        assertThat(firstSnapshot.sealedChunks[0].points).hasSize(4)
        assertThat(firstSnapshot.tail.points).hasSize(2)
        assertThat(firstSnapshot.lastCoordinate).isEqualTo(coord(5).coordinate)

        val unchangedSnapshot = builder.snapshot(hikeId)
        assertThat(unchangedSnapshot).isSameInstanceAs(firstSnapshot)

        builder.appendCommitted(coord(6))
        val secondSnapshot = builder.snapshot(hikeId)
        assertThat(secondSnapshot).isNotEqualTo(firstSnapshot)
        assertThat(secondSnapshot.pointCount).isEqualTo(7)
        assertThat(secondSnapshot.sealedRevision).isEqualTo(firstSnapshot.sealedRevision)
        assertThat(secondSnapshot.sealedChunks).isSameInstanceAs(firstSnapshot.sealedChunks)
        assertThat(secondSnapshot.sealedChunks[0]).isSameInstanceAs(firstSnapshot.sealedChunks[0])

        // Earlier snapshot remains completely untouched.
        assertThat(firstSnapshot.pointCount).isEqualTo(6)
        assertThat(firstSnapshot.points).hasSize(6)
        assertThat(firstSnapshot.tail.points).hasSize(2)
        assertThat(secondSnapshot.points).hasSize(7)
    }

    @Test
    fun tailRematchWithSamePointCountReusesSealedChunksAndIncrementsRevision() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("hike-2")

        builder.rebuild(
            committed = (0 until 5).map(::coord),
            provisional = listOf(coord(5), coord(6), coord(7))
        )
        val beforeRematch = builder.snapshot(hikeId)
        assertThat(beforeRematch.pointCount).isEqualTo(8)
        assertThat(beforeRematch.sealedChunks).hasSize(1)

        val shiftedProvisional = listOf(
            coord(5, lonOffset = 0.0002),
            coord(6, lonOffset = 0.0002),
            coord(7, lonOffset = 0.0002)
        )
        builder.setProvisional(shiftedProvisional)
        val afterRematch = builder.snapshot(hikeId)

        assertThat(afterRematch.pointCount).isEqualTo(beforeRematch.pointCount)
        assertThat(afterRematch).isNotEqualTo(beforeRematch)
        assertThat(afterRematch.revision).isNotEqualTo(beforeRematch.revision)
        assertThat(afterRematch.sealedRevision).isEqualTo(beforeRematch.sealedRevision)
        assertThat(afterRematch.sealedChunks).isSameInstanceAs(beforeRematch.sealedChunks)
        assertThat(afterRematch.lastCoordinate).isEqualTo(shiftedProvisional.last().coordinate)
        assertThat(beforeRematch.lastCoordinate).isEqualTo(coord(7).coordinate)
    }

    @Test
    fun pauseAtChunkBoundaryPreservesExactWalkedAndPausedLegs() {
        val chunkSize = 4
        val pointsAtStartBoundary = listOf(
            coord(0),
            coord(1),
            coord(2),
            coord(3),
            coord(4, paused = true),
            coord(5),
            coord(6)
        )
        assertChunkedSegmentsMatchTrailRuns(pointsAtStartBoundary, chunkSize)

        val pointsAtEndBoundary = listOf(
            coord(0),
            coord(1),
            coord(2),
            coord(3, paused = true),
            coord(4),
            coord(5),
            coord(6)
        )
        assertChunkedSegmentsMatchTrailRuns(pointsAtEndBoundary, chunkSize)
    }

    @Test
    fun joiningResumedBoundaryFixNeverMutatesSealedChunk() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("hike-join")
        for (i in 0 until 4) {
            builder.appendCommitted(coord(i))
        }
        val resumedRaw = coord(4, paused = true)
        builder.appendCommitted(resumedRaw)
        val beforeJoin = builder.snapshot(hikeId)
        assertThat(beforeJoin.sealedChunks).hasSize(1)
        val sealedChunkRef = beforeJoin.sealedChunks[0]

        val resumedSnapped = coord(4, paused = true, lonOffset = 0.0003)
        builder.appendCommittedJoining(listOf(resumedSnapped, coord(5, lonOffset = 0.0003)))
        val afterJoin = builder.snapshot(hikeId)

        assertThat(afterJoin.sealedChunks[0]).isSameInstanceAs(sealedChunkRef)
        assertThat(sealedChunkRef.points).isEqualTo((0 until 4).map(::coord))
        assertThat(afterJoin.points).hasSize(6)
        assertThat(afterJoin.points[4]).isEqualTo(resumedSnapped)
        assertThat(afterJoin.tail.pausedSegments).containsExactly(
            listOf(coord(3).coordinate, resumedSnapped.coordinate)
        )
        assertThat(afterJoin.tail.walkedSegments).containsExactly(
            listOf(resumedSnapped.coordinate, coord(5, lonOffset = 0.0003).coordinate)
        )
    }

    @Test
    fun resetAndRebuildAssignFreshChunkIdsAndLeaveEarlierSnapshotsIntact() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("hike-reset")

        builder.rebuild((0 until 9).map(::coord))
        val before = builder.snapshot(hikeId)
        val oldIds = before.sealedChunks.map { it.id }

        builder.rebuild((0 until 6).map(::coord))
        val afterRebuild = builder.snapshot(hikeId)
        assertThat(afterRebuild.sealedChunks.map { it.id }).containsNoneIn(oldIds)
        assertThat(afterRebuild.sealedRevision).isNotEqualTo(before.sealedRevision)
        assertThat(before.pointCount).isEqualTo(9)
        assertThat(afterRebuild.pointCount).isEqualTo(6)

        builder.reset()
        val afterReset = builder.snapshot(HikeId("hike-new"))
        assertThat(afterReset.pointCount).isEqualTo(0)
        assertThat(afterReset.sealedChunks).isEmpty()
        assertThat(afterReset.lastCoordinate).isNull()
    }

    @Test
    fun snapshotEqualityIsTransitiveAcrossBuildersAndFlatPointsAndMatchesHashCode() {
        val hikeId = HikeId("hike-equality")
        val points = (0 until 10).map(::coord)
        val first = RecordingTraceBuilder(chunkSize = 4).apply { rebuild(points) }.snapshot(hikeId)
        val second = RecordingTraceBuilder(chunkSize = 4).apply { rebuild(points) }.snapshot(hikeId)
        val flat = RecordingTraceSnapshot(hikeId = hikeId, points = points)

        assertThat(first.points).isEqualTo(second.points)
        assertThat(first).isNotEqualTo(second)
        assertThat(first).isNotEqualTo(flat)
        assertThat(flat).isNotEqualTo(first)
        assertThat(second).isNotEqualTo(flat)
        assertThat(RecordingTraceSnapshot(hikeId = hikeId, points = points.toList())).isEqualTo(flat)
        assertThat(RecordingTraceSnapshot(hikeId = hikeId, points = points.toList()).hashCode())
            .isEqualTo(flat.hashCode())

        val empty = RecordingTraceSnapshot(hikeId = hikeId)
        val emptyBuilt = RecordingTraceBuilder().snapshot(hikeId)
        assertThat(emptyBuilt).isEqualTo(empty)
        assertThat(emptyBuilt.hashCode()).isEqualTo(empty.hashCode())
    }

    private fun assertChunkedSegmentsMatchTrailRuns(points: List<RouteCoordinate>, chunkSize: Int) {
        val builder = RecordingTraceBuilder(chunkSize = chunkSize)
        for (point in points) {
            builder.appendCommitted(point)
        }
        val snapshot = builder.snapshot(HikeId("hike-boundary"))
        assertThat(snapshot.points).isEqualTo(points)

        val expectedRuns = points.toTrailRuns()
        val expectedWalkedLegs = expectedRuns.walkedRuns.flatMap { range ->
            (range.first until range.last).map { i -> points[i].coordinate to points[i + 1].coordinate }
        }
        val expectedPausedLegs = expectedRuns.pausedStretches.flatMap { range ->
            (range.first until range.last).map { i -> points[i].coordinate to points[i + 1].coordinate }
        }

        val allChunks = snapshot.sealedChunks + snapshot.tail
        val actualWalkedLegs = allChunks.flatMap { it.walkedSegments }.flatMap { seg ->
            (0 until seg.lastIndex).map { i -> seg[i] to seg[i + 1] }
        }
        val actualPausedLegs = allChunks.flatMap { it.pausedSegments }.flatMap { seg ->
            (0 until seg.lastIndex).map { i -> seg[i] to seg[i + 1] }
        }

        assertThat(actualWalkedLegs).isEqualTo(expectedWalkedLegs)
        assertThat(actualPausedLegs).isEqualTo(expectedPausedLegs)
    }

    private fun coord(index: Int, paused: Boolean = false, lonOffset: Double = 0.0): RouteCoordinate = RouteCoordinate(
        latitude = 47.7000 + index * 0.0002,
        longitude = 12.8300 + lonOffset,
        elevationMeters = 540.0 + index,
        timestampEpochMillis = 1_700_000_000_000L + index * 5_000L,
        boundary = if (paused) RouteBoundary.PAUSED else null
    )
}
