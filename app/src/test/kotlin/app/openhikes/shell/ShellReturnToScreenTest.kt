package app.openhikes.shell

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.RouteEditRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [returnToOrOpen] and the callers that share it leave one entry for the screen asked for, with the
 * sheet high enough to show it.
 */
class ShellReturnToScreenTest {
    private val trail = HikeDetailRoute(HikeId("h-1"))
    private var searchExits = 0

    @Test
    fun aRequestUnderTheForecastOrMapModesEndsAboveThePeekTheyWereOpenedFrom() {
        val forecast = controllersOn(MapHomeRoute, RecordingRoute, WeatherDetailRoute, detent = SheetDetent.HALF)
        forecast.detentMemory.onForecastOpened(WeatherDetailRoute, from = SheetDetent.PEEK)
        val mapModes = controllersOn(MapHomeRoute, RecordingRoute, MapModesRoute, detent = SheetDetent.HALF)
        mapModes.detentBeforeMapModes = SheetDetent.PEEK

        for (controllers in listOf(forecast, mapModes)) {
            controllers.returnToOrOpen(RecordingRoute, exitSearch = {})

            assertThat(controllers.backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
            assertThat(controllers.sheetDetent).isEqualTo(SheetDetent.HALF)
            // Nothing is left to lower the sheet again once the shell has drawn the new back stack.
            assertThat(controllers.detentMemory.beforeForecasts).isEmpty()
            assertThat(controllers.detentBeforeMapModes).isNull()
        }
    }

    @Test
    fun theCapsuleARecordInsteadAndTheTrailMakerShortcutReturnTheSameWay() {
        val capsule = controllersOn(MapHomeRoute, trail, WeatherDetailRoute)
        capsule.openActiveActivityRoute(trail, exitSearch = {}, clearFocus = {})
        assertThat(capsule.backStack.toList()).containsExactly(MapHomeRoute, trail).inOrder()

        val recordInstead = controllersOn(MapHomeRoute, RecordingRoute, trail)
        var started = 0
        recordInstead.proceedToRecordingRoute(
            isRecordingActive = false,
            exitSearch = {},
            clearFocus = {},
            carrying = null,
            onRequestAutoStartRecording = { started += 1 }
        )
        assertThat(recordInstead.backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(started).isEqualTo(1)

        val shortcut = controllersOn(MapHomeRoute, TrailMakerRoute, trail, detent = SheetDetent.EXPANDED)
        shortcut.openTrailMaker(exitSearch = {}, clearFocus = {})
        assertThat(shortcut.backStack.toList()).containsExactly(MapHomeRoute, TrailMakerRoute).inOrder()
        // So a trail finished under the other screen gives way to the new one asked for.
        assertThat(shortcut.navigator.returnedTo).isEqualTo(TrailMakerRoute)
        assertThat(shortcut.sheetDetent).isEqualTo(SheetDetent.HALF)
    }

    @Test
    fun aRequestFromTheHomeScreenEndsAnOpenSearchAndOpensTheScreen() {
        val controllers = controllersOn(MapHomeRoute, detent = SheetDetent.PEEK)
        controllers.isSearchActive = true

        controllers.returnToOrOpen(trail, exitSearch = { searchExits += 1 })

        assertThat(searchExits).isEqualTo(1)
        assertThat(controllers.backStack.toList()).containsExactly(MapHomeRoute, trail).inOrder()
        assertThat(controllers.sheetDetent).isEqualTo(SheetDetent.HALF)
    }

    @Test
    fun aTappedWeatherWarningOpensOneHalfHeightForecastOverTheRecordingAndGivesItsHeightBack() {
        val controllers = controllersOn(MapHomeRoute, RecordingRoute, detent = SheetDetent.PEEK)

        repeat(2) { controllers.openForecast(storm, exitSearch = {}, clearFocus = {}) }

        assertThat(controllers.backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, stormForecast).inOrder()
        assertThat(controllers.sheetDetent).isEqualTo(SheetDetent.HALF)
        controllers.navigator.pop()
        assertThat(controllers.detentMemory.onForecastsClosed(controllers.backStack)).isEqualTo(SheetDetent.PEEK)
    }

    @Test
    fun aRouteEditOverAnOpenForecastIsAskedFirstAndKeepsItsHeight() {
        val edit = RouteEditRoute(HikeId("h-1"))
        val controllers = controllersOn(MapHomeRoute, stormForecast, trail, edit)

        controllers.openForecast(storm, exitSearch = {}, clearFocus = {})

        assertThat(controllers.backStack.toList()).containsExactly(MapHomeRoute, stormForecast, edit).inOrder()
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(edit)
        assertThat(controllers.sheetDetent).isEqualTo(SheetDetent.HALF)
    }

    private val storm = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert("storm-1"),
        origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, WeatherTestFixtures.DEFAULT_NOW_MILLIS),
        placeName = "Thumsee"
    )
    private val stormForecast = PlaceWeatherRoute(
        name = "Thumsee",
        latitude = WeatherTestFixtures.THUMSEE_COORDINATE.latitude,
        longitude = WeatherTestFixtures.THUMSEE_COORDINATE.longitude,
        warning = storm
    )

    private fun controllersOn(vararg routes: NavKey, detent: SheetDetent = SheetDetent.HALF): ShellNavControllers {
        val backStack = NavBackStack(*routes)
        return ShellNavControllers(
            sheetDetentState = mutableStateOf(detent),
            detentMemory = SheetDetentMemory(mutableStateOf(null), mutableStateOf(emptyList())),
            isSearchActiveState = mutableStateOf(false),
            isCommunitySelectedState = mutableStateOf(false),
            backStack = backStack,
            navigator = OpenHikesNavigator(backStack)
        )
    }
}
