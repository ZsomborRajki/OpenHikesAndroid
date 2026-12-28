package app.openhikes.core.data

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSegment
import androidx.health.connect.client.records.ExerciseSessionRecord
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HealthRoutePoint
import app.openhikes.core.model.HealthSessionPause
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneId
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HealthConnectRecordsTest {
    @Test
    fun writesOneHikingSessionWithItsPausesRouteDistanceAndClimbKeyedByTheHike() {
        val records = HealthConnectRecords.recordsFor(SESSION, version = 7L, types = ALL, zone = ZURICH)

        val exercise = records.filterIsInstance<ExerciseSessionRecord>().single()
        assertThat(exercise.exerciseType).isEqualTo(ExerciseSessionRecord.EXERCISE_TYPE_HIKING)
        assertThat(exercise.startTime).isEqualTo(Instant.ofEpochMilli(START))
        assertThat(exercise.endTime).isEqualTo(Instant.ofEpochMilli(END))
        assertThat(exercise.startZoneOffset).isEqualTo(ZURICH.rules.getOffset(Instant.ofEpochMilli(START)))
        assertThat(exercise.title).isNull()
        assertThat(exercise.metadata.clientRecordId).isEqualTo("openhikes-hike-hike-1")
        assertThat(exercise.metadata.clientRecordVersion).isEqualTo(7L)
        assertThat(exercise.segments.map { it.segmentType })
            .containsExactly(ExerciseSegment.EXERCISE_SEGMENT_TYPE_PAUSE)
        val route = (exercise.exerciseRouteResult as ExerciseRouteResult.Data).exerciseRoute.route
        assertThat(route.map { it.time.toEpochMilli() }).containsExactly(START, START + 60_000L, END - 1).inOrder()
        assertThat(route.first().altitude?.inMeters).isEqualTo(500.0)

        val distance = records.filterIsInstance<DistanceRecord>().single()
        assertThat(distance.distance.inMeters).isEqualTo(1_234.0)
        assertThat(distance.metadata.clientRecordId).isEqualTo("openhikes-hike-hike-1-distance")
        val climb = records.filterIsInstance<ElevationGainedRecord>().single()
        assertThat(climb.elevation.inMeters).isEqualTo(56.0)
        assertThat(climb.metadata.clientRecordVersion).isEqualTo(7L)
    }

    @Test
    fun writesOnlyWhatTheHikerAllowsAndNothingWithoutExercise() {
        val sessionOnly = HealthConnectRecords.recordsFor(
            SESSION,
            version = 1L,
            types = setOf(HealthConnectDataType.EXERCISE),
            zone = ZURICH
        )
        val exercise = sessionOnly.single() as ExerciseSessionRecord
        assertThat(exercise.exerciseRouteResult).isInstanceOf(ExerciseRouteResult.NoData::class.java)

        val withoutExercise = HealthConnectRecords.recordsFor(
            SESSION,
            version = 1L,
            types = ALL - HealthConnectDataType.EXERCISE,
            zone = ZURICH
        )
        assertThat(withoutExercise).isEmpty()
    }

    @Test
    fun aDelayedMetricUsesTheSameClientIdAndTheEditVersionWithoutResendingTheSession() {
        val records = HealthConnectRecords.metricsFor(SESSION, 8L, setOf(HealthConnectDataType.DISTANCE), ZURICH)
        val distance = records.single() as DistanceRecord
        assertThat(distance.metadata.clientRecordId).isEqualTo("openhikes-hike-hike-1-distance")
        assertThat(distance.metadata.clientRecordVersion).isEqualTo(8L)
        assertThat(distance.distance.inMeters).isEqualTo(SESSION.distanceMeters)
    }

    @Test
    fun aLineThatLostItsClimbHasTheOlderClimbTakenOut() {
        val flat = SESSION.copy(elevationGainMeters = null)

        assertThat(HealthConnectRecords.recordsFor(flat, 2L, ALL, ZURICH).filterIsInstance<ElevationGainedRecord>())
            .isEmpty()
        val stale = HealthConnectRecords.availableRecords(SESSION) - HealthConnectRecords.availableRecords(flat)
        assertThat(stale.mapNotNull { HealthConnectRecords.deletionTarget(SESSION.hikeId, it) })
            .containsExactly(ElevationGainedRecord::class to "openhikes-hike-hike-1-elevation-gained")
    }

    @Test
    fun asksForWritePermissionsOnlyAndReadsBackWhichAreGranted() {
        assertThat(HealthConnectRecords.requestedPermissions).containsExactly(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE,
            HealthPermission.getWritePermission(DistanceRecord::class),
            HealthPermission.getWritePermission(ElevationGainedRecord::class)
        )
        assertThat(HealthConnectRecords.requestedPermissions.none { "READ" in it }).isTrue()
        assertThat(
            HealthConnectRecords.grantedTypes(
                setOf(HealthPermission.getWritePermission(ExerciseSessionRecord::class), "unrelated")
            )
        ).containsExactly(HealthConnectDataType.EXERCISE)
        assertThat(ALL.mapNotNull { HealthConnectRecords.deletionTarget(SESSION.hikeId, it)?.second }).containsExactly(
            "openhikes-hike-hike-1",
            "openhikes-hike-hike-1-distance",
            "openhikes-hike-hike-1-elevation-gained"
        )
    }

    private companion object {
        const val START = 1_780_000_000_000L
        const val END = START + 3_600_000L
        val ALL = HealthConnectDataType.entries.toSet()
        val ZURICH: ZoneId = ZoneId.of("Europe/Zurich")
        val SESSION = HikeHealthSession(
            hikeId = HikeId("hike-1"),
            startedAtEpochMillis = START,
            endedAtEpochMillis = END,
            pauses = listOf(HealthSessionPause(START + 60_000L, START + 1_200_000L)),
            distanceMeters = 1_234.0,
            elevationGainMeters = 56.0,
            route = listOf(
                HealthRoutePoint(START, 47.0, 12.0, 500.0),
                HealthRoutePoint(START + 60_000L, 47.001, 12.0, 510.0),
                HealthRoutePoint(END - 1, 47.002, 12.0, null)
            )
        )
    }
}
