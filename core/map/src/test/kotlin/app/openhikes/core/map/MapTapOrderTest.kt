package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapTapOrderTest {
    private var now = 1_000L
    private val order = MapTapOrder(uptimeMillis = { now })

    @Test
    fun aMapTapMadeBeforeOneOnAMarkerIsOvertakenHoweverLateItArrives() {
        now = 1_200L
        order.onMarkerTapped()
        now = 1_300L

        assertThat(order.isOvertaken(mapTappedAt = 1_000L)).isTrue()
    }

    @Test
    fun aMapTapMadeAfterOneOnAMarkerIsNot() {
        order.onMarkerTapped()

        assertThat(order.isOvertaken(mapTappedAt = 1_001L)).isFalse()
    }

    @Test
    fun aLateHandlerUsesTheTouchTimeAndAccessibilityUsesTheCurrentTime() {
        now = 2_000L
        order.touchUp = 1_000L
        order.onMarkerTapped()
        order.touchUp = null

        assertThat(order.isOvertaken(999L)).isTrue()
        assertThat(order.isOvertaken(1_001L)).isFalse()
        order.onMarkerTapped()
        assertThat(order.isOvertaken(1_001L)).isTrue()
    }

    @Test
    fun aMapTapIsNotOvertakenWhileNoMarkerWasTapped() {
        assertThat(order.isOvertaken(mapTappedAt = 1_000L)).isFalse()
    }
}
