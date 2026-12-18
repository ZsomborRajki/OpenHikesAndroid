package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkOverlayStateTest {
    private val first = MapWalkCoverageOverlay(
        hikeId = HikeId("h1"),
        segments = listOf(listOf(GeoCoordinate(47.71, 12.83), GeoCoordinate(47.72, 12.84))),
        tintHex = "#1B7F3B"
    )
    private val second = first.copy(hikeId = HikeId("h2"))

    @Test
    fun clearShownAtTakesOffOnlyTheStretchesStillShownThere() {
        val state = WalkOverlayState()

        val shown = state.show(first)
        state.clear(shownAt = shown)
        assertThat(state.coverageOverlay.value).isNull()

        val replaced = state.show(first)
        state.show(second)
        state.clear(shownAt = replaced)
        assertThat(state.coverageOverlay.value).isEqualTo(second)

        state.clear(shownAt = null)
        assertThat(state.coverageOverlay.value).isEqualTo(second)
    }

    @Test
    fun clearIfHikeLeavesAnotherHikesStretches() {
        val state = WalkOverlayState()
        state.show(second)

        state.clearIfHike(HikeId("h1"))
        assertThat(state.coverageOverlay.value).isEqualTo(second)

        state.clearIfHike(HikeId("h2"))
        assertThat(state.coverageOverlay.value).isNull()
    }
}
