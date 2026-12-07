package app.openhikes.core.location

import app.openhikes.core.model.HikerPosition
import kotlinx.coroutines.flow.Flow

/**
 * Foreground source for the map's live location dot.
 *
 * Deliberately separate from [LocationFeed]: that feed has a single listener whose provider and
 * interval belong to the recording and trail-following engines ([LocationFeed.startUpdates] takes
 * their energy profile). Sharing it would let an open map change how a hike is sampled, and would
 * leave the dot frozen whenever nothing is being recorded.
 *
 * [position] is cold. Platform location and compass listeners are registered only while it is
 * collected and are removed when collection stops, so a backgrounded map costs no battery. It emits
 * `null` while location access is denied or before the first fix arrives.
 */
interface HikerPositionFeed {
    val position: Flow<HikerPosition?>
}
