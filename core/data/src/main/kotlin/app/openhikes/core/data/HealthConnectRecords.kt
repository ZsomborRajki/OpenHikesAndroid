package app.openhikes.core.data

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseSegment
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId
import java.time.Instant
import java.time.ZoneId
import kotlin.reflect.KClass

/**
 * How a [HikeHealthSession] becomes Health Connect records, and the identity every one of them
 * carries.
 *
 * Each record's client record ID is derived from the hike's identifier, and Health Connect keeps one
 * record per client record ID, the one with the highest client record version. So a retry of a write
 * that never came back, or the replacement after a route edit, lands on the same records rather than
 * adding a second session, and a deletion finds them again without reading anything.
 */
internal object HealthConnectRecords {
    private const val MAX_LENGTH_METERS = 1_000_000.0
    private const val DISTANCE_SUFFIX = "distance"
    private const val ELEVATION_SUFFIX = "elevation-gained"

    /** Every write permission OpenHikes asks for, and nothing to read. */
    val requestedPermissions: Set<String> = HealthConnectDataType.entries.map(::writePermission).toSet()

    fun writePermission(type: HealthConnectDataType): String = when (type) {
        HealthConnectDataType.EXERCISE -> HealthPermission.getWritePermission(ExerciseSessionRecord::class)
        HealthConnectDataType.EXERCISE_ROUTE -> HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE
        HealthConnectDataType.DISTANCE -> HealthPermission.getWritePermission(DistanceRecord::class)
        HealthConnectDataType.ELEVATION_GAINED -> HealthPermission.getWritePermission(ElevationGainedRecord::class)
    }

    fun grantedTypes(grantedPermissions: Set<String>): Set<HealthConnectDataType> =
        HealthConnectDataType.entries.filter { writePermission(it) in grantedPermissions }.toSet()

    /** The client record ID of the [suffix] record a write for [hikeId] saves; the session has none. */
    fun clientId(hikeId: HikeId, suffix: String? = null): String =
        listOfNotNull("openhikes-hike-${hikeId.value}", suffix).joinToString("-")

    /**
     * The records [session] is written as, of the kinds [types] allows. Empty without
     * [HealthConnectDataType.EXERCISE], because a distance or climb with no session is no hike.
     */
    fun recordsFor(
        session: HikeHealthSession,
        version: Long,
        types: Set<HealthConnectDataType>,
        zone: ZoneId
    ): List<Record> {
        if (HealthConnectDataType.EXERCISE !in types) return emptyList()
        val start = Instant.ofEpochMilli(session.startedAtEpochMillis)
        val end = Instant.ofEpochMilli(session.endedAtEpochMillis)
        val startOffset = zone.rules.getOffset(start)
        val endOffset = zone.rules.getOffset(end)
        val records = ArrayList<Record>(3)
        records += ExerciseSessionRecord(
            startTime = start,
            startZoneOffset = startOffset,
            endTime = end,
            endZoneOffset = endOffset,
            metadata = metadata(clientId(session.hikeId), version),
            exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_HIKING,
            segments = session.pauses.map { pause ->
                ExerciseSegment(
                    startTime = Instant.ofEpochMilli(pause.startEpochMillis),
                    endTime = Instant.ofEpochMilli(pause.endEpochMillis),
                    segmentType = ExerciseSegment.EXERCISE_SEGMENT_TYPE_PAUSE
                )
            },
            exerciseRoute = exerciseRoute(session).takeIf { HealthConnectDataType.EXERCISE_ROUTE in types }
        )
        distanceMeters(session)?.takeIf { HealthConnectDataType.DISTANCE in types }?.let { meters ->
            records += DistanceRecord(
                startTime = start,
                startZoneOffset = startOffset,
                endTime = end,
                endZoneOffset = endOffset,
                distance = Length.meters(meters),
                metadata = metadata(clientId(session.hikeId, DISTANCE_SUFFIX), version)
            )
        }
        elevationGainMeters(session)?.takeIf { HealthConnectDataType.ELEVATION_GAINED in types }?.let { meters ->
            records += ElevationGainedRecord(
                startTime = start,
                startZoneOffset = startOffset,
                endTime = end,
                endZoneOffset = endOffset,
                elevation = Length.meters(meters),
                metadata = metadata(clientId(session.hikeId, ELEVATION_SUFFIX), version)
            )
        }
        return records
    }

    /**
     * The records an older write may have left that [session] no longer has, such as the climb of a
     * line an edit left without heights, so a replacement takes them out.
     */
    fun staleRecordsFor(
        session: HikeHealthSession,
        types: Set<HealthConnectDataType>
    ): List<Pair<KClass<out Record>, String>> = buildList {
        if (HealthConnectDataType.DISTANCE in types && distanceMeters(session) == null) {
            add(DistanceRecord::class to clientId(session.hikeId, DISTANCE_SUFFIX))
        }
        if (HealthConnectDataType.ELEVATION_GAINED in types && elevationGainMeters(session) == null) {
            add(ElevationGainedRecord::class to clientId(session.hikeId, ELEVATION_SUFFIX))
        }
    }

    /** Every record a write for [hikeId] may have saved, of the kinds [types] allows deleting. */
    fun allRecordsOf(hikeId: HikeId, types: Set<HealthConnectDataType>): List<Pair<KClass<out Record>, String>> =
        buildList {
            if (HealthConnectDataType.EXERCISE in types) add(ExerciseSessionRecord::class to clientId(hikeId))
            if (HealthConnectDataType.DISTANCE in types) add(DistanceRecord::class to clientId(hikeId, DISTANCE_SUFFIX))
            if (HealthConnectDataType.ELEVATION_GAINED in types) {
                add(ElevationGainedRecord::class to clientId(hikeId, ELEVATION_SUFFIX))
            }
        }

    private fun exerciseRoute(session: HikeHealthSession): ExerciseRoute? {
        if (session.route.isEmpty()) return null
        return ExerciseRoute(
            session.route.map { point ->
                ExerciseRoute.Location(
                    time = Instant.ofEpochMilli(point.epochMillis),
                    latitude = point.latitude,
                    longitude = point.longitude,
                    altitude = point.altitudeMeters?.let(Length::meters)
                )
            }
        )
    }

    private fun distanceMeters(session: HikeHealthSession): Double? =
        session.distanceMeters.takeIf { it > 0.0 && it <= MAX_LENGTH_METERS }

    private fun elevationGainMeters(session: HikeHealthSession): Double? =
        session.elevationGainMeters?.takeIf { it > 0.0 && it <= MAX_LENGTH_METERS }

    private fun metadata(clientRecordId: String, version: Long): Metadata = Metadata.activelyRecorded(
        device = Device(type = Device.TYPE_PHONE),
        clientRecordId = clientRecordId,
        clientRecordVersion = version
    )
}
