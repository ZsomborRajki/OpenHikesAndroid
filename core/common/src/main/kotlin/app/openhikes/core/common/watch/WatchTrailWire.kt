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
    val points = pointsOrNull()?.takeIf { hasValidHeader() && pausesFit(it.size) }
    val unit = unitOrNull()
    val junctionModels = junctions.takeIf { it.size <= WatchTrail.JUNCTION_BUDGET }
        ?.map { it.toModel() }
        ?.takeIf { models -> models.none { it == null } }
    return if (points != null && unit != null && junctionModels != null) {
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

private fun TrailWire.hasValidHeader(): Boolean = schemaVersion == TRAIL_SCHEMA_VERSION &&
    hikeId.isNotBlank() &&
    hikeId.length <= MAX_ID_CHARACTERS &&
    title.length <= WatchTrail.MAX_TITLE_CHARACTERS &&
    isPositive(lengthMeters) &&
    isNonNegative(toleranceMeters) &&
    sentAtEpochMillis > 0L

private fun TrailWire.pointsOrNull(): List<GeoCoordinate>? {
    val pointCount = coordinates.size / 2
    val fits = coordinates.size % 2 == 0 && pointCount in 2..WatchTrailPackaging.POINT_BUDGET
    return (0 until pointCount).takeIf { fits }
        ?.map { coordinates[it * 2] to coordinates[it * 2 + 1] }
        ?.takeIf { pairs -> pairs.all { (lat, lon) -> isLatitude(lat) && isLongitude(lon) } }
        ?.map { (lat, lon) -> GeoCoordinate(lat, lon) }
}

private fun TrailWire.pausesFit(pointCount: Int): Boolean = pauseIndices.all { it in 1 until pointCount } &&
    pauseIndices.zipWithNext().all { (a, b) -> a < b }

private fun TrailWire.unitOrNull(): DistanceUnit? = when (distanceUnit) {
    UNIT_METRIC -> DistanceUnit.METRIC
    UNIT_IMPERIAL -> DistanceUnit.IMPERIAL
    else -> null
}

private fun JunctionWire.toModel(): TrailJunction? {
    val end = towardsEnd?.let(::maneuverOf)
    val start = towardsStart?.let(::maneuverOf)
    val known = (towardsEnd == null || end != null) && (towardsStart == null || start != null)
    return if (known && isNonNegative(distanceMeters)) TrailJunction(distanceMeters, end, start) else null
}

private fun maneuverOf(id: String): JunctionManeuver? = JunctionManeuver.entries.firstOrNull { it.storedId == id }

private fun isPositive(value: Double) = value.isFinite() && value > 0.0

private fun isNonNegative(value: Double) = value.isFinite() && value >= 0.0

private fun isLatitude(value: Double) = value.isFinite() && value in MIN_LATITUDE..MAX_LATITUDE

private fun isLongitude(value: Double) = value.isFinite() && value in MIN_LONGITUDE..MAX_LONGITUDE
