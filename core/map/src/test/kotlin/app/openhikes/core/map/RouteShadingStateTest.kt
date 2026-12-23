package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteColoring
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteShadingStateTest {
    private val shading = RouteShading(
        hikeId = HikeId("h1"),
        routeRevision = "line-1",
        elevationRevision = "heights-1",
        coloring = RouteColoring.ELEVATION,
        stretches = emptyList()
    )

    @Test
    fun holdsWhatWasPublishedLast() {
        val state = RouteShadingState()
        assertThat(state.shading.value).isNull()

        state.publish(shading)
        assertThat(state.shading.value).isEqualTo(shading)

        state.publish(null)
        assertThat(state.shading.value).isNull()
    }

    @Test
    fun describesOnlyTheLineItWasMeasuredAlong() {
        assertThat(shading.describes(HikeId("h1"), "line-1", "heights-1")).isTrue()
        assertThat(shading.describes(HikeId("h2"), "line-1", "heights-1")).isFalse()
        assertThat(shading.describes(HikeId("h1"), "line-2", "heights-1")).isFalse()
        assertThat(shading.describes(HikeId("h1"), "line-1", "heights-2")).isFalse()
    }
}
