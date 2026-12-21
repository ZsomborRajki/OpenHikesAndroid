package app.openhikes.core.common.widget

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWalkDirection
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Strict JSON codec for device-local widget snapshots stored in `noBackupFilesDir/widget/`.
 *
 * Rejects unsupported schema versions, non-finite coordinates/figures, and blank identifiers so a
 * corrupt file degrades gracefully to an empty widget state instead of crashing updates.
 *
 * Fields added since schema 1 are optional on the wire so existing files still decode.
 * The iOS payloads use a separate format.
 */
object WidgetSnapshotCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeTrail(snapshot: SharedTrailSnapshot): String = json.encodeToString(snapshot.toWire())

    fun decodeTrail(raw: String): SharedTrailSnapshot? = runCatching {
        json.decodeFromString<TrailSnapshotWire>(raw).toModel()
    }.getOrNull()

    fun encodeRecording(snapshot: SharedRecordingSnapshot): String = json.encodeToString(snapshot.toWire())

    fun decodeRecording(raw: String): SharedRecordingSnapshot? = runCatching {
        json.decodeFromString<RecordingSnapshotWire>(raw).toModel()
    }.getOrNull()

    fun encodeWeather(reading: SharedWeatherReading): String = json.encodeToString(reading.toWire())

    fun decodeWeather(raw: String): SharedWeatherReading? = runCatching {
        json.decodeFromString<WeatherReadingWire>(raw).toModel()
    }.getOrNull()
}

private const val SUBJECT_HIKER = "hiker"
private const val SUBJECT_TRAIL = "trail"
private const val SUBJECT_PLACE = "place"

private fun SharedTrailSnapshot.toWire(): TrailSnapshotWire = TrailSnapshotWire(
    schemaVersion = schemaVersion,
    hikeId = hikeId.value,
    title = title,
    tintHex = tintHex,
    totalDistanceMeters = totalDistanceMeters,
    polyline = polyline.map { CoordWire(it.latitude, it.longitude) },
    polylineDistancesMeters = polylineDistancesMeters,
    routeRevision = routeRevision,
    pauseIndices = pauseIndices,
    elevationLowMeters = elevationLowMeters,
    elevationHighMeters = elevationHighMeters,
    elevationGainMeters = elevationGainMeters,
    elevationLossMeters = elevationLossMeters,
    elevationProfileMeters = elevationProfileMeters,
    elevationProfilePauseIndices = elevationProfilePauseIndices,
    liveFix = liveFix?.let {
        LiveFixWire(
            coordinate = CoordWire(it.coordinate.latitude, it.coordinate.longitude),
            distanceAlongRouteMeters = it.distanceAlongRouteMeters,
            offRouteMeters = it.offRouteMeters,
            timestampEpochMillis = it.timestampEpochMillis,
            elevationMeters = it.elevationMeters
        )
    },
    walk = walk?.let {
        WalkWire(
            state = it.state.storageKey,
            coveredFraction = it.coveredFraction,
            furthestDistanceMeters = it.furthestDistanceMeters,
            activeSeconds = it.activeSeconds,
            startedAtEpochMillis = it.startedAtEpochMillis,
            secondsLeft = it.secondsLeft,
            metersLeft = it.metersLeft,
            ascentLeftMeters = it.ascentLeftMeters,
            direction = it.direction?.storedId
        )
    },
    updatedAtEpochMillis = updatedAtEpochMillis
)

private fun TrailSnapshotWire.hasValidScalars(): Boolean =
    schemaVersion == SharedTrailSnapshot.CURRENT_SCHEMA_VERSION &&
        hikeId.isNotBlank() &&
        totalDistanceMeters.isFinite() &&
        totalDistanceMeters >= 0.0 &&
        listOf(
            elevationLowMeters,
            elevationHighMeters,
            elevationGainMeters,
            elevationLossMeters
        ).all(::isFiniteOrNull) &&
        elevationProfileMeters.orEmpty().all(Double::isFinite)

private fun TrailSnapshotWire.toModel(): SharedTrailSnapshot? {
    val coords = polyline.toGeoCoordinatesOrNull()
    val resolvedFix = liveFix?.toModel()
    val resolvedWalk = walk?.toModel()
    val valid = hasValidScalars() &&
        (liveFix == null || resolvedFix != null) &&
        (walk == null || resolvedWalk != null)
    return if (valid && coords != null) {
        SharedTrailSnapshot(
            hikeId = HikeId(hikeId),
            title = title,
            tintHex = tintHex,
            totalDistanceMeters = totalDistanceMeters,
            polyline = coords,
            pauseIndices = pauseIndices.filter { it in 1 until coords.size }.distinct().sorted(),
            elevationLowMeters = elevationLowMeters,
            elevationHighMeters = elevationHighMeters,
            elevationGainMeters = elevationGainMeters,
            elevationLossMeters = elevationLossMeters,
            elevationProfileMeters = elevationProfileMeters,
            elevationProfilePauseIndices = elevationProfileMeters?.let { heights ->
                elevationProfilePauseIndices
                    ?.filter { it in 1 until heights.size }
                    ?.distinct()
                    ?.sorted()
                    ?.takeIf { it.isNotEmpty() }
            },
            liveFix = resolvedFix,
            walk = resolvedWalk,
            updatedAtEpochMillis = updatedAtEpochMillis,
            schemaVersion = schemaVersion,
            polylineDistancesMeters = polylineDistancesMeters?.takeIf { distances ->
                distances.size == coords.size &&
                    distances.all { it in 0.0..totalDistanceMeters } &&
                    distances.zipWithNext().all { (left, right) -> left <= right }
            },
            routeRevision = routeRevision
        )
    } else {
        null
    }
}

private fun SharedRecordingSnapshot.toWire(): RecordingSnapshotWire = RecordingSnapshotWire(
    schemaVersion = schemaVersion,
    sessionId = sessionId,
    startedAtEpochMillis = startedAtEpochMillis,
    distanceMeters = distanceMeters,
    pointCount = pointCount,
    polyline = polyline.map { CoordWire(it.latitude, it.longitude) },
    pauseIndices = pauseIndices,
    elevationGainMeters = elevationGainMeters,
    averageSpeedMps = averageSpeedMps,
    elapsedSeconds = elapsedSeconds,
    isCapturingFixes = isCapturingFixes,
    updatedAtEpochMillis = updatedAtEpochMillis
)

private fun RecordingSnapshotWire.toModel(): SharedRecordingSnapshot? {
    val coords = polyline.toGeoCoordinatesOrNull()
    val valid = schemaVersion == SharedRecordingSnapshot.CURRENT_SCHEMA_VERSION &&
        sessionId.isNotBlank() &&
        distanceMeters.isFinite() &&
        distanceMeters >= 0.0 &&
        pointCount >= 0 &&
        isFiniteOrNull(elevationGainMeters) &&
        isFiniteOrNull(averageSpeedMps) &&
        isFiniteOrNull(elapsedSeconds)
    return if (valid && coords != null) {
        SharedRecordingSnapshot(
            sessionId = sessionId,
            startedAtEpochMillis = startedAtEpochMillis,
            distanceMeters = distanceMeters,
            pointCount = pointCount,
            polyline = coords,
            pauseIndices = pauseIndices.filter { it in 1 until coords.size }.distinct().sorted(),
            elevationGainMeters = elevationGainMeters,
            averageSpeedMps = averageSpeedMps,
            elapsedSeconds = elapsedSeconds,
            isCapturingFixes = isCapturingFixes,
            updatedAtEpochMillis = updatedAtEpochMillis,
            schemaVersion = schemaVersion
        )
    } else {
        null
    }
}

private fun SharedWeatherReading.toWire(): WeatherReadingWire {
    val (kind, trailId) = when (val s = subject) {
        SharedWeatherReading.Subject.Hiker -> SUBJECT_HIKER to null
        is SharedWeatherReading.Subject.Trail -> SUBJECT_TRAIL to s.hikeId.value
        SharedWeatherReading.Subject.Place -> SUBJECT_PLACE to null
    }
    return WeatherReadingWire(
        schemaVersion = schemaVersion,
        temperatureCelsius = temperatureCelsius,
        capturedAtEpochMillis = capturedAtEpochMillis,
        subjectKind = kind,
        trailHikeId = trailId
    )
}

private fun WeatherReadingWire.toModel(): SharedWeatherReading? {
    val subject = if (schemaVersion == SharedWeatherReading.CURRENT_SCHEMA_VERSION) {
        when (subjectKind) {
            SUBJECT_HIKER -> SharedWeatherReading.Subject.Hiker
            SUBJECT_PLACE -> SharedWeatherReading.Subject.Place
            SUBJECT_TRAIL -> trailHikeId?.takeIf(String::isNotBlank)?.let {
                SharedWeatherReading.Subject.Trail(HikeId(it))
            }
            else -> null
        }
    } else {
        null
    }
    return subject?.let {
        SharedWeatherReading.create(
            temperatureCelsius = temperatureCelsius,
            capturedAtEpochMillis = capturedAtEpochMillis,
            subject = it
        )
    }
}

private fun List<CoordWire>.toGeoCoordinatesOrNull(): List<GeoCoordinate>? {
    val out = ArrayList<GeoCoordinate>(size)
    for (item in this) {
        val coord = item.toModel() ?: return null
        out.add(coord)
    }
    return out
}

private fun CoordWire.toModel(): GeoCoordinate? = if (latitude.isFinite() && longitude.isFinite()) {
    GeoCoordinate(latitude = latitude, longitude = longitude)
} else {
    null
}

private fun LiveFixWire.toModel(): SharedTrailSnapshot.LiveFix? {
    val coord = coordinate.toModel()
    val valid = distanceAlongRouteMeters.isFinite() &&
        offRouteMeters.isFinite() &&
        isFiniteOrNull(elevationMeters)
    return if (valid && coord != null) {
        SharedTrailSnapshot.LiveFix(
            coordinate = coord,
            distanceAlongRouteMeters = distanceAlongRouteMeters,
            offRouteMeters = offRouteMeters,
            timestampEpochMillis = timestampEpochMillis,
            elevationMeters = elevationMeters
        )
    } else {
        null
    }
}

private fun WalkWire.toModel(): SharedTrailSnapshot.Walk? {
    val walkState = SharedTrailSnapshot.Walk.State.fromStorageKey(state)
    val valid = coveredFraction.isFinite() &&
        furthestDistanceMeters.isFinite() &&
        activeSeconds.isFinite() &&
        isFiniteOrNull(secondsLeft) &&
        isFiniteOrNull(metersLeft) &&
        isFiniteOrNull(ascentLeftMeters)
    return if (valid && walkState != null) {
        SharedTrailSnapshot.Walk(
            state = walkState,
            coveredFraction = coveredFraction,
            furthestDistanceMeters = furthestDistanceMeters,
            activeSeconds = activeSeconds,
            startedAtEpochMillis = startedAtEpochMillis,
            secondsLeft = secondsLeft,
            metersLeft = metersLeft,
            ascentLeftMeters = ascentLeftMeters,
            direction = TrailWalkDirection.fromStoredId(direction)
        )
    } else {
        null
    }
}

private fun isFiniteOrNull(value: Double?): Boolean = value == null || value.isFinite()

@Serializable
private data class CoordWire(@SerialName("lat") val latitude: Double, @SerialName("lon") val longitude: Double)

@Serializable
private data class LiveFixWire(
    val coordinate: CoordWire,
    val distanceAlongRouteMeters: Double,
    val offRouteMeters: Double,
    val timestampEpochMillis: Long,
    val elevationMeters: Double? = null
)

@Serializable
private data class WalkWire(
    val state: String,
    val coveredFraction: Double,
    val furthestDistanceMeters: Double,
    val activeSeconds: Double,
    val startedAtEpochMillis: Long,
    val secondsLeft: Double? = null,
    val metersLeft: Double? = null,
    val ascentLeftMeters: Double? = null,
    val direction: String? = null
)

@Serializable
private data class TrailSnapshotWire(
    val schemaVersion: Int,
    val hikeId: String,
    val title: String,
    val tintHex: String,
    val totalDistanceMeters: Double,
    val polyline: List<CoordWire>,
    val polylineDistancesMeters: List<Double>? = null,
    val routeRevision: String? = null,
    val pauseIndices: List<Int> = emptyList(),
    val elevationLowMeters: Double? = null,
    val elevationHighMeters: Double? = null,
    val elevationGainMeters: Double? = null,
    val elevationLossMeters: Double? = null,
    val elevationProfileMeters: List<Double>? = null,
    val elevationProfilePauseIndices: List<Int>? = null,
    val liveFix: LiveFixWire? = null,
    val walk: WalkWire? = null,
    val updatedAtEpochMillis: Long
)

@Serializable
private data class RecordingSnapshotWire(
    val schemaVersion: Int,
    val sessionId: String,
    val startedAtEpochMillis: Long,
    val distanceMeters: Double,
    val pointCount: Int,
    val polyline: List<CoordWire>,
    val pauseIndices: List<Int> = emptyList(),
    val elevationGainMeters: Double? = null,
    val averageSpeedMps: Double? = null,
    val elapsedSeconds: Double? = null,
    val isCapturingFixes: Boolean = true,
    val updatedAtEpochMillis: Long
)

@Serializable
private data class WeatherReadingWire(
    val schemaVersion: Int,
    val temperatureCelsius: Double,
    val capturedAtEpochMillis: Long,
    val subjectKind: String,
    val trailHikeId: String? = null
)
