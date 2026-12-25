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
        GeoCoordinate.isOnGlobe(latitude, longitude)
    return if (isUsable) MapViewpoint(GeoCoordinate(latitude = latitude, longitude = longitude), zoom) else null
}
