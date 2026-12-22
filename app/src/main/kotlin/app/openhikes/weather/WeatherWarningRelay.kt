package app.openhikes.weather

import app.openhikes.MainActivity
import app.openhikes.core.model.OpenedWeatherWarning
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-memory handoff of a tapped weather warning from [WeatherWarningActivity] to [MainActivity]. */
@Singleton
class WeatherWarningRelay @Inject constructor() {
    private val pendingState = MutableStateFlow<OpenedWeatherWarning?>(null)

    /** The warning last tapped, until [consume]; a newer tap takes an unanswered one's place. */
    val pending: StateFlow<OpenedWeatherWarning?> = pendingState.asStateFlow()

    fun post(warning: OpenedWeatherWarning) {
        pendingState.value = warning
    }

    /** Whether [warning] was still the one waiting, which it no longer is. */
    fun consume(warning: OpenedWeatherWarning): Boolean = pendingState.compareAndSet(warning, null)
}
