package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingTraceBuilder
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import com.google.common.truth.Truth.assertThat
import java.util.Collections
import java.util.IdentityHashMap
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
    fun sealedBlockCacheReusesBlocksUntilAChunkSealsAndResetsOnRebuild() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("rec-cache")
        val cache = LiveSealedGeoJsonCache(chunksPerBlock = 2)

        for (i in 0 until 6) {
            builder.appendCommitted(coord(i))
        }
        val firstTrace = builder.snapshot(hikeId)
        val firstBlocks = cache.update(firstTrace.sealedChunks, firstTrace.sealedRevision)
        assertThat(firstBlocks).hasSize(1)
        assertThat(firstBlocks.single().hasWalked).isTrue()
        assertThat(firstBlocks.single().hasPaused).isFalse()

        // Ordinary append inside the active tail: sealed revision unchanged -> exact same blocks.
        builder.appendCommitted(coord(6))
        val secondTrace = builder.snapshot(hikeId)
        assertThat(cache.update(secondTrace.sealedChunks, secondTrace.sealedRevision)).isSameInstanceAs(firstBlocks)

        // Append across the next chunk boundary with a pause right at index 8 -> seals chunk 2,
        // which fills the open block.
        builder.appendCommitted(coord(7))
        builder.appendCommitted(coord(8, paused = true))
        val thirdTrace = builder.snapshot(hikeId)
        assertThat(thirdTrace.sealedChunks).hasSize(2)
        val thirdBlocks = cache.update(thirdTrace.sealedChunks, thirdTrace.sealedRevision)
        assertThat(thirdBlocks).hasSize(1)
        assertThat(thirdBlocks.single().chunkIds).hasSize(2)
        assertThat(thirdTrace.tail.pausedSegments).hasSize(1)

        // The full block survives every later rollover untouched.
        for (i in 9 until 14) {
            builder.appendCommitted(coord(i))
        }
        val fourthTrace = builder.snapshot(hikeId)
        val fourthBlocks = cache.update(fourthTrace.sealedChunks, fourthTrace.sealedRevision)
        assertThat(fourthBlocks).hasSize(2)
        assertThat(fourthBlocks.first()).isSameInstanceAs(thirdBlocks.single())

        // Rebuild (auto-pause trim / new session) clears old sealed chunks cleanly.
        builder.rebuild((0 until 3).map(::coord))
        val rebuiltTrace = builder.snapshot(hikeId)
        assertThat(cache.update(rebuiltTrace.sealedChunks, rebuiltTrace.sealedRevision)).isEmpty()
    }

    @Test
    fun rolloverSendsOnlyTheOpenBlockAcrossSmallAndLargeWalks() {
        val blockPointCap = LiveSealedGeoJsonCache.DEFAULT_CHUNKS_PER_BLOCK * RecordingTraceBuilder.DEFAULT_CHUNK_SIZE
        for (seeded in listOf(SMALL_WALK_POINTS, LARGE_WALK_POINTS)) {
            val builder = RecordingTraceBuilder()
            val hikeId = HikeId("rec-rollover-$seeded")
            val cache = LiveSealedGeoJsonCache()
            builder.rebuild((0 until seeded).map(::coord))
            val seededTrace = builder.snapshot(hikeId)
            var blocks = cache.update(seededTrace.sealedChunks, seededTrace.sealedRevision)
            var rollovers = 0
            for (index in seeded until seeded + APPENDED_POINTS) {
                builder.appendCommitted(coord(index))
                val geometry = requireNotNull(MapRouteOverlay.fromLiveTrace(builder.snapshot(hikeId)).liveGeometry)
                val updated = cache.update(geometry.sealedChunks, geometry.sealedRevision)
                if (updated !== blocks) {
                    rollovers++
                    val previous = blocks.toIdentitySet()
                    // A rollover adds or rebuilds the open block alone; every full block is kept.
                    val sent = updated.filterNot { it in previous }
                    assertThat(sent).containsExactly(updated.last())
                    assertThat(updated.dropLast(1).all { it in previous }).isTrue()
                    assertThat(sent.single().pointCount).isAtMost(blockPointCap)
                }
                blocks = updated
            }
            assertThat(rollovers).isEqualTo(APPENDED_POINTS / RecordingTraceBuilder.DEFAULT_CHUNK_SIZE)
        }
    }

    @Test
    fun liveLayerPlanDrawsDirectionChevronsOverEverySealedBlockAndTheTail() {
        val builder = RecordingTraceBuilder(chunkSize = 4)
        val hikeId = HikeId("rec-chevrons")
        builder.rebuild((0 until 40).map(::coord), provisional = listOf(coord(40)))
        val overlay = MapRouteOverlay.fromLiveTrace(builder.snapshot(hikeId))
        val geometry = requireNotNull(overlay.liveGeometry)
        val blocks = LiveSealedGeoJsonCache(chunksPerBlock = 4).update(geometry.sealedChunks, geometry.sealedRevision)
        assertThat(blocks).hasSize(3)
        val plan = buildWalkedRouteRenderPlan(overlay, MapLineOutline(mapIsDark = false))
        assertThat(overlay.linePattern).isEqualTo(RouteLinePattern.Default)
        assertThat(plan.chevronSpec).isNotNull()

        val specs = liveRecordingLayerSpecs(hikeId.value, plan, blocks, tailHasWalked = true, tailHasPaused = false)

        val walkedSources = blocks.map { liveWalkedSourceKey(it.id) } + liveWalkedSourceKey(null)
        val chevrons = specs.filter { it.kind == LiveRecordingLayerKind.CHEVRONS }
        assertThat(chevrons.map { it.sourceKey }).containsExactlyElementsIn(walkedSources).inOrder()
        assertThat(specs.map { it.id }).containsNoDuplicates()
        // Chevrons sit above every stroke, as on a saved hike's line.
        val lastLine = specs.indexOfLast { it.kind == LiveRecordingLayerKind.LINE }
        val firstChevron = specs.indexOfFirst { it.kind == LiveRecordingLayerKind.CHEVRONS }
        assertThat(firstChevron).isGreaterThan(lastLine)
    }

    @Test
    fun liveOverlayEqualityIsTransitiveAndConsistentWithHashCode() {
        val hikeId = HikeId("rec-equality")
        val points = (0 until 10).map(::coord)
        val first = RecordingTraceBuilder(chunkSize = 4).apply { rebuild(points) }.snapshot(hikeId)
        val second = RecordingTraceBuilder(chunkSize = 4).apply { rebuild(points) }.snapshot(hikeId)
        val flat = RecordingTraceSnapshot(hikeId = hikeId, points = points)

        val firstOverlay = MapRouteOverlay.fromLiveTrace(first)
        val secondOverlay = MapRouteOverlay.fromLiveTrace(second)
        val flatOverlay = MapRouteOverlay.fromLiveTrace(flat)

        assertThat(flatOverlay.liveGeometry).isNull()
        assertThat(flatOverlay.walkedSegments).containsExactly(points.map { it.coordinate })
        assertThat(firstOverlay).isNotEqualTo(secondOverlay)
        assertThat(firstOverlay).isNotEqualTo(flatOverlay)
        assertThat(secondOverlay).isNotEqualTo(flatOverlay)
        assertThat(MapRouteOverlay.fromLiveTrace(first)).isEqualTo(firstOverlay)
        assertThat(MapRouteOverlay.fromLiveTrace(first).hashCode()).isEqualTo(firstOverlay.hashCode())
        assertThat(MapRouteOverlay.fromLiveTrace(flat)).isEqualTo(flatOverlay)
        assertThat(MapRouteOverlay.fromLiveTrace(flat).hashCode()).isEqualTo(flatOverlay.hashCode())
    }

    private fun List<LiveSealedBlock>.toIdentitySet(): Set<LiveSealedBlock> =
        Collections.newSetFromMap(IdentityHashMap<LiveSealedBlock, Boolean>()).also { it.addAll(this) }

    private fun coord(index: Int, paused: Boolean = false, lonOffset: Double = 0.0): RouteCoordinate = RouteCoordinate(
        latitude = 47.7000 + index * 0.0002,
        longitude = 12.8300 + lonOffset,
        elevationMeters = 540.0 + index,
        timestampEpochMillis = 1_700_000_000_000L + index * 5_000L,
        boundary = if (paused) RouteBoundary.PAUSED else null
    )

    private companion object {
        const val SMALL_WALK_POINTS = 1_000
        const val LARGE_WALK_POINTS = 20_000
        const val APPENDED_POINTS = 640
    }
}
