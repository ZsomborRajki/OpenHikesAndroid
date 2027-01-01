package app.openhikes.shell

import android.util.Log
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingAutoStart
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.ui.navigation.RecordingRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One request to open the recording screen, numbered so each is acted on once. It starts nothing. */
internal data class ProceedToRecordingRequest(val token: Long)

/**
 * Begins the recording a tap on the map, the tile or the launcher shortcut asks for, and opens
 * the recording screen to show what comes of it. The tile and shortcut land here only after
 * QuickSettingsRecordingCoordinator.foregroundStartHandoff has settled recovery and checked for a walk.
 *
 * ## One start for one tap
 *
 * What a tap comes to is settled in the tap, before anything of it is drawn, and its start is in one
 * place from then on:
 *
 * - **With the recorder**, when precise location is allowed and there is nothing to ask. The recorder
 *   carries it through whatever becomes of the screens ([RecordingController.start]), and a start that
 *   comes to nothing is told of from its state ([RecordingSessionState.isStartLost]). No copy of it is
 *   left in the back stack or in saved state. So Back before the recording screen is drawn takes
 *   nothing away, and a turned phone or a new process has nothing to start again.
 * - **With [RecordingEntryCoordinator]**, when Android has to be asked first, which only the recording
 *   screen does. That screen takes it once. Closed before it came to that, the start is over
 *   ([onScreensShown], [onShellGone]): a link that opens the screen later must find nothing to start.
 *
 * A second tap finds the first one's start under way ([isRecordingOrStarting]) and only shows it.
 *
 * ## Away from the screen
 *
 * A tap can wait before it comes here, for the launch to look for what the last one left open or for
 * a walk to be stored, and the hiker may put the phone away meanwhile. The recorder is asked all the
 * same: Android allows the location service for some seconds after the app left the screen, and when
 * it does not, the hiker is told so. Kept until they are back, the start would leave them walking
 * unrecorded with nothing to say it.
 */
internal class MapRecordingStart(
    private val recordingController: RecordingController,
    private val entryCoordinator: RecordingEntryCoordinator,
    private val locationFeed: LocationFeed,
    private val launchConfigHolder: LaunchConfigHolder,
    private val scope: CoroutineScope
) {
    private val screenRequestState = MutableStateFlow<ProceedToRecordingRequest?>(null)
    private var nextToken: Long = 1L
    private var isScreenOpen = false
    private var startLeftToScreen: RecordingAutoStart? = null

    /** Kept until the shell opens the recording screen for it, which a turned phone only delays. */
    val screenRequest: StateFlow<ProceedToRecordingRequest?> = screenRequestState.asStateFlow()

    /** Read in this order, no start slips through: one is pending until the state shows what came of it. */
    val isRecordingOrStarting: Boolean
        get() = recordingController.isStartPending || recordingController.state.value.holdsRecording

    /**
     * Starts a recording that begins with [carrying], unless one is there, on its way, or kept unsaved
     * in the journal, and opens the recording screen, which then shows that one instead.
     */
    fun startAndShow(carrying: RecordingSeed?) {
        // This tap stands for a start whose screen never came to it.
        entryCoordinator.consumeAutoStartRequest()
        if (!isRecordingOrStarting && recordingController.state.value.keptRecording == null) {
            if (hasNothingToAsk()) {
                askRecorder(carrying)
            } else {
                startLeftToScreen = entryCoordinator.requestAutoStart(carrying)
            }
        }
        show()
    }

    /** Opens the recording screen and starts nothing. */
    fun show() {
        screenRequestState.value = ProceedToRecordingRequest(nextToken++)
    }

    fun consumeScreenRequest(token: Long) {
        if (screenRequestState.value?.token != token) return
        screenRequestState.value = null
        // The shell opens it in the same breath.
        isScreenOpen = true
    }

    /**
     * The shell shows [screens] now. What was left to the recording screen ends with it, also when the
     * hiker went Back before it was composed: a start it was to ask Android about, and the walk a failed
     * *Record Instead* could be tried again with ([RecordingController.unclaimedSeed]).
     */
    fun onScreensShown(screens: List<Any>) {
        val wasOpen = isScreenOpen
        isScreenOpen = RecordingRoute in screens
        if (wasOpen && !isScreenOpen && screenRequestState.value == null) endWhatWasLeftToScreen()
    }

    /** The map is gone for good, not only turned, and with it a recording screen that was yet to open. */
    fun onShellGone() {
        if (isScreenOpen || screenRequestState.value != null) endWhatWasLeftToScreen()
    }

    private fun endWhatWasLeftToScreen() {
        startLeftToScreen?.let(entryCoordinator::withdrawAutoStart)
        startLeftToScreen = null
        recordingController.letGoOfUnclaimedWalk()
    }

    private fun hasNothingToAsk(): Boolean {
        if (launchConfigHolder.current.value.enableSimulatedLocation) return true
        locationFeed.refreshPermissionStatus()
        return locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE
    }

    /**
     * Undispatched, so the recorder has the start before the tap returns. Whatever breaks one off, the
     * recorder has said so in its state by then, and the hiker reads it there: it must not end the app,
     * and whatever else runs in it, as well.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun askRecorder(carrying: RecordingSeed?) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recordingController.start(carrying)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unforeseen: Exception) {
                Log.e(LOG_TAG, "A start came to nothing, and the recorder has said so", unforeseen)
            }
        }
    }

    private companion object {
        const val LOG_TAG = "MapRecordingStart"
    }
}
