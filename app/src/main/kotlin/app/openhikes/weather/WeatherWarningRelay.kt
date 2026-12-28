package app.openhikes.weather

import android.os.Bundle
import app.openhikes.MainActivity
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.weather.WeatherWarningCodec
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.OpenedWeatherWarning
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Handoff of a tapped weather warning from [WeatherWarningActivity] to the shell in [MainActivity].
 *
 * The warning waits here until the shell has opened its forecast and says so, so a rotation in
 * between loses nothing; [MainActivity] keeps it in its saved state for the case that Android ends
 * the process first.
 */
@Singleton
class WeatherWarningRelay @Inject constructor(
    private val weatherRepository: WeatherRepository,
    @param:ApplicationScope private val scope: CoroutineScope
) {
    /** The warning last tapped, until it is shown or found to be over. */
    private val tapped = MutableStateFlow<OpenedWeatherWarning?>(null)
    private val pendingState = MutableStateFlow<OpenedWeatherWarning?>(null)

    /** The tapped warning, once it is known to stand still and until [consume]. */
    val pending: StateFlow<OpenedWeatherWarning?> = pendingState.asStateFlow()

    /**
     * Tells the repository before this returns, so nothing the app does as it comes up announces
     * the warning again. One that is over opens no forecast: the app stays on what it shows.
     */
    fun post(warning: OpenedWeatherWarning) {
        tapped.value = warning
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val standing = weatherRepository.openWarning(warning)
            if (standing == null) {
                consume(warning)
            } else if (tapped.compareAndSet(warning, standing)) {
                pendingState.value = standing
            }
        }
    }

    fun consume(warning: OpenedWeatherWarning) {
        pendingState.compareAndSet(warning, null)
        tapped.compareAndSet(warning, null)
    }

    fun saveTo(state: Bundle) {
        tapped.value?.let { state.putString(KEY_TAPPED_WARNING, WeatherWarningCodec.encode(it)) }
    }

    /** Takes up a warning an ended process had not shown yet. */
    fun restoreFrom(state: Bundle?) {
        if (tapped.value == null) WeatherWarningCodec.decode(state?.getString(KEY_TAPPED_WARNING))?.let(::post)
    }

    private companion object {
        const val KEY_TAPPED_WARNING = "app.openhikes.weather.TAPPED_WARNING"
    }
}
