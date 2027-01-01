package app.openhikes.core.testing

import app.openhikes.core.common.elevation.GeoidHeight
import app.openhikes.core.common.elevation.GeoidModel
import app.openhikes.core.common.elevation.SeaLevelHeights
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** Sea level [seaLevelMeters] above the ellipsoid everywhere, in memory once [isLoaded] or read. */
class FakeGeoidModel(private val seaLevelMeters: Double = 45.0, var isLoaded: Boolean = true) : GeoidModel {
    /** Whether the map on disk cannot be read. */
    var fails: Boolean = false
    var loadCount: Int = 0
        private set

    override fun loadedHeight(latitude: Double, longitude: Double): GeoidHeight? =
        if (isLoaded) GeoidHeight(seaLevelMeters, errorMeters = 0.0) else null

    override fun loadHeight(latitude: Double, longitude: Double): GeoidHeight {
        loadCount += 1
        if (fails) throw IOException("No map of sea level")
        isLoaded = true
        return GeoidHeight(seaLevelMeters, errorMeters = 0.0)
    }
}

/** The rule for heights over [geoid], which reads its map at once when asked to. */
@Suppress("InjectDispatcher")
fun seaLevelHeights(geoid: GeoidModel = FakeGeoidModel()): SeaLevelHeights =
    SeaLevelHeights(geoid, CoroutineScope(EmptyCoroutineContext), Dispatchers.Unconfined)
