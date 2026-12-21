package app.openhikes.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LiveUpdateNotificationController
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Decides when [HikeNotificationsHost] asks Android to let OpenHikes show notifications: while a
 * hike runs without them, not when one is about to start. A hike starts, or goes on, in many
 * places (the recording and hike screens, the map's controls, the Quick Settings tile, a launcher
 * shortcut, the watch, a trail that starts by itself), and all of them end up here, with the hike
 * already running: whatever the hiker answers, nothing waited for it. A hike that began with the
 * app closed is seen when the app next opens.
 *
 * A hiker who turned the question down is not asked at the next start. Android remembers a refusal,
 * but not a question closed without an answer, which it would put up again at every start; so
 * [UserSettings.notificationsDeclined] remembers both. Settings says why no notification shows.
 */
@HiltViewModel
class HikeNotificationsViewModel @Inject constructor(
    recordingController: RecordingController,
    trailWalkController: TrailWalkController,
    launchConfigHolder: LaunchConfigHolder,
    private val userSettingsRepository: UserSettingsRepository,
    private val liveUpdates: LiveUpdateNotificationController,
    @ApplicationScope private val applicationScope: CoroutineScope
) : ViewModel() {
    /** Whether the question went up since the hike last started or went on; once is enough. */
    private var asked = false

    /** Whether the running hike was seen without notifications, so its own is still to be shown. */
    private var seenWithout = false

    /** A paused hike is not running. Simulated location asks for no permission, as at a hike's start. */
    val hikeRunning: StateFlow<Boolean> = combine(
        recordingController.state,
        trailWalkController.sessionState,
        launchConfigHolder.current
    ) { recording, walk, launchConfig ->
        val running = recording.isCapturingFixes || walk.phase == TrailWalkPhase.FOLLOWING
        running && !launchConfig.enableSimulatedLocation
    }.distinctUntilChanged()
        .onEach { running -> if (!running) asked = false }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * Whether to put the question up now, answered with the app on screen and a hike running.
     * True counts as asked, so a rotation while Android's dialog is up doesn't bring a second one.
     *
     * [allowed] is whether OpenHikes may show notifications, and [refusedBefore] Android's own
     * memory of a refusal it would still let the app ask about again.
     */
    suspend fun shouldAsk(allowed: Boolean, refusedBefore: Boolean): Boolean {
        val declined = userSettingsRepository.userSettings
            .catch { failure -> if (failure is IOException) emit(UserSettings()) else throw failure }
            .first()
            .notificationsDeclined
        if (allowed) {
            showMissedNotification()
            if (declined) rememberDeclined(false)
            return false
        }
        seenWithout = true
        if (asked || declined || refusedBefore || !hikeRunning.value) return false
        asked = true
        return true
    }

    fun onDeclined() {
        asked = true
        rememberDeclined(true)
    }

    /** Android shows nothing for a hike that started without the grant until it is posted again. */
    private fun showMissedNotification() {
        if (!seenWithout) return
        seenWithout = false
        liveUpdates.onNotificationsAllowed()
    }

    private fun rememberDeclined(declined: Boolean) {
        applicationScope.launch {
            try {
                userSettingsRepository.setNotificationsDeclined(declined)
            } catch (_: IOException) {
                // Not remembered, so the next hike may ask once more; Android ends it at two refusals.
            }
        }
    }
}
