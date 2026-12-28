package app.openhikes.core.data

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import java.lang.reflect.Proxy
import kotlin.reflect.KClass
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlatformHealthConnectGatewayTest {
    private val attempted = mutableListOf<KClass<*>>()
    private val grants = HealthConnectDataType.entries.toSet()
    private val hikeId = HikeId("hike-1")
    private var inserted = false

    @Test
    fun aRefusedDistanceDoesNotStopOtherRemovalsOrAcknowledgeTheDeletion() = runTest {
        val removed = mutableListOf<HealthConnectDataType>()
        val outcome = gateway().deleteHikeSession(hikeId, grants) { removed += it }
        assertThat(removed).containsExactly(HealthConnectDataType.EXERCISE, HealthConnectDataType.ELEVATION_GAINED)

        assertThat(attempted).containsExactly(
            ExerciseSessionRecord::class,
            DistanceRecord::class,
            ElevationGainedRecord::class
        )
        assertThat(outcome).isEqualTo(HealthConnectOutcome.REFUSED)
    }

    @Test
    fun aFailureStillCountsAfterARefusalAndASuccess() = runTest {
        val outcome = gateway(failExercise = true).deleteHikeSession(hikeId, grants)

        assertThat(attempted).hasSize(3)
        assertThat(outcome).isEqualTo(HealthConnectOutcome.FAILED)
    }

    @Test
    fun aRefusedStaleDistanceAfterInsertionLeavesTheEditForRetry() = runTest {
        val edited = HikeHealthSession(
            hikeId = hikeId,
            startedAtEpochMillis = 1_780_000_000_000L,
            endedAtEpochMillis = 1_780_003_600_000L,
            pauses = emptyList(),
            distanceMeters = 0.0,
            elevationGainMeters = null,
            route = emptyList()
        )

        val outcome = gateway().writeHikeSession(edited, 2L, grants)

        assertThat(inserted).isTrue()
        assertThat(attempted).containsExactly(DistanceRecord::class, ElevationGainedRecord::class)
        assertThat(outcome).isEqualTo(HealthConnectOutcome.FAILED)
    }

    private fun TestScope.gateway(failExercise: Boolean = false): PlatformHealthConnectGateway {
        val api = HealthConnectClient::class.java
        val client = Proxy.newProxyInstance(api.classLoader, arrayOf(api)) { _, method, args ->
            when (method.name) {
                "insertRecords" -> inserted = true
                "deleteRecords" -> {
                    val type = args.first() as KClass<*>
                    attempted += type
                    if (type == DistanceRecord::class) throw SecurityException("Distance grant withdrawn")
                    if (failExercise && type == ExerciseSessionRecord::class) error("Unavailable")
                }
                else -> error("Unexpected call: $method")
            }
            Unit
        } as HealthConnectClient
        return PlatformHealthConnectGateway(
            ApplicationProvider.getApplicationContext(),
            StandardTestDispatcher(testScheduler),
            client
        )
    }
}
