package app.openhikes.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LiveUpdateNotificationController
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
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
 * already running: whatever the hiker answers, nothing waited for it. A start Android can still
 * refuse is not a running hike yet, so the question never comes in front of one that fails. One that
 * waits because Location is off on the phone is under way: Android took it, it goes on by itself,
 * and its notification is how a hiker who left the app learns why it stands still. A hike that began with the app closed is seen when the
 * app next opens.
 *
 * A hiker who turned the question down is not asked at the next start. Android remembers a refusal,
 * but not a question closed without an answer, which it would put up again at every start; so
 * [UserSettings.notificationsDeclined] remembers both. Settings → Notifications & Tracking says why
 * no notification shows.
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

    /** How often Android withdrew the question unanswered since then. */
    private var withdrawals = 0

    /** Turned down since the app was opened: stands even when it could not be stored. */
    private var declinedNow = false

    /** A paused hike is not running. Simulated location asks for no permission, as at a hike's start. */
    val hikeRunning: StateFlow<Boolean> = combine(
        recordingController.state,
        trailWalkController.sessionState,
        launchConfigHolder.current
    ) { recording, walk, launchConfig ->
        val underWay = recording.isRunning || recording.isLocationOff || walk.isRunning || walk.isLocationOff
        underWay && !launchConfig.enableSimulatedLocation
    }.distinctUntilChanged()
        .onEach { running ->
            if (!running) {
                asked = false
                withdrawals = 0
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * Whether to put the question up now, answered with the app on screen and notifications not
     * allowed. True counts as asked, so a rotation while Android's dialog is up doesn't bring a
     * second one. [refusedBefore] is Android's own memory of a refusal it would still let the app
     * ask about again.
     */
    suspend fun shouldAsk(refusedBefore: Boolean): Boolean {
        val declined = refusedBefore || declinedNow || isDeclineStored()
        if (declined || asked || !hikeRunning.value) return false
        asked = true
        return true
    }

    fun onDeclined() {
        declinedNow = true
        rememberDeclined(true)
    }

    /**
     * Android took the question back unanswered, as it does when another one is already up: the
     * hiker may not have seen it, so it may come again the next time the app is back in front. Only
     * so often, in case a phone withdraws it every time.
     */
    fun onWithdrawn() {
        withdrawals += 1
        if (withdrawals < MAXIMUM_WITHDRAWALS) asked = false
    }

    /** Notifications are allowed, seen with the app on screen, whether or not a hike is under way. */
    suspend fun onAllowed() {
        // Android shows nothing for a hike that started without them until it is posted again.
        liveUpdates.onNotificationsAllowed()
        declinedNow = false
        if (isDeclineStored()) rememberDeclined(false)
    }

    private suspend fun isDeclineStored(): Boolean = userSettingsRepository.userSettings
        .catch { failure -> if (failure is IOException) emit(UserSettings()) else throw failure }
        .first()
        .notificationsDeclined

    private fun rememberDeclined(declined: Boolean) {
        applicationScope.launch {
            try {
                userSettingsRepository.setNotificationsDeclined(declined)
            } catch (_: IOException) {
                // Not remembered, so the next hike may ask once more; Android ends it at two refusals.
            }
        }
    }

    private companion object {
        const val MAXIMUM_WITHDRAWALS = 3
    }
}
