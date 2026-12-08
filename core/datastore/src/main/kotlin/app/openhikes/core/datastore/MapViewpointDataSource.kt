package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapViewpoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * Typed Proto DataStore backing for where the map was last left. Reads and writes may throw
 * [java.io.IOException]; callers decide what a failure costs.
 */
class MapViewpointDataSource @Inject constructor(private val dataStore: DataStore<MapViewpointPreferences>) {
    /** The saved viewpoint, or `null` when none was saved or the stored one is out of range. */
    suspend fun read(): MapViewpoint? = dataStore.data.first().toViewpointOrNull()

    suspend fun write(viewpoint: MapViewpoint) {
        dataStore.updateData { prefs ->
            prefs.copy {
                hasViewpoint = true
                latitude = viewpoint.center.latitude
                longitude = viewpoint.center.longitude
                zoom = viewpoint.zoom
            }
        }
    }
}

private fun MapViewpointPreferences.toViewpointOrNull(): MapViewpoint? {
    val isUsable = hasViewpoint &&
        zoom.isFinite() &&
        latitude in MIN_LATITUDE..MAX_LATITUDE &&
        longitude in MIN_LONGITUDE..MAX_LONGITUDE
    return if (isUsable) MapViewpoint(GeoCoordinate(latitude = latitude, longitude = longitude), zoom) else null
}

private const val MIN_LATITUDE = -90.0
private const val MAX_LATITUDE = 90.0
private const val MIN_LONGITUDE = -180.0
private const val MAX_LONGITUDE = 180.0
