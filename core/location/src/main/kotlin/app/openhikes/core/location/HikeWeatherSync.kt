package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.WeatherAlertSession
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Tells the weather where the hiker is, and which hike is under way, for as long as OpenHikes runs:
 * a severe-weather warning may interrupt only a hike, and must be about where the hiker is by then.
 *
 * It follows the recording and the followed trail themselves, never a screen: both go on in their
 * foreground service after the hiker swipes OpenHikes away, and end from a notification, the tile,
 * or the watch with no screen to notice. What the hiker looks at (a trail, a place) is the map
 * shell's to say. A pause, also the hiker's own, is still the same hike: the badge stays pinned, and
 * the forecast follows whatever fixes the watch for them moving on still brings.
 *
 * Every fix is handed over as it comes, and [WeatherRepository] alone decides which are far and late
 * enough for a request. None is while [TrailWalkSessionState.usesPhoneDataOnly] says that what trail
 * following does with OpenHikes closed stays on the phone. A process with no hike under way touches
 * the weather only for a fix an open screen asked for.
 */
@Singleton
class HikeWeatherSync @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val locationFeed: LocationFeed,
    private val weatherRepository: WeatherRepository,
    private val launchConfigHolder: LaunchConfigHolder,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)

    // Read as things happen: a UI test's launch config arrives with its activity.
    private val runsWeather: Boolean
        get() = launchConfigHolder.current.value.runsWeather

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch { followHike() }
        applicationScope.launch { followHiker() }
    }

    private suspend fun followHike() {
        var told: WeatherAlertSession = WeatherAlertSession.Browsing
        combine(recordingController.state, trailWalkController.sessionState, ::sessionOf)
            .distinctUntilChanged()
            .collect { session ->
                if (!runsWeather || session == told) return@collect
                if (session == WeatherAlertSession.Recording) {
                    weatherRepository.pinToHiker(
                        recordingController.trace.value.lastCoordinate ?: locationFeed.lastKnownCoordinate()
                    )
                } else if (told == WeatherAlertSession.Recording) {
                    weatherRepository.unpinFromHiker()
                }
                weatherRepository.updateAlertSession(session)
                told = session
            }
    }

    private suspend fun followHiker() {
        locationFeed.fixes.collect { fix ->
            val staysOnPhone = trailWalkController.sessionState.value.usesPhoneDataOnly &&
                !recordingController.state.value.isUnderWay
            if (runsWeather && !staysOnPhone) weatherRepository.hikerMoved(fix.coordinate)
        }
    }

    private fun sessionOf(recording: RecordingSessionState, walk: TrailWalkSessionState): WeatherAlertSession {
        val walkedHikeId = walk.walkedHikeId
        return when {
            recording.isUnderWay -> WeatherAlertSession.Recording
            walk.isWalkActive && walkedHikeId != null && !walk.usesPhoneDataOnly ->
                WeatherAlertSession.Walking(walkedHikeId)
            else -> WeatherAlertSession.Browsing
        }
    }

    /** Not one being saved, or one whose save failed: the hiker has stopped it. */
    private val RecordingSessionState.isUnderWay: Boolean
        get() = isStoppable && sessionId != null
}
