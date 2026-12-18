package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteHighlightStateTest {
    @Test
    fun moveAndClearIfHikeUpdateHighlightOnlyForMatchingHike() {
        val state = RouteHighlightState()
        val highlight = MapRouteHighlight(
            hikeId = HikeId("h1"),
            coordinate = GeoCoordinate(47.71, 12.83),
            tintHex = "#1B7F3B"
        )

        state.move(highlight)
        assertThat(state.highlight.value).isEqualTo(highlight)

        state.clearIfHike(HikeId("h2"))
        assertThat(state.highlight.value).isEqualTo(highlight)

        state.clearIfHike(HikeId("h1"))
        assertThat(state.highlight.value).isNull()

        state.move(highlight)
        state.move(null)
        assertThat(state.highlight.value).isNull()
    }

    @Test
    fun pinClearTakesOffOnlyThePinItPlacedLast() {
        val state = RouteHighlightState()
        val summaryPin = MapRouteHighlight(HikeId("h1"), GeoCoordinate(47.71, 12.83), "#1B7F3B")
        val photoPin = summaryPin.copy(coordinate = GeoCoordinate(47.72, 12.84))
        val summary = state.pin()
        val viewer = state.pin()

        summary.move(summaryPin)
        viewer.clear()
        assertThat(state.highlight.value).isEqualTo(summaryPin)

        viewer.move(photoPin)
        summary.move(summaryPin)
        viewer.clear()
        assertThat(state.highlight.value).isEqualTo(summaryPin)

        summary.clear()
        assertThat(state.highlight.value).isNull()

        viewer.move(photoPin)
        summary.clear()
        assertThat(state.highlight.value).isEqualTo(photoPin)
        viewer.clear()
        assertThat(state.highlight.value).isNull()
    }

    @Test
    fun pinFollowMovesOnlyThePinItPlacedLast() {
        val state = RouteHighlightState()
        val walkPin = MapRouteHighlight(HikeId("h1"), GeoCoordinate(47.71, 12.83), "#1B7F3B")
        val walkPinFurther = walkPin.copy(coordinate = GeoCoordinate(47.715, 12.835))
        val photoPin = walkPin.copy(coordinate = GeoCoordinate(47.72, 12.84))
        val hike = state.pin()
        val viewer = state.pin()

        // Nothing placed yet: following places nothing.
        hike.follow(walkPin)
        assertThat(state.highlight.value).isNull()

        hike.move(walkPin)
        hike.follow(walkPinFurther)
        assertThat(state.highlight.value).isEqualTo(walkPinFurther)

        viewer.move(photoPin)
        hike.follow(walkPin)
        assertThat(state.highlight.value).isEqualTo(photoPin)

        // The viewer took its pin off: the hike's hold no longer owns what is (not) on the map.
        viewer.clear()
        hike.follow(walkPin)
        assertThat(state.highlight.value).isNull()
    }

    @Test
    fun clearPlacedAtTakesOffOnlyThePinStillPlacedThere() {
        val state = RouteHighlightState()
        val summaryPin = MapRouteHighlight(HikeId("h1"), GeoCoordinate(47.71, 12.83), "#1B7F3B")
        val photoPin = summaryPin.copy(coordinate = GeoCoordinate(47.72, 12.84))

        val placed = state.move(summaryPin)
        state.clear(placedAt = placed)
        assertThat(state.highlight.value).isNull()

        val replaced = state.move(summaryPin)
        state.move(photoPin)
        state.clear(placedAt = replaced)
        assertThat(state.highlight.value).isEqualTo(photoPin)

        state.clear(placedAt = null)
        assertThat(state.highlight.value).isEqualTo(photoPin)
    }
}
