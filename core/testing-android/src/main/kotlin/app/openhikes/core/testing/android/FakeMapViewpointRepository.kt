package app.openhikes.core.testing.android

import app.openhikes.core.data.MapViewpointRepository
import app.openhikes.core.model.MapViewpoint
import kotlinx.coroutines.CompletableDeferred

/**
 * In-memory [MapViewpointRepository]. Reads return [stored] at once unless [holdReads] is set, in
 * which case they wait until [releaseReads] is called, standing in for a slow disk.
 */
class FakeMapViewpointRepository(var stored: MapViewpoint? = null, holdReads: Boolean = false) :
    MapViewpointRepository {
    private val readGate = CompletableDeferred<Unit>().apply { if (!holdReads) complete(Unit) }

    val saved = mutableListOf<MapViewpoint>()

    override suspend fun lastViewpoint(): MapViewpoint? {
        readGate.await()
        return stored
    }

    override suspend fun saveViewpoint(viewpoint: MapViewpoint) {
        saved += viewpoint
        stored = viewpoint
    }

    fun releaseReads() {
        readGate.complete(Unit)
    }
}
