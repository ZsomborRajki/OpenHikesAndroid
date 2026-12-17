package app.openhikes.core.common.watch

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailPackaging
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A trail on the wire: the line as one flat array of latitude, longitude pairs (already rounded
 * by [WatchTrailPackaging]), and junctions under one-letter keys, because a trail is the one
 * payload whose size is a budget.
 */
@Serializable
internal data class TrailWire(
    val schemaVersion: Int,
    val hikeId: String,
    val title: String,
    val coordinates: List<Double>,
    val pauseIndices: List<Int> = emptyList(),
    val junctions: List<JunctionWire> = emptyList(),
    val lengthMeters: Double,
    val toleranceMeters: Double,
    val sentAtEpochMillis: Long,
    val distanceUnit: String = UNIT_METRIC,
    val isRefresh: Boolean = false
)

@Serializable
internal data class JunctionWire(
    @SerialName("d") val distanceMeters: Double,
    @SerialName("e") val towardsEnd: String? = null,
    @SerialName("s") val towardsStart: String? = null
)

internal const val TRAIL_SCHEMA_VERSION = 1
private const val UNIT_METRIC = "metric"
private const val UNIT_IMPERIAL = "imperial"
private const val MAX_ID_CHARACTERS = 128
private const val MIN_LATITUDE = -90.0
private const val MAX_LATITUDE = 90.0
private const val MIN_LONGITUDE = -180.0
private const val MAX_LONGITUDE = 180.0

internal fun WatchTrail.toWire(isRefresh: Boolean): TrailWire = TrailWire(
    schemaVersion = TRAIL_SCHEMA_VERSION,
    hikeId = hikeId,
    title = title,
    coordinates = points.flatMap { listOf(it.latitude, it.longitude) },
    pauseIndices = pauseIndices,
    junctions = junctions.map { JunctionWire(it.distanceMeters, it.towardsEnd?.storedId, it.towardsStart?.storedId) },
    lengthMeters = lengthMeters,
    toleranceMeters = toleranceMeters,
    sentAtEpochMillis = sentAtEpochMillis,
    distanceUnit = when (distanceUnit) {
        DistanceUnit.METRIC -> UNIT_METRIC
        DistanceUnit.IMPERIAL -> UNIT_IMPERIAL
    },
    isRefresh = isRefresh
)

/**
 * The trail, or `null` for anything a well-formed phone would not have sent: another schema, a
 * blank id, a line out of range or over budget, pauses out of order or off the line, a junction
 * with an unknown turn or a negative distance, or figures that are not finite.
 */
internal fun TrailWire.toModel(): WatchTrail? {
    val pointCount = coordinates.size / 2
    val points = if (coordinates.size % 2 == 0 && pointCount in 2..WatchTrailPackaging.POINT_BUDGET) {
        (0 until pointCount).map { coordinates[it * 2] to coordinates[it * 2 + 1] }
            .takeIf { pairs -> pairs.all { (lat, lon) -> isLatitude(lat) && isLongitude(lon) } }
            ?.map { (lat, lon) -> GeoCoordinate(lat, lon) }
    } else {
        null
    }
    val pausesValid = pauseIndices.all { it in 1 until pointCount } &&
        pauseIndices.zipWithNext().all { (a, b) -> a < b }
    val unit = when (distanceUnit) {
        UNIT_METRIC -> DistanceUnit.METRIC
        UNIT_IMPERIAL -> DistanceUnit.IMPERIAL
        else -> null
    }
    val junctionModels = junctions.takeIf { it.size <= WatchTrail.JUNCTION_BUDGET }?.map { it.toModel() }
    val valid = schemaVersion == TRAIL_SCHEMA_VERSION &&
        hikeId.isNotBlank() &&
        hikeId.length <= MAX_ID_CHARACTERS &&
        title.length <= WatchTrail.MAX_TITLE_CHARACTERS &&
        lengthMeters.isFinite() &&
        lengthMeters > 0.0 &&
        toleranceMeters.isFinite() &&
        toleranceMeters >= 0.0 &&
        sentAtEpochMillis > 0L &&
        pausesValid
    return if (valid &&
        unit != null &&
        points != null &&
        junctionModels != null &&
        junctionModels.none { it == null }
    ) {
        WatchTrail(
            hikeId = hikeId,
            title = title,
            points = points,
            pauseIndices = pauseIndices,
            junctions = junctionModels.filterNotNull(),
            lengthMeters = lengthMeters,
            toleranceMeters = toleranceMeters,
            sentAtEpochMillis = sentAtEpochMillis,
            distanceUnit = unit
        )
    } else {
        null
    }
}

private fun JunctionWire.toModel(): TrailJunction? {
    val end = towardsEnd?.let { id -> JunctionManeuver.entries.firstOrNull { it.storedId == id } ?: return null }
    val start = towardsStart?.let { id -> JunctionManeuver.entries.firstOrNull { it.storedId == id } ?: return null }
    return if (distanceMeters.isFinite() && distanceMeters >= 0.0) TrailJunction(distanceMeters, end, start) else null
}

private fun isLatitude(value: Double) = value.isFinite() && value in MIN_LATITUDE..MAX_LATITUDE

private fun isLongitude(value: Double) = value.isFinite() && value in MIN_LONGITUDE..MAX_LONGITUDE
