package app.openhikes.shell

import androidx.compose.runtime.mutableStateOf
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Each open forecast gives back the sheet's height from before it, whichever closes first. */
class SheetDetentMemoryTest {
    private val memory = SheetDetentMemory(mutableStateOf(null), mutableStateOf(null), mutableStateOf(emptyList()))
    private val trail = HikeDetailRoute(HikeId("h-1"))
    private val storm = PlaceWeatherRoute(name = "Thumsee", latitude = 47.72, longitude = 12.83)

    @Test
    fun aForecastOverAnotherGivesTheOtherItsHeightBackAndThenTheScreenBelow() {
        memory.onForecastOpened(WeatherDetailRoute, from = SheetDetent.PEEK)
        memory.onForecastOpened(storm, from = SheetDetent.EXPANDED)

        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute, trail, WeatherDetailRoute, storm))).isNull()
        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute, trail, WeatherDetailRoute)))
            .isEqualTo(SheetDetent.EXPANDED)
        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute, trail))).isEqualTo(SheetDetent.PEEK)
        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute, trail))).isNull()
    }

    @Test
    fun aForecastClosedUnderAnotherLeavesItsHeightToTheOneStillOpen() {
        memory.onForecastOpened(WeatherDetailRoute, from = SheetDetent.PEEK)
        memory.onForecastOpened(storm, from = SheetDetent.HALF)

        // The sheet stays as it is under the forecast still in front.
        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute, storm))).isNull()
        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute))).isEqualTo(SheetDetent.PEEK)
    }

    @Test
    fun bothClosingAtOnceGoBackToTheHeightBeforeTheFirst() {
        memory.onForecastOpened(WeatherDetailRoute, from = SheetDetent.PEEK)
        memory.onForecastOpened(storm, from = SheetDetent.EXPANDED)

        assertThat(memory.onForecastsClosed(listOf(MapHomeRoute))).isEqualTo(SheetDetent.PEEK)
    }
}
