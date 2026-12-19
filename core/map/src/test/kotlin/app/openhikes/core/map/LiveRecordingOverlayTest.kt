package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingTraceBuilder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LiveRecordingOverlayTest {
    @Test
    fun liveOverlaySharesSealedChunksAcrossAppendsAndDetectsSameCountRematches() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("rec-live")
        builder.rebuild(
            committed = (0 until 5).map(::coord),
            provisional = listOf(coord(5), coord(6))
        )
        val firstOverlay = MapRouteOverlay.fromLiveTrace(builder.snapshot(hikeId))

        builder.appendProvisional(coord(7))
        val afterAppend = MapRouteOverlay.fromLiveTrace(builder.snapshot(hikeId))
        assertThat(afterAppend).isNotEqualTo(firstOverlay)
        assertThat(afterAppend.liveGeometry!!.sealedChunks).isSameInstanceAs(firstOverlay.liveGeometry!!.sealedChunks)
        assertThat(afterAppend.liveGeometry.sealedRevision).isEqualTo(firstOverlay.liveGeometry.sealedRevision)

        // Rematch with exact same point count (8 points).
        builder.setProvisional(
            listOf(
                coord(5, lonOffset = 0.0002),
                coord(6, lonOffset = 0.0002),
                coord(7, lonOffset = 0.0002)
            )
        )
        val afterRematch = MapRouteOverlay.fromLiveTrace(builder.snapshot(hikeId))
        assertThat(afterRematch).isNotEqualTo(afterAppend)
        assertThat(afterRematch.liveGeometry!!.sealedChunks).isSameInstanceAs(afterAppend.liveGeometry.sealedChunks)
        assertThat(afterRematch.liveGeometry.sealedRevision).isEqualTo(afterAppend.liveGeometry.sealedRevision)
    }

    @Test
    fun sealedGeoJsonCacheReusesSnapshotUntilNewChunkSealsAndResetsOnRebuild() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("rec-cache")
        val cache = LiveSealedGeoJsonCache()

        for (i in 0 until 6) {
            builder.appendCommitted(coord(i))
        }
        val firstTrace = builder.snapshot(hikeId)
        val firstCached = cache.update(firstTrace.sealedChunks, firstTrace.sealedRevision)
        assertThat(firstCached.hasWalked).isTrue()
        assertThat(firstCached.hasPaused).isFalse()

        // Ordinary append inside the active tail: sealed revision unchanged -> exact same cached snapshot.
        builder.appendCommitted(coord(6))
        val secondTrace = builder.snapshot(hikeId)
        val secondCached = cache.update(secondTrace.sealedChunks, secondTrace.sealedRevision)
        assertThat(secondCached).isSameInstanceAs(firstCached)

        // Append across the next chunk boundary with a pause right at index 8 -> seals chunk 1.
        builder.appendCommitted(coord(7))
        builder.appendCommitted(coord(8, paused = true))
        val thirdTrace = builder.snapshot(hikeId)
        assertThat(thirdTrace.sealedChunks).hasSize(2)
        val thirdCached = cache.update(thirdTrace.sealedChunks, thirdTrace.sealedRevision)
        assertThat(thirdCached).isNotSameInstanceAs(firstCached)
        assertThat(thirdCached.hasWalked).isTrue()
        assertThat(thirdTrace.tail.pausedSegments).hasSize(1)

        // Rebuild (auto-pause trim / new session) clears old sealed chunks cleanly.
        builder.rebuild((0 until 3).map(::coord))
        val rebuiltTrace = builder.snapshot(hikeId)
        val rebuiltCached = cache.update(rebuiltTrace.sealedChunks, rebuiltTrace.sealedRevision)
        assertThat(rebuiltCached.hasWalked).isFalse()
        assertThat(rebuiltCached.hasPaused).isFalse()
    }

    private fun coord(index: Int, paused: Boolean = false, lonOffset: Double = 0.0): RouteCoordinate = RouteCoordinate(
        latitude = 47.7000 + index * 0.0002,
        longitude = 12.8300 + lonOffset,
        elevationMeters = 540.0 + index,
        timestampEpochMillis = 1_700_000_000_000L + index * 5_000L,
        boundary = if (paused) RouteBoundary.PAUSED else null
    )
}
