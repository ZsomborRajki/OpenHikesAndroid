package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimSpan
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.maplibre.spatialk.geojson.Position

class RouteEditLineCacheTest {
    @Test
    fun aHandleMovedTwiceLeavesEveryRunItIsNotInAsItWas() {
        val line = lineOfRuns(40, 40, 40)
        val cache = RouteEditLineCache()
        val start = line.distances[10] + 3.0
        val thirdRun = line.distances[80]
        val before = cache.update(line, line.keptBetween(start, thirdRun + 200.0), picked = null).blocks.single()

        var previous = before
        for (end in listOf(thirdRun + 150.0, thirdRun + 90.0)) {
            val moved = cache.update(line, line.keptBetween(start, end), picked = null).blocks.single()

            val (first, second, third) = moved.keptLines
            assertThat(first).isSameInstanceAs(before.keptLines[0])
            assertThat(second).isSameInstanceAs(before.keptLines[1])
            assertThat(third.size).isLessThan(previous.keptLines[2].size)
            val (cutStart, cutEnd) = moved.cutLines
            assertThat(cutStart).isSameInstanceAs(before.cutLines[0])
            assertThat(cutEnd.first()).isEqualTo(third.last())
            previous = moved
        }
    }

    @Test
    fun aMoveOnALongRecordingSendsTheBlocksOfItsHandleAndNoOther() {
        val line = lineOfRuns(LONG_WALK_POINTS)
        val cache = RouteEditLineCache()
        val step = line.totalDistanceMeters / LONG_WALK_POINTS * POINTS_PER_MOVE
        var start = line.totalDistanceMeters * 0.2
        var end = line.totalDistanceMeters * 0.9
        var sources = cache.update(line, line.keptBetween(start, end), picked = null).sources()
        assertThat(sources.sumOf { it.pointCount }).isAtLeast(LONG_WALK_POINTS)

        repeat(MOVES) { move ->
            if (move % 2 == 0) start += step else end -= step
            val updated = cache.update(line, line.keptBetween(start, end), picked = null).sources()
            val sent = updated.filter { source -> sources.none { it === source } }
            assertThat(sent).isNotEmpty()
            // At most the block the handle left, the one it is in, and the overview.
            assertThat(sent.sumOf { it.pointCount })
                .isAtMost(2 * LONG_WALK_POINTS / RouteEditLineCache.MAX_BLOCKS + RouteEditLineCache.OVERVIEW_POINTS + 9)
            sources = updated
        }
    }

    @Test
    fun aMoveOnALongRecordingKeepsEveryBlockItsHandleIsNotIn() {
        val line = lineOfRuns(LONG_WALK_POINTS)
        val cache = RouteEditLineCache()
        val total = line.totalDistanceMeters
        val before = cache.update(line, line.keptBetween(total * 0.2, total * 0.9), picked = null).blocks
        val after = cache.update(line, line.keptBetween(total * 0.21, total * 0.9), picked = null).blocks

        assertThat(before).hasSize(RouteEditLineCache.MAX_BLOCKS)
        assertThat(before.indices.filter { after[it] !== before[it] }).containsExactly(1)
    }

    @Test
    fun aLineInSeveralBlocksIsDrawnOnceMoreInOneLineForEachRunThroughFewOfItsPoints() {
        val line = lineOfRuns(3_000, 1, 6_000)
        val cache = RouteEditLineCache()
        val total = line.totalDistanceMeters

        for ((start, end) in listOf(0.0 to total, 12.3 to total - 45.6, total / 2 + 3.0 to total / 2 + 9.0)) {
            val overview = requireNotNull(cache.update(line, line.keptBetween(start, end), picked = null).overview)
            val kept = overview.keptLines
            val cut = overview.cutLines

            assertThat(kept.size).isAtMost(line.trailRuns.walkedRuns.size)
            assertThat((kept + cut).sumOf { it.size }).isAtMost(RouteEditLineCache.OVERVIEW_POINTS + 10)
            assertThat(kept.sumOf(::lengthMeters)).isWithin(0.5).of(end - start)
            assertThat((kept + cut).sumOf(::lengthMeters)).isWithin(0.5).of(total)
            for (drawn in kept + cut) assertThat(drawn.map { it.longitude }.distinct()).hasSize(1)
        }
    }

    @Test
    fun aShortStretchKeptInSeveralBlocksHasItsArrowheadsAlongAllOfIt() {
        val line = lineOfRuns(400, 400)
        val cache = RouteEditLineCache(minLegsPerBlock = 20)
        val seam = line.distances[2 * SHORT_LINE_LEGS_PER_BLOCK]

        for ((before, after) in listOf(1.0 to 1.0, 30.0 to 9.0, 0.7 to 170.0, 900.0 to 3.0)) {
            val geometry = cache.update(line, line.keptBetween(seam - before, seam + after), picked = null)
            val arrows = requireNotNull(geometry.overview).lines(RouteEditRole.ARROWS).single()
            assertThat(lengthMeters(arrows)).isWithin(1e-3).of(before + after)
            assertThat(geometry.blocks.flatMap { it.lines(RouteEditRole.KEPT) }).isEmpty()
            val kept = geometry.blocks.flatMap { it.lines(RouteEditRole.KEPT_WITHOUT_ARROWS) }
            assertThat(kept).hasSize(2)
            assertThat(kept.sumOf(::lengthMeters)).isWithin(1e-3).of(before + after)
        }
    }

    @Test
    fun aStretchKeptThatIsLongOrAllInOneBlockHasItsArrowheadsInItsBlocks() {
        val line = lineOfRuns(400, 400)
        val cache = RouteEditLineCache(minLegsPerBlock = 20)
        val seam = line.distances[2 * SHORT_LINE_LEGS_PER_BLOCK]

        for ((start, end) in listOf(seam to seam + 300.0, seam - 300.0 to seam, 40.0 to line.totalDistanceMeters)) {
            val geometry = cache.update(line, line.keptBetween(start, end), picked = null)
            assertThat(geometry.blocks.flatMap { it.lines(RouteEditRole.KEPT) }.sumOf(::lengthMeters))
                .isWithin(1e-3).of(end - start)
            val roles = (geometry.blocks + requireNotNull(geometry.overview)).flatMap { it.spans.keys }
            assertThat(roles).containsNoneOf(RouteEditRole.ARROWS, RouteEditRole.KEPT_WITHOUT_ARROWS)
        }
    }

    @Test
    fun aFileOfVeryManyRunsAndPausesSendsNoMoreOfThemThanAnyLongLine() {
        val line = lineOfRuns(*IntArray(VERY_MANY_RUNS) { 2 }, stepDegrees = 0.00001)
        val cache = RouteEditLineCache()
        val total = line.totalDistanceMeters
        val before = cache.update(line, line.keptBetween(total * 0.2, total * 0.9), picked = null)
        val after = cache.update(line, line.keptBetween(total * 0.21, total * 0.9), picked = null)

        val overview = requireNotNull(after.overview)
        assertThat(overview.lineCount).isIn(RouteEditLineCache.OVERVIEW_POINTS..8 * RouteEditLineCache.OVERVIEW_POINTS)
        assertThat(overview.lines(RouteEditRole.PAUSED)).isNotEmpty()
        assertThat(after.blocks.indices.filter { after.blocks[it] !== before.blocks[it] }).containsExactly(1)
        assertThat(after.blocks[1].lineCount).isAtMost(2 * VERY_MANY_RUNS / RouteEditLineCache.MAX_BLOCKS + 3)
        assertThat(after.blocks.sumOf { it.keptLines.size + it.cutLines.size }).isAtLeast(VERY_MANY_RUNS)
    }

    @Test
    fun ofMorePausesThanTheOverviewHasRoomForItDrawsTheLongestJump() {
        val segments = RouteEditLineCache.OVERVIEW_POINTS + 2
        for (jumpBefore in listOf(3, segments / 2, segments - 1)) {
            val line = RouteProfile.from(
                List(2 * segments) { index ->
                    RouteCoordinate(
                        latitude = 47.0 + index * 0.00009 + if (index / 2 >= jumpBefore) 0.009 else 0.0,
                        longitude = 12.0,
                        boundary = if (index > 0 && index % 2 == 0) RouteBoundary.PAUSED else null
                    )
                }
            )
            val overview = RouteEditLineCache().update(line, RouteTrimSpan.whole(line), picked = null).overview

            assertThat(requireNotNull(overview).lines(RouteEditRole.PAUSED))
                .contains(line.coordinates.subList(2 * jumpBefore - 1, 2 * jumpBefore + 1).map { it.toPosition() })
        }
    }

    @Test
    fun aLineShortEnoughForOneBlockIsDrawnFromItAtEveryZoom() {
        val line = lineOfRuns(RouteEditLineCache.MIN_LEGS_PER_BLOCK + 1)
        val geometry = RouteEditLineCache().update(line, RouteTrimSpan.whole(line), picked = null)

        assertThat(geometry.overview).isNull()
        assertThat(geometry.blocks.single().stretch.zooms).isEqualTo(MapZoomRange())
    }

    @Test
    fun aTrimThatKeepsNothingLeavesTheWholeLineCut() {
        val line = lineOfRuns(12, 12)
        val geometry = RouteEditLineCache(minLegsPerBlock = 8).update(line, kept = null, picked = null)

        assertThat(geometry.blocks.flatMap { it.keptLines + it.lines(RouteEditRole.PAUSED) }).isEmpty()
        assertThat(geometry.blocks.flatMap { it.cutLines }.sumOf(::lengthMeters))
            .isWithin(1e-3).of(line.totalDistanceMeters)
    }

    @Test
    fun aSnapshotThatMovedNoHandleSendsNothing() {
        val line = lineOfRuns(30, 30)
        val cache = RouteEditLineCache(minLegsPerBlock = 8)
        val total = line.totalDistanceMeters
        val before = cache.update(line, line.keptBetween(50.0, total - 50.0), picked = null)
        val after = cache.update(line, line.keptBetween(50.0, total - 50.0), picked = null)

        assertThat(before.sources()).hasSize(RouteEditLineCache.MAX_BLOCKS + 1)
        for ((sentBefore, sentAfter) in before.sources() zip after.sources()) {
            assertThat(sentAfter).isSameInstanceAs(sentBefore)
        }
    }

    @Test
    fun theKeptLineAndTheCutEndsAreTheWholeLineAndNeitherBridgesAPause() {
        val line = lineOfRuns(12, 1, 9, 20)
        val cache = RouteEditLineCache(minLegsPerBlock = 8)
        val total = line.totalDistanceMeters
        val runStarts = line.trailRuns.walkedRuns.map { line.distances[it.first] }
        val spots = runStarts.flatMap { listOf(it, it - 0.3, it + 0.3, it - 7.0, it + 7.0, it + 31.0) } + total

        for (start in spots.filter { it in 0.0..total }) {
            for (end in spots.filter { it > start + 1.0 && it <= total }) {
                val geometry = cache.update(line, line.keptBetween(start, end), picked = null)
                val kept = geometry.blocks.flatMap { it.keptLines }
                val cut = geometry.blocks.flatMap { it.cutLines }
                assertWithMessage("kept from $start m to $end m")
                    .that(kept.sumOf(::lengthMeters)).isWithin(1.0).of(end - start)
                assertWithMessage("all of the line cut from $start m to $end m")
                    .that((kept + cut).sumOf(::lengthMeters)).isWithin(1e-3).of(total)
                for (drawn in kept + cut) assertThat(drawn.map { it.longitude }.distinct()).hasSize(1)
            }
        }
    }

    @Test
    fun aPauseIsDrawnOnlyWhereTheLineIsKeptOnBothSidesOfIt() {
        val line = lineOfRuns(12, 12, 12)
        val cache = RouteEditLineCache()
        val total = line.totalDistanceMeters
        val pauses = line.trailRuns.pausedStretches.map { it.first }
        fun keptPauses(start: Double, end: Double) =
            cache.update(line, line.keptBetween(start, end), picked = null).blocks.single().lines(RouteEditRole.PAUSED)

        assertThat(keptPauses(0.0, total)).hasSize(2)
        assertThat(keptPauses(line.distances[pauses[0]] - 5.0, total)).hasSize(2)
        assertThat(keptPauses(line.distances[pauses[0]], total).single().first())
            .isEqualTo(line.coordinates[pauses[1]].toPosition())
        assertThat(keptPauses(line.distances[pauses[0]], line.distances[pauses[1]])).isEmpty()
    }

    @Test
    fun aPickedStretchIsDrawnOverAWholeLineAndMovesByTheBlocksOfItsHandles() {
        val line = lineOfRuns(64)
        val cache = RouteEditLineCache(minLegsPerBlock = 16)
        val whole = RouteTrimSpan.whole(line)
        fun pick(start: Double, end: Double) = cache.update(line, whole, line.keptBetween(start, end)).blocks

        val before = pick(line.distances[4], line.distances[60])
        val after = pick(line.distances[4], line.distances[52] + 2.0)

        assertThat((before + after).flatMap { it.cutLines }).isEmpty()
        assertThat(after.flatMap { it.keptLines }.sumOf(::lengthMeters)).isWithin(1e-3).of(line.totalDistanceMeters)
        assertThat(before.indices.filter { after[it] !== before[it] }).containsExactly(3)
        assertThat(after.sumOf { lengthMeters(it.lines(RouteEditRole.PICKED).single()) })
            .isWithin(1e-3).of(line.distances[52] + 2.0 - line.distances[4])
    }

    @Test
    fun aStretchBetweenTwoPointsIsDrawnBetweenItsCuts() {
        val line = lineOfRuns(5)
        val from = line.distances[2] + 4.0
        val cache = RouteEditLineCache(minLegsPerBlock = 2)
        val geometry = cache.update(line, line.keptBetween(from, from + 8.0), picked = null)

        val kept = geometry.blocks.flatMap { it.keptLines }.single()
        assertThat(kept).hasSize(2)
        assertThat(lengthMeters(kept)).isWithin(1e-3).of(8.0)
    }

    @Test
    fun anotherLineIsSplitAnew() {
        val cache = RouteEditLineCache(minLegsPerBlock = 8)
        val long = lineOfRuns(60)
        val short = lineOfRuns(10)
        cache.update(long, long.keptBetween(100.0, 300.0), picked = null)

        val geometry = cache.update(short, short.keptBetween(0.0, short.totalDistanceMeters), picked = null)

        assertThat(geometry.blocks).hasSize(2)
        assertThat(geometry.blocks.flatMap { it.cutLines }).isEmpty()
        assertThat(geometry.blocks.sumOf { lengthMeters(it.keptLines.single()) })
            .isWithin(1e-3).of(short.totalDistanceMeters)
    }

    private fun RouteEditGeometry.sources(): List<RouteEditBlock> = blocks + listOfNotNull(overview)

    private val RouteEditBlock.pointCount: Int
        get() = RouteEditRole.entries.sumOf { role -> lines(role).sumOf { it.size } }

    private val RouteEditBlock.lineCount: Int
        get() = RouteEditRole.entries.sumOf { lines(it).size }

    private fun lengthMeters(line: List<Position>): Double = line.zipWithNext().sumOf { (from, to) ->
        RouteGeometry.distanceMeters(
            GeoCoordinate(latitude = from.latitude, longitude = from.longitude),
            GeoCoordinate(latitude = to.latitude, longitude = to.longitude)
        )
    }

    private fun GeoCoordinate.toPosition() = Position(longitude = longitude, latitude = latitude)

    private companion object {
        const val LONG_WALK_POINTS = 20_000
        const val POINTS_PER_MOVE = 37
        const val MOVES = 80
        const val VERY_MANY_RUNS = 100_000

        /** How long the blocks of an 800-point line are. */
        const val SHORT_LINE_LEGS_PER_BLOCK = 134
    }
}
