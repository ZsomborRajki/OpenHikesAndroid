package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeWeatherCheck
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.LocationFix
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
 * enough for a request. None is while the hiker's position stays on the phone ([staysOnPhone]), and
 * the repository asks again before each request, so one that was due anyway waits too until the app is
 * open. A process with no hike under way touches the weather only for a fix an open screen asked for,
 * never for one an arrival was confirmed with just before the app was opened.
 */
@Singleton
class HikeWeatherSync @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val locationFeed: LocationFeed,
    private val weatherRepository: WeatherRepository,
    private val launchConfigHolder: LaunchConfigHolder,
    @ApplicationScope private val applicationScope: CoroutineScope
) : HikeWeatherCheck {
    private val started = AtomicBoolean(false)

    // Read as things happen: a UI test's launch config arrives with its activity.
    private val runsWeather: Boolean
        get() = launchConfigHolder.current.value.runsWeather

    fun start() {
        if (!started.compareAndSet(false, true)) return
        weatherRepository.checkWith(this)
        applicationScope.launch { followHike() }
        applicationScope.launch { followHiker() }
    }

    override val mayAsk: Boolean
        get() = !staysOnPhone()

    override val session: WeatherAlertSession
        get() = if (runsWeather) {
            sessionOf(recordingController.state.value, trailWalkController.sessionState.value)
        } else {
            WeatherAlertSession.Browsing
        }

    /** The app is on screen: what was due while the position stayed on the phone may be asked now. */
    fun onAppForegrounded() {
        if (runsWeather) weatherRepository.resumeRequests()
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
            // A fix that is no place on earth would throw, and end this for the process.
            val coordinate = fix.coordinateOrNull ?: return@collect
            if (runsWeather && !staysOnPhone(fix)) weatherRepository.hikerMoved(coordinate)
        }
    }

    /** A recording is always the hiker's own start, so only trail following keeps anything back. */
    private fun staysOnPhone(): Boolean =
        trailWalkController.keepsPositionOnPhone() && !recordingController.state.value.isUnderWay

    /** Also a fix still on its way as the app opens, when it was no hike's: only the arrival check asked for it. */
    private fun staysOnPhone(fix: LocationFix): Boolean = staysOnPhone() ||
        (!isHikeUnderWay && !locationFeed.mayLeavePhone(fix))

    private val isHikeUnderWay: Boolean
        get() = recordingController.state.value.isUnderWay || trailWalkController.sessionState.value.isWalkActive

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
