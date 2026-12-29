package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkVersion
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * The hike this watch records on its own, and the walks it keeps for the phone.
 */
@HiltViewModel
class WatchRecordingViewModel @Inject constructor(
    private val recorder: WatchRecorder,
    private val sender: WatchWalkSender,
    private val location: WatchLocationSource,
    private val phone: PhoneRecordingRepository,
    private val clock: HikeClock
) : ViewModel() {
    val state: StateFlow<WatchRecordingState> = recorder.state
    val waiting: StateFlow<WaitingWalks> = sender.waiting

    /** Whether Location is on in the watch's settings, followed while the screen shows. */
    val isLocationOn: StateFlow<Boolean> = location.isLocationOnIn(viewModelScope)

    /**
     * Refresh the phone's recording state before a possible Start. Only [TrailsViewModel.onShown]
     * offers waiting walks on app entry, since this screen can open again within the same showing.
     */
    fun onShown() {
        phone.requestReadingIfQuiet()
    }

    fun hasPreciseLocation(): Boolean = location.hasPreciseLocation()

    /** The time on the clock the walk's own is counted on. */
    fun nowEpochMillis(): Long = clock.nowEpochMillis()

    fun start() {
        recorder.start()
    }

    fun pause() {
        recorder.pause()
    }

    fun resume() {
        recorder.resume()
    }

    fun stop() {
        recorder.stop()
    }

    fun continueInterrupted() {
        recorder.continueInterrupted()
    }

    fun saveInterrupted() {
        recorder.saveInterrupted()
    }

    fun retrySave() {
        recorder.retrySave()
    }

    fun retryRead() {
        recorder.retryRead()
    }

    fun discard() {
        recorder.discard()
    }

    fun acknowledge() {
        recorder.acknowledge()
        sender.acknowledgeDiscardFailed()
    }

    /** Offers the walks the phone rejected to it again. */
    fun retryRejected() {
        sender.retryRejected()
    }

    /** Deletes a walk the phone rejected, once the hiker confirmed. */
    fun discardRejected(walkId: String, version: WatchWalkVersion) {
        sender.discardRejected(walkId, version)
    }
}
