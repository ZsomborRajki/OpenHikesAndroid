package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeLineSketchCacheTest {
    private val loopId = HikeId("loop")
    private val ridgeId = HikeId("ridge")
    private val loopRuns = listOf(
        listOf(
            GeoCoordinate(47.0, 12.0),
            GeoCoordinate(47.0, 12.01),
            GeoCoordinate(47.01, 12.01),
            GeoCoordinate(47.0, 12.0)
        )
    )
    private val ridgeRuns = listOf(listOf(GeoCoordinate(47.1, 12.1), GeoCoordinate(47.12, 12.1)))

    @Test
    fun anUnchangedOutlineKeepsItsSketchInstanceAcrossEmissions() {
        val cache = HikeLineSketchCache.forLibrary()
        val first = cache.sketches(listOf(LibraryLine(loopId, RouteTint.DEFAULT_HEX, loopRuns)).outlinesByHike())

        // A recolor and an unrelated hike's import re-emit the loop with equal runs.
        val second = cache.sketches(
            listOf(
                LibraryLine(ridgeId, RouteTint.DEFAULT_HEX, ridgeRuns),
                LibraryLine(loopId, RouteTint.palette[1], loopRuns.map { it.toList() })
            ).outlinesByHike()
        )

        assertThat(second.keys).containsExactly(ridgeId, loopId).inOrder()
        assertThat(second.getValue(loopId)).isSameInstanceAs(first.getValue(loopId))
        assertThat(second.getValue(loopId)).isEqualTo(HikeLineSketch.fit(loopRuns))
    }

    @Test
    fun anEditedOutlineIsRefitted() {
        val cache = HikeLineSketchCache.forLibrary()
        val before = cache.sketches(listOf(LibraryLine(loopId, RouteTint.DEFAULT_HEX, loopRuns)).outlinesByHike())
        val editedRuns = listOf(loopRuns.single().dropLast(1))

        val after = cache.sketches(listOf(LibraryLine(loopId, RouteTint.DEFAULT_HEX, editedRuns)).outlinesByHike())

        assertThat(after.getValue(loopId)).isNotEqualTo(before.getValue(loopId))
        assertThat(after.getValue(loopId)).isEqualTo(HikeLineSketch.fit(editedRuns))
    }

    @Test
    fun aDeletedHikeLeavesTheMapAndALineWithNothingToDrawIsLeftOut() {
        val cache = HikeLineSketchCache.forLibrary()
        cache.sketches(
            listOf(
                LibraryLine(loopId, RouteTint.DEFAULT_HEX, loopRuns),
                LibraryLine(ridgeId, RouteTint.DEFAULT_HEX, ridgeRuns)
            ).outlinesByHike()
        )
        val loneFix = listOf(listOf(GeoCoordinate(47.2, 12.2)))

        val after = cache.sketches(
            listOf(
                LibraryLine(ridgeId, RouteTint.DEFAULT_HEX, ridgeRuns),
                LibraryLine(HikeId("lone"), RouteTint.DEFAULT_HEX, loneFix)
            ).outlinesByHike()
        )

        assertThat(after.keys).containsExactly(ridgeId)
        assertThat(cache.sketches(emptyMap())).isEmpty()
    }

    @Test
    fun routesAreFittedOnceByKeyAndARouteWithNoLineIsLeftOut() {
        val cache = HikeLineSketchCache.forRoutes<String>()
        val ridge = listOf(RouteCoordinate(47.1, 12.1), RouteCoordinate(47.12, 12.1))
        val lake = listOf(RouteCoordinate(47.2, 12.2), RouteCoordinate(47.2, 12.23))
        var fits = 0
        val first = cache.sketches(mapOf("ridge" to ridge, "found-by-name" to emptyList())) { fits++ }

        // A new search keeps the ridge (equal, not the same list) and brings the lake.
        val second = cache.sketches(mapOf("lake" to lake, "ridge" to ridge.toList())) { fits++ }

        assertThat(first.keys).containsExactly("ridge")
        assertThat(second.keys).containsExactly("lake", "ridge").inOrder()
        assertThat(second.getValue("ridge")).isSameInstanceAs(first.getValue("ridge"))
        assertThat(second.getValue("lake")).isEqualTo(HikeLineSketch.fitRoute(lake))
        assertThat(fits).isEqualTo(3)
    }

    @Test
    fun givingUpBetweenFitsKeepsTheLinesAlreadyFittedAndTheNextFullAnswerForgetsTheRest() {
        val cache = HikeLineSketchCache.forRoutes<String>()
        val ridge = listOf(RouteCoordinate(47.1, 12.1), RouteCoordinate(47.12, 12.1))
        val lake = listOf(RouteCoordinate(47.2, 12.2), RouteCoordinate(47.2, 12.23))
        val peak = listOf(RouteCoordinate(47.3, 12.3), RouteCoordinate(47.31, 12.31))
        val kept = cache.sketches(mapOf("ridge" to ridge))

        // Replaced by a newer search after the lake was fitted, before the peak.
        var started = 0
        val replaced = runCatching {
            cache.sketches(mapOf("ridge" to ridge, "lake" to lake, "peak" to peak)) {
                started++
                check(started < 2) { "replaced" }
            }
        }

        assertThat(replaced.isFailure).isTrue()
        var fits = 0
        val again = cache.sketches(mapOf("lake" to lake, "peak" to peak, "ridge" to ridge)) { fits++ }
        assertThat(again.keys).containsExactly("lake", "peak", "ridge").inOrder()
        assertThat(again.getValue("ridge")).isSameInstanceAs(kept.getValue("ridge"))
        // Only the peak is fitted: the lake was kept from the search that gave up.
        assertThat(fits).isEqualTo(1)

        // A full answer without the ridge forgets it: it is fitted again when it comes back.
        cache.sketches(mapOf("lake" to lake))
        fits = 0
        cache.sketches(mapOf("ridge" to ridge)) { fits++ }
        assertThat(fits).isEqualTo(1)
    }
}
