package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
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
 * a hike, and the recording. Only the shell sees both the reading and the features' screens, so it
 * draws the chip and the features give it a place.
 */
@Composable
internal fun ShellWeatherChip(weather: ShellWeatherState, onOpenWeather: () -> Unit) {
    WeatherChipSlot(
        badgeStateFlow = weather.badgeStateFlow,
        temperatureUnit = weather.temperatureUnit,
        onClick = onOpenWeather,
        nowEpochMillisProvider = weather.nowEpochMillisProvider
    )
}
