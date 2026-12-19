package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.link.PhoneRecordingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * The watch app's one screen: the phone's hike, and the buttons that drive it.
 */
@HiltViewModel
class PhoneRecordingViewModel @Inject constructor(private val repository: PhoneRecordingRepository) : ViewModel() {
    val state: StateFlow<WatchPhoneLinkState> = repository.state

    /**
     * Keeps the phone's watching lease open for as long as the caller runs, which the screen does
     * only while it is started: figures then arrive at the phone's update floor.
     */
    suspend fun keepWatching() {
        while (true) {
            repository.requestReading()
            delay(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS)
        }
    }

    /** Sends [action] for the recording named by [recordingToken], the one on screen when pressed. */
    fun press(action: WatchRecordingAction, recordingToken: String) {
        repository.press(action, recordingToken)
    }

    fun acknowledgeRefusal() {
        repository.acknowledgeRefusal()
    }
}
