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
        val cache = HikeLineSketchCache()
        val first = cache.sketches(listOf(LibraryLine(loopId, RouteTint.DEFAULT_HEX, loopRuns)))

        // A recolor and an unrelated hike's import re-emit the loop with equal runs.
        val second = cache.sketches(
            listOf(
                LibraryLine(ridgeId, RouteTint.DEFAULT_HEX, ridgeRuns),
                LibraryLine(loopId, RouteTint.palette[1], loopRuns.map { it.toList() })
            )
        )

        assertThat(second.keys).containsExactly(ridgeId, loopId).inOrder()
        assertThat(second.getValue(loopId)).isSameInstanceAs(first.getValue(loopId))
        assertThat(second.getValue(loopId)).isEqualTo(HikeLineSketch.fit(loopRuns))
    }

    @Test
    fun anEditedOutlineIsRefitted() {
        val cache = HikeLineSketchCache()
        val before = cache.sketches(listOf(LibraryLine(loopId, RouteTint.DEFAULT_HEX, loopRuns)))
        val editedRuns = listOf(loopRuns.single().dropLast(1))

        val after = cache.sketches(listOf(LibraryLine(loopId, RouteTint.DEFAULT_HEX, editedRuns)))

        assertThat(after.getValue(loopId)).isNotEqualTo(before.getValue(loopId))
        assertThat(after.getValue(loopId)).isEqualTo(HikeLineSketch.fit(editedRuns))
    }

    @Test
    fun aDeletedHikeLeavesTheMapAndALineWithNothingToDrawIsLeftOut() {
        val cache = HikeLineSketchCache()
        cache.sketches(
            listOf(
                LibraryLine(loopId, RouteTint.DEFAULT_HEX, loopRuns),
                LibraryLine(ridgeId, RouteTint.DEFAULT_HEX, ridgeRuns)
            )
        )
        val loneFix = listOf(listOf(GeoCoordinate(47.2, 12.2)))

        val after = cache.sketches(
            listOf(
                LibraryLine(ridgeId, RouteTint.DEFAULT_HEX, ridgeRuns),
                LibraryLine(HikeId("lone"), RouteTint.DEFAULT_HEX, loneFix)
            )
        )

        assertThat(after.keys).containsExactly(ridgeId)
        assertThat(cache.sketches(emptyList())).isEmpty()
    }
}
