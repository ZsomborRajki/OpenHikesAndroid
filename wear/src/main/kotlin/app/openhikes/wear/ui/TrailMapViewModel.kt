package app.openhikes.wear.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.WatchCompass
import app.openhikes.wear.trail.WatchTrailMapRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

/** The map of a kept trail: its pictures, and where the hiker is on it and which way they face. */
@HiltViewModel
class TrailMapViewModel @Inject constructor(
    private val maps: WatchTrailMapRepository,
    compass: WatchCompass,
    private val clock: HikeClock,
    follow: TrailFollowController,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    /** The squares there are pictures of. */
    val held: StateFlow<Set<TileAddress>?> = maps.held

    /** Where the hiker following a trail is; `null` with none followed or before a good fix. */
    val position: StateFlow<WatchFollowPosition?> = follow.position

    /** The trail followed, as the fixes are matched against it; `null` with none followed. */
    val followedTrail: StateFlow<WatchTrail?> = follow.trail

    /**
     * The way the hiker faces, from true north: by the compass, or by the way they walk on a watch
     * without one. Listens to the compass while collected.
     */
    val heading: Flow<Double?> = combine(
        follow.position,
        compass.magneticHeadings().map<Double, Double?> { it }.onStart { emit(null) }
    ) { position, magnetic ->
        when {
            position == null -> null
            magnetic == null -> position.courseDegrees
            else -> HikerPosition.normalizeHeading(
                magnetic + compass.declinationDegrees(position.coordinate, position.fixEpochMillis)
            )
        }
    }.distinctUntilChanged()

    /** The clock [position]'s age is told by. */
    fun elapsedRealtimeMillis(): Long = clock.monotonicMillis()

    suspend fun mapOf(trail: WatchTrail): WatchTrailMap = withContext(defaultDispatcher) { WatchTrailMap(trail) }

    /** The picture of [square], or `null` when the watch has none that reads. */
    suspend fun picture(square: TileAddress): ImageBitmap? {
        val bytes = maps.read(square) ?: return null
        val picture = withContext(defaultDispatcher) {
            // Half the memory of full color, which a map does without.
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
        if (picture == null) maps.discard(square)
        return picture?.asImageBitmap()
    }
}
