package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrimSpan
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Collections
import java.util.IdentityHashMap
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

            val (first, second, third) = requireNotNull(moved.kept).lines
            assertThat(first).isSameInstanceAs(requireNotNull(before.kept).lines[0])
            assertThat(second).isSameInstanceAs(before.kept.lines[1])
            assertThat(third.size).isLessThan(requireNotNull(previous.kept).lines[2].size)
            val (cutStart, cutEnd) = requireNotNull(moved.cut).lines
            assertThat(cutStart).isSameInstanceAs(requireNotNull(before.cut).lines[0])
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
        var parts = cache.update(line, line.keptBetween(start, end), picked = null).parts()
        assertThat(parts.sumOf { it.pointCount }).isAtLeast(LONG_WALK_POINTS)

        repeat(MOVES) { move ->
            if (move % 2 == 0) start += step else end -= step
            val updated = cache.update(line, line.keptBetween(start, end), picked = null).parts()
            val sent = updated.filterNot { it in parts }
            assertThat(sent).isNotEmpty()
            // At most the block the handle left, now whole, the kept and cut parts of the one it is in,
            // and those of the overview.
            assertThat(sent.sumOf { it.pointCount })
                .isAtMost(2 * LONG_WALK_POINTS / RouteEditLineCache.MAX_BLOCKS + RouteEditLineCache.OVERVIEW_POINTS + 9)
            parts = updated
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
            val kept = requireNotNull(overview.kept).lines
            val cut = overview.cut?.lines.orEmpty()

            assertThat(kept.size).isAtMost(line.trailRuns.walkedRuns.size)
            assertThat((kept + cut).sumOf { it.size }).isAtMost(RouteEditLineCache.OVERVIEW_POINTS + 10)
            assertThat(kept.sumOf(::lengthMeters)).isWithin(0.5).of(end - start)
            assertThat((kept + cut).sumOf(::lengthMeters)).isWithin(0.5).of(total)
            for (drawn in kept + cut) assertThat(drawn.map { it.longitude }.distinct()).hasSize(1)
        }
    }

    @Test
    fun aLineShortEnoughForOneBlockIsDrawnFromItAtEveryZoom() {
        val line = lineOfRuns(RouteEditLineCache.MIN_LEGS_PER_BLOCK + 1)
        val geometry = RouteEditLineCache().update(line, RouteTrimSpan.whole(line), picked = null)

        assertThat(geometry.overview).isNull()
        assertThat(geometry.blocks.single().zooms).isEqualTo(MapZoomRange())
    }

    @Test
    fun aTrimThatKeepsNothingLeavesTheWholeLineCut() {
        val line = lineOfRuns(12, 12)
        val geometry = RouteEditLineCache(minLegsPerBlock = 8).update(line, kept = null, picked = null)

        assertThat(geometry.blocks.mapNotNull { it.kept }).isEmpty()
        assertThat(geometry.keptPauses).isNull()
        assertThat(geometry.blocks.sumOf { block -> block.cut!!.lines.sumOf(::lengthMeters) })
            .isWithin(1e-3).of(line.totalDistanceMeters)
    }

    @Test
    fun aSnapshotThatMovedNoHandleSendsNothing() {
        val line = lineOfRuns(30, 30)
        val cache = RouteEditLineCache(minLegsPerBlock = 8)
        val total = line.totalDistanceMeters
        val before = cache.update(line, line.keptBetween(50.0, total - 50.0), picked = null)
        val after = cache.update(line, line.keptBetween(50.0, total - 50.0), picked = null)

        assertThat(before.parts()).isNotEmpty()
        assertThat(after.parts()).isEqualTo(before.parts())
        assertThat(after.keptPauses).isSameInstanceAs(before.keptPauses)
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
                val kept = geometry.blocks.flatMap { it.kept?.lines.orEmpty() }
                val cut = geometry.blocks.flatMap { it.cut?.lines.orEmpty() }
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
            cache.update(line, line.keptBetween(start, end), picked = null).keptPauses?.lines.orEmpty()

        assertThat(keptPauses(0.0, total)).hasSize(2)
        assertThat(keptPauses(line.distances[pauses[0]] - 5.0, total)).hasSize(2)
        assertThat(keptPauses(line.distances[pauses[0]], total).single().first())
            .isEqualTo(line.coordinates[pauses[1]].toPosition())
        assertThat(keptPauses(line.distances[pauses[0]], line.distances[pauses[1]])).isEmpty()
    }

    @Test
    fun aPickedStretchIsDrawnOverAWholeLineAndMovesByItsOwnBlocks() {
        val line = lineOfRuns(64)
        val cache = RouteEditLineCache(minLegsPerBlock = 16)
        val whole = RouteTrimSpan.whole(line)
        fun pick(start: Double, end: Double) = cache.update(line, whole, line.keptBetween(start, end)).blocks

        val before = pick(line.distances[4], line.distances[60])
        val after = pick(line.distances[4], line.distances[52] + 2.0)

        assertThat(before.mapNotNull { it.cut } + after.mapNotNull { it.cut }).isEmpty()
        for (index in before.indices) assertThat(after[index].kept).isSameInstanceAs(before[index].kept)
        for (index in 0..2) assertThat(after[index].picked).isSameInstanceAs(before[index].picked)
        assertThat(after[3].picked).isNotSameInstanceAs(before[3].picked)
        assertThat(after.sumOf { lengthMeters(it.picked!!.lines.single()) })
            .isWithin(1e-3).of(line.distances[52] + 2.0 - line.distances[4])
    }

    @Test
    fun aStretchBetweenTwoPointsIsDrawnBetweenItsCuts() {
        val line = lineOfRuns(5)
        val from = line.distances[2] + 4.0
        val cache = RouteEditLineCache(minLegsPerBlock = 2)
        val geometry = cache.update(line, line.keptBetween(from, from + 8.0), picked = null)

        val kept = geometry.blocks.mapNotNull { it.kept }.single().lines.single()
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
        assertThat(geometry.blocks.mapNotNull { it.cut }).isEmpty()
        assertThat(geometry.blocks.sumOf { lengthMeters(it.kept!!.lines.single()) })
            .isWithin(1e-3).of(short.totalDistanceMeters)
    }

    private fun RouteEditGeometry.parts(): Set<RouteEditLinePart> =
        Collections.newSetFromMap(IdentityHashMap<RouteEditLinePart, Boolean>()).also { parts ->
            (blocks + listOfNotNull(overview)).forEach { parts.addAll(listOfNotNull(it.kept, it.cut, it.picked)) }
        }

    private val RouteEditLinePart.pointCount: Int
        get() = lines.sumOf { it.size }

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
    }
}
