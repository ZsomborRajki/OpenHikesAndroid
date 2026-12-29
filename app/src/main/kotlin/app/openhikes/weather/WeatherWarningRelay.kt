package app.openhikes.weather

import android.os.Bundle
import androidx.annotation.MainThread
import app.openhikes.MainActivity
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.weather.WeatherWarningCodec
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.shell.OpenWarningRequest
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
    /**
     * Only the original notification identifies the tap across later revisions and withdrawals.
     * Each handoff has its own identity so even two taps resolving to the same warning cannot
     * answer or consume each other.
     */
    internal inner class Handoff(val original: OpenedWeatherWarning, standing: OpenedWeatherWarning? = null) {
        val request = standing?.let { warning ->
            OpenWarningRequest(warning) { pendingState.compareAndSet(this, null) }
        }
    }

    private var hasHandledTap = false
    private val pendingState = MutableStateFlow<Handoff?>(null)
    internal val pending: StateFlow<Handoff?> = pendingState.asStateFlow()

    /**
     * Tells the repository before this returns, so nothing the app does as it comes up announces
     * the warning again. One that is over opens no forecast: the app stays on what it shows.
     */
    @MainThread
    fun post(warning: OpenedWeatherWarning) {
        hasHandledTap = true
        val tap = Handoff(warning)
        pendingState.value = tap
        resolve(tap)
    }

    private fun resolve(tap: Handoff) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val standing = weatherRepository.openWarning(tap.original)
            pendingState.compareAndSet(tap, standing?.let { Handoff(tap.original, it) })
        }
    }

    fun saveTo(state: Bundle) {
        pendingState.value?.let { state.putString(KEY_TAPPED_WARNING, WeatherWarningCodec.encode(it.original)) }
    }

    /**
     * Only a new process needs the saved tap. Here the hiker may have tapped again since the save,
     * and even an empty relay can mean that newer tap was already shown or withdrawn.
     *
     * Before the new shell sees an answer, check that it still stands. Leave a lookup already
     * under way alone, including one just started by [WeatherWarningActivity].
     */
    @MainThread
    fun restoreFrom(state: Bundle?) {
        val current = pendingState.value
        if (!hasHandledTap) {
            WeatherWarningCodec.decode(state?.getString(KEY_TAPPED_WARNING))?.let(::post)
        } else if (current?.request != null) {
            val tap = Handoff(current.original)
            if (pendingState.compareAndSet(current, tap)) resolve(tap)
        }
    }

    private companion object {
        const val KEY_TAPPED_WARNING = "app.openhikes.weather.TAPPED_WARNING"
    }
}
