package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailArrivalFence
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Typed Proto DataStore backing for the trail Background Trail Tracking is armed for. Reads and
 * writes may throw [java.io.IOException]; callers decide what a failure costs.
 */
class ArmedTrailDataSource @Inject constructor(private val dataStore: DataStore<ArmedTrailPreferences>) {
    val armedTrail: Flow<ArmedTrail?> = dataStore.data.map { it.toArmedTrailOrNull() }

    suspend fun read(): ArmedTrail? = dataStore.data.first().toArmedTrailOrNull()

    suspend fun write(armed: ArmedTrail?) {
        dataStore.updateData { armed?.toPreferences() ?: ArmedTrailPreferences.getDefaultInstance() }
    }
}

private fun ArmedTrail.toPreferences(): ArmedTrailPreferences = armedTrailPreferences {
    isArmed = true
    hikeId = this@toPreferences.hikeId.value
    title = this@toPreferences.title
    routeRevision = this@toPreferences.routeRevision
    armedAtEpochMillis = this@toPreferences.armedAtEpochMillis
    seenAway = this@toPreferences.seenAway
    pieces += fence.pieces.map { piece ->
        armedTrailPiece {
            latitudes += piece.map { it.latitude }
            longitudes += piece.map { it.longitude }
        }
    }
}

/** The stored arming, or `null` when none is stored or what is stored cannot be a trail. */
private fun ArmedTrailPreferences.toArmedTrailOrNull(): ArmedTrail? {
    val decoded = if (isArmed && hikeId.isNotBlank()) piecesList.map { it.toCoordinatesOrNull() } else null
    val pieces = decoded?.takeIf { all -> all.none { it == null } }?.filterNotNull()
    return pieces?.takeIf { all -> all.any { it.size >= 2 } }?.let {
        ArmedTrail(
            hikeId = HikeId(hikeId),
            title = title,
            routeRevision = routeRevision,
            fence = TrailArrivalFence(it),
            armedAtEpochMillis = armedAtEpochMillis,
            seenAway = seenAway
        )
    }
}

/** The piece's coordinates, or `null` when its lists disagree or hold a place that isn't on Earth. */
private fun ArmedTrailPiece.toCoordinatesOrNull(): List<GeoCoordinate>? {
    val coordinates = latitudesList.zip(longitudesList).map { (latitude, longitude) ->
        runCatching { GeoCoordinate(latitude, longitude) }.getOrNull()
    }
    return coordinates.takeIf { latitudesCount == longitudesCount && it.none { coordinate -> coordinate == null } }
        ?.filterNotNull()
}
