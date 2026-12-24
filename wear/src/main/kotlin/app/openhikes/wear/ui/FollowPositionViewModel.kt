package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.wear.follow.TrailFollowController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Where the hiker following a trail was last placed, and the clock that says how long ago. */
@HiltViewModel
class FollowPositionViewModel @Inject constructor(follow: TrailFollowController, private val clock: HikeClock) :
    ViewModel() {
    /** `null` with no trail followed or before a good fix. */
    val position: StateFlow<WatchFollowPosition?> = follow.position

    fun elapsedRealtimeMillis(): Long = clock.monotonicMillis()
}
