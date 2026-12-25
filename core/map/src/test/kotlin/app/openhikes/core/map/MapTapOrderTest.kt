package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapTapOrderTest {
    private var now = 1_000L
    private val order = MapTapOrder(uptimeMillis = { now })

    @Test
    fun aMapTapMadeBeforeOneOnAPhotoPinIsOvertakenHoweverLateItArrives() {
        now = 1_200L
        order.onPhotoPinTapped()
        now = 1_300L

        assertThat(order.isOvertaken(mapTappedAt = 1_000L)).isTrue()
    }

    @Test
    fun aMapTapMadeAfterOneOnAPhotoPinIsNot() {
        order.onPhotoPinTapped()

        assertThat(order.isOvertaken(mapTappedAt = 1_001L)).isFalse()
    }

    @Test
    fun aMapTapIsNotOvertakenWhileNoPhotoPinWasTapped() {
        assertThat(order.isOvertaken(mapTappedAt = 1_000L)).isFalse()
    }
}
