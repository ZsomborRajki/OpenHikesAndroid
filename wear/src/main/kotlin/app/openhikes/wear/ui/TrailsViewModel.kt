package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.surfaces.WatchSurfacesSync
import app.openhikes.wear.trail.WatchTrailMapRepository
import app.openhikes.wear.trail.WatchTrailRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The trails sent from the phone, the one being followed, the phone's hike, and the watch's own
 * for the home list.
 */
@HiltViewModel
class TrailsViewModel @Inject constructor(
    private val trails: WatchTrailRepository,
    private val maps: WatchTrailMapRepository,
    private val follow: TrailFollowController,
    private val location: WatchLocationSource,
    private val phoneRepository: PhoneRecordingRepository,
    recorder: WatchRecorder,
    private val sender: WatchWalkSender,
    private val surfaces: WatchSurfacesSync
) : ViewModel() {
    private val removeFailed = MutableStateFlow<String?>(null)

    val shelf: StateFlow<WatchTrailShelf?> = trails.shelf
    val following: StateFlow<TrailFollowState?> = follow.state
    val followServiceRefusedHikeId: StateFlow<String?> = follow.serviceRefusedHikeId
    val followLocationLostHikeId: StateFlow<String?> = follow.locationLostHikeId

    /** Whether Location is on in the watch's settings, followed while a screen shows. */
    val isLocationOn: StateFlow<Boolean> = location.isLocationOnIn(viewModelScope)
    val phone: StateFlow<WatchPhoneLinkState> = phoneRepository.state
    val recording: StateFlow<WatchRecordingState> = recorder.state
    val waiting: StateFlow<WaitingWalks> = sender.waiting

    /** The trail whose last removal the watch could not save, until it is tried again. */
    val removeFailedHikeId: StateFlow<String?> = removeFailed.asStateFlow()

    /**
     * The app came on screen, once a showing ([OnEachShowing]): read the kept trails, ask the phone
     * whether they are current, ask it for the map pictures they lack, and offer it the walks kept
     * for it. The hiker opening the app is an
     * ask for a round, so it sends during a recording too; the process starting is not one. They may
     * come from the watch's settings, where they allowed notifications.
     */
    fun onShown() {
        trails.load()
        trails.checkWithPhone()
        maps.fetch(asked = true)
        follow.onAppForegrounded()
        sender.send()
        surfaces.retryNotification()
    }

    /** Refresh the phone row on entry and return, sharing the recent request of any other screen. */
    fun onHomeShown() {
        phoneRepository.requestReadingIfQuiet()
    }

    /** The hiker answered the app's own request to post notifications. */
    fun onNotificationsAnswered() {
        surfaces.retryNotification()
    }

    fun hasPreciseLocation(): Boolean = location.hasPreciseLocation()

    fun follow(hikeId: String): Boolean = follow.start(hikeId)

    fun stopFollowing() {
        follow.stop()
    }

    /** Takes [hikeId] off the watch; the trail screen closes once the shelf no longer has it. */
    fun remove(hikeId: String) {
        removeFailed.value = null
        viewModelScope.launch {
            if (!trails.remove(hikeId)) removeFailed.value = hikeId
        }
    }

    fun dismissCue(id: Int) {
        follow.dismissCue(id)
    }
}
