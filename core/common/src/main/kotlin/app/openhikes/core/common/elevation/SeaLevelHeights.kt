package app.openhikes.core.common.elevation

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** How far sea level lies above the WGS84 ellipsoid at a place (below it when negative), and how surely. */
data class GeoidHeight(val meters: Double, val errorMeters: Double)

/**
 * Android's map of sea level, which it keeps on the device. A place on it has to be read from disk
 * once; the places around it are then in memory.
 */
interface GeoidModel {
    /** The sea level at a place already in memory, or `null`. Never blocks. */
    fun loadedHeight(latitude: Double, longitude: Double): GeoidHeight?

    /** The sea level at a place, read from disk if need be: never on the main thread. */
    @Throws(IOException::class)
    fun loadHeight(latitude: Double, longitude: Double): GeoidHeight
}

/** The height a location carries, as Android gives it; `null` for whatever the location does not say. */
data class GpsHeight(
    val latitude: Double,
    val longitude: Double,
    val ellipsoidMeters: Double?,
    val ellipsoidAccuracyMeters: Double?,
    val seaLevelMeters: Double?,
    val seaLevelAccuracyMeters: Double?
)

/** A height above sea level; [accuracyMeters] is `null` when it is not known. */
data class SeaLevelHeight(val meters: Double, val accuracyMeters: Double?)

/**
 * The one rule by which the phone and the watch take a height from a location: above sea level, as a
 * map, a trail's own heights and the iOS app count it, or none at all. What Android calls a
 * location's altitude is above the WGS84 ellipsoid, which lies about 45 m below the sea in Central
 * Europe and up to 100 m off it elsewhere, so it is never used as it is: two kinds of height in one
 * hike would read as climb nobody walked.
 *
 * A location that says its height above the sea is taken at its word; for any other, [geoid] gives
 * the difference. Fixes do not wait for the disk: until the map around the hiker is in memory, which
 * takes the first fix or two of a process, and again for one when they walk off the part read, they
 * have no height. A recording that begins or goes on meanwhile stores those points without one, as
 * it does every point whose height is not to be trusted.
 *
 * An ellipsoid height of exactly zero is how a source without altitude says so, and is none.
 */
@Singleton
class SeaLevelHeights @Inject constructor(
    private val geoid: GeoidModel,
    @ApplicationScope private val scope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val isLoading = AtomicBoolean()

    /** Never blocks: what is missing from memory is read for the fixes after this one. */
    fun of(gps: GpsHeight): SeaLevelHeight? = when {
        gps.ellipsoidMeters == 0.0 -> null
        gps.seaLevelMeters != null ->
            SeaLevelHeight(gps.seaLevelMeters, gps.seaLevelAccuracyMeters ?: gps.ellipsoidAccuracyMeters)
        gps.ellipsoidMeters?.isFinite() != true || !GeoCoordinate.isOnGlobe(gps.latitude, gps.longitude) -> null
        else -> {
            val seaLevel = geoid.loadedHeight(gps.latitude, gps.longitude)
            if (seaLevel == null) load(gps.latitude, gps.longitude)
            seaLevel?.let {
                SeaLevelHeight(
                    meters = gps.ellipsoidMeters - it.meters,
                    accuracyMeters = gps.ellipsoidAccuracyMeters?.let { accuracy -> hypot(accuracy, it.errorMeters) }
                )
            }
        }
    }

    /**
     * The height of a point that an app version which still recorded ellipsoid heights left in a
     * journal, for a recording an update of the app came into: the rest of it is above sea level.
     * Points carried over from a trail have the trail's own heights and keep them. Reads the disk.
     */
    fun ofEarlierVersion(point: RecordingPoint): Double? {
        val meters = point.elevationMeters
        return when {
            point.hasFlag(RecordingPointFlags.CARRIED) -> meters
            meters == null || meters == 0.0 -> null
            else -> try {
                meters - geoid.loadHeight(point.latitude, point.longitude).meters
            } catch (_: IOException) {
                null
            }
        }
    }

    private fun load(latitude: Double, longitude: Double) {
        if (!isLoading.compareAndSet(false, true)) return
        scope.launch(ioDispatcher) {
            try {
                geoid.loadHeight(latitude, longitude)
            } catch (_: IOException) {
                // The next fix asks again.
            } finally {
                isLoading.set(false)
            }
        }
    }
}
