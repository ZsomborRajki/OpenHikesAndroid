package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.datastore.MapViewpointDataSource
import app.openhikes.core.model.MapViewpoint
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Remembers where the hiker last left the map, so the next launch can open there when it cannot
 * open on the hiker. Main-safe; the spot is device-local and never backed up.
 */
interface MapViewpointRepository {
    /** The saved viewpoint, or `null` when there is none or it cannot be read. */
    suspend fun lastViewpoint(): MapViewpoint?

    /** Saves [viewpoint], silently keeping the previous one if the write fails. */
    suspend fun saveViewpoint(viewpoint: MapViewpoint)
}

/**
 * Proto DataStore-backed [MapViewpointRepository]. A spot that fails to read or write only costs
 * the map its opening position, so I/O errors are swallowed rather than surfaced.
 */
@Singleton
internal class DataStoreMapViewpointRepository @Inject constructor(
    private val dataSource: MapViewpointDataSource,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : MapViewpointRepository {
    override suspend fun lastViewpoint(): MapViewpoint? = withContext(ioDispatcher) {
        try {
            dataSource.read()
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun saveViewpoint(viewpoint: MapViewpoint) {
        withContext(ioDispatcher) {
            try {
                dataSource.write(viewpoint)
            } catch (_: IOException) {
                // Keeping the previous spot is the best a failed write can do.
            }
        }
    }
}
