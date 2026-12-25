package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import app.openhikes.feature.weather.WeatherChipSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val EmptyWeatherFlow: StateFlow<WeatherBadgeState> = MutableStateFlow(WeatherBadgeState.Idle)

/** What the weather chip in a sheet's header shows, and in which unit. */
@Immutable
data class ShellWeatherState(
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val badgeStateFlow: StateFlow<WeatherBadgeState> = EmptyWeatherFlow,
    val nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() }
)

/**
 * The one weather chip every sheet that has weather of its own puts in its header: the home sheet,
 * a hike, a community trail, and the recording. Only the shell sees both the reading and the
 * features' screens, so it draws the chip and the features give it a place and say what they are
 * [about]. A tap hands [onOpenForecast] the forecast to open.
 */
@Composable
internal fun ShellWeatherChip(
    weather: ShellWeatherState,
    about: WeatherSubject?,
    onOpenForecast: (OpenHikesRoute) -> Unit
) {
    WeatherChipSlot(
        badgeStateFlow = weather.badgeStateFlow,
        temperatureUnit = weather.temperatureUnit,
        about = about,
        onOpenForecast = { place ->
            onOpenForecast(
                place?.let {
                    PlaceWeatherRoute(it.placeName.orEmpty(), it.coordinate.latitude, it.coordinate.longitude)
                } ?: WeatherDetailRoute
            )
        },
        nowEpochMillisProvider = weather.nowEpochMillisProvider
    )
}

/** The weather chip for the home sheet, whose tap ends a search first. */
@Composable
internal fun rememberHomeWeatherChip(navigator: OpenHikesNavigator, onOpenWeather: () -> Unit): @Composable () -> Unit {
    val currentOnOpenWeather by rememberUpdatedState(onOpenWeather)
    return remember(navigator) { { navigator.weatherChip(null) { currentOnOpenWeather() } } }
}
