package app.openhikes.feature.hikes

import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.RecordingPhase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * The hikes one finished import kept, in the order the file held them, and the moment the hiker
 * asked for it ([focus]): taken when the file arrived, so the choice can be told from anything the
 * hiker chose while it was being read.
 */
data class GpxImportLanding(val focus: MapFocusToken, val hikes: List<HikeSummary>)

/**
 * Hands imports finished on a screen, such as the library's own picker, to the one place that
 * decides whether each takes the map: [IncomingGpxImportViewModel], which belongs to the activity
 * and so is there whatever screen is up when an import ends. One landing per choice of the hiker's,
 * so files they chose together can later land as one.
 */
@Singleton
class GpxImportLandings @Inject constructor() {
    private val pending = Channel<GpxImportLanding>(Channel.UNLIMITED)

    fun land(landing: GpxImportLanding) {
        pending.trySend(landing)
    }

    internal val landings: ReceiveChannel<GpxImportLanding>
        get() = pending
}

/**
 * The recording or walk the hiker has under way, as [app.openhikes.core.map.MapFocusGate] compares
 * it: a recording outranks a walk, as everywhere else. A walk that movement along a trail started
 * by itself is left out while its start notice is up, because the hiker chose nothing: the file
 * they asked for may still open over it, as it would over a walk already going when they asked. Nor
 * is it a recording yet while a launch looks for one the last left unfinished, which every launch
 * does: a file that opened the app is often read in that very moment.
 */
internal fun activityUnderWay(recording: RecordingSessionState, walk: TrailWalkSessionState): MapActivity? = when {
    recording.isActive && recording.phase != RecordingPhase.RECOVERING -> MapActivity.Recording
    walk.isWalkActive && walk.startNotice?.hikeId != walk.walkedHikeId -> walk.walkedHikeId?.let(MapActivity::Walk)
    else -> null
}
