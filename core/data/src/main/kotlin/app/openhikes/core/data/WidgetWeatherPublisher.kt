package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.publishesToWidget
import app.openhikes.core.model.toSharedWeatherReading
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/**
 * Publishes weather badge readings to [WidgetSnapshotStore] and requests widget redraws only when
 * the rendered corner figure or its subject would actually change.
 *
 * Deliberately bypasses the recording-precedence reload gate because both trail and recording
 * widgets display temperature (when matched to their subject).
 */
@Singleton
class WidgetWeatherPublisher @Inject constructor(
    private val store: WidgetSnapshotStore,
    private val dispatcher: WidgetUpdateDispatcher,
    private val userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock
) {
    /**
     * What a widget's weather corner renders: rounded whole degrees in the active unit paired with
     * the subject identity that determines which placed widgets display it.
     */
    data class Drawing(val roundedDegrees: Int, val unit: DistanceUnit, val subject: SharedWeatherReading.Subject)

    /**
     * Persists [state] (skipping in-flight [WeatherBadgeState.Loading]) and requests a widget
     * redraw only when the visible drawing before and after differs.
     *
     * @return `true` when a widget redraw was requested.
     */
    suspend fun publish(state: WeatherBadgeState): Boolean {
        if (!state.publishesToWidget) return false
        val unit = runCatching { userSettingsRepository.userSettings.first().distanceUnit }
            .recoverCatching { error ->
                if (error is IOException) DistanceUnit.METRIC else throw error
            }
            .getOrDefault(DistanceUnit.METRIC)
        return publish(reading = state.toSharedWeatherReading(), unit = unit)
    }

    /**
     * Writes or clears [reading], compares the persisted before/after drawings at the current
     * clock time, manages the expiry refresh timer, and requests a redraw only on visible change.
     */
    suspend fun publish(reading: SharedWeatherReading?, unit: DistanceUnit): Boolean {
        val now = clock.nowEpochMillis()
        val previous = store.loadWeather()
        if (reading != null) {
            store.saveWeather(reading)
        } else {
            store.clearWeather()
        }
        val persistedAfter = store.loadWeather()
        val before = drawingFor(previous, now, unit)
        val after = drawingFor(persistedAfter, now, unit)
        if (after != null && persistedAfter != null) {
            dispatcher.scheduleWeatherExpiryRefresh(persistedAfter.expiresAtEpochMillis)
        } else {
            dispatcher.cancelWeatherExpiryRefresh()
        }
        if (before == after) return false
        dispatcher.requestTrailWidgetUpdate()
        return true
    }

    companion object {
        private const val FAHRENHEIT_SCALE = 9.0 / 5.0
        private const val FAHRENHEIT_OFFSET = 32.0

        fun drawingFor(reading: SharedWeatherReading?, nowEpochMillis: Long, unit: DistanceUnit): Drawing? {
            val active = reading
                ?.takeIf { !it.isExpired(nowEpochMillis) && it.temperatureCelsius.isFinite() }
                ?: return null
            val degrees = when (unit) {
                DistanceUnit.METRIC -> active.temperatureCelsius.roundToInt()
                DistanceUnit.IMPERIAL -> {
                    (active.temperatureCelsius * FAHRENHEIT_SCALE + FAHRENHEIT_OFFSET).roundToInt()
                }
            }
            return Drawing(roundedDegrees = degrees, unit = unit, subject = active.subject)
        }
    }
}
