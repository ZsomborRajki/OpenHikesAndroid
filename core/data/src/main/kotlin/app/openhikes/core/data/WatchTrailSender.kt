package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WatchTrailSendOutcome
import kotlinx.coroutines.flow.Flow

/**
 * *Send to watch* on a hike's screen: puts the hike's trail on a nearby watch running OpenHikes,
 * to follow there with the watch's own location.
 */
interface WatchTrailSender {
    /**
     * Whether a watch with OpenHikes is nearby, checked while collected. A phone with no watch
     * (or without Play services) never emits `true`, so it shows no button.
     */
    val isWatchNearby: Flow<Boolean>

    suspend fun send(hikeId: HikeId): WatchTrailSendOutcome
}
