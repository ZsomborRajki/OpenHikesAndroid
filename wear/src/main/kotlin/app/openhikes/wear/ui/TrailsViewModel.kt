package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.trail.WatchTrailRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The trails sent from the phone, the one being followed, and the phone's hike for the home list.
 */
@HiltViewModel
class TrailsViewModel @Inject constructor(
    private val trails: WatchTrailRepository,
    private val follow: TrailFollowController,
    private val location: WatchLocationSource,
    phone: PhoneRecordingRepository
) : ViewModel() {
    val shelf: StateFlow<WatchTrailShelf?> = trails.shelf
    val following: StateFlow<TrailFollowState?> = follow.state
    val phone: StateFlow<WatchPhoneLinkState> = phone.state

    /** The app came to the front: read the kept trails, and ask the phone whether they are current. */
    fun onShown() {
        trails.load()
        trails.checkWithPhone()
        follow.resumeAfterGap()
    }

    fun hasPreciseLocation(): Boolean = location.hasPreciseLocation()

    fun follow(hikeId: String): Boolean = follow.start(hikeId)

    fun stopFollowing() {
        follow.stop()
    }

    fun remove(hikeId: String) {
        viewModelScope.launch { trails.remove(hikeId) }
    }

    fun dismissCue(id: Int) {
        follow.dismissCue(id)
    }
}
