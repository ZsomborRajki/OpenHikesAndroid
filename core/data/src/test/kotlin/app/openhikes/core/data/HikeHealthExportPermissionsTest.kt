package app.openhikes.core.data

import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
internal class HikeHealthExportPermissionsTest : HikeHealthExportFixture() {
    @Test
    fun metricsAreRemovedWhileExerciseIsWithheldAndTheSessionGoesWhenAccessReturns() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE, HealthConnectDataType.ELEVATION_GAINED)

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()

        assertThat(gateway.sessions.value.getValue(HIKE).types)
            .containsExactly(HealthConnectDataType.EXERCISE, HealthConnectDataType.EXERCISE_ROUTE)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE_ROUTE)
        export.onAppForegrounded().join()
        assertThat(gateway.deleteCount).isEqualTo(1)

        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        export.onAppForegrounded().join()
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aTrimCatchesUpOnlyPreviouslyExportedMetricsAsTheirGrantsReturn() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        val edit = trimmedEdit(route)
        repository.applyRouteEdit(HIKE, route, edit)
        awaitHealthConnect()
        assertThat(gateway.lastWriteTypes).containsExactly(HealthConnectDataType.EXERCISE)
        val partial = gateway.sessions.value.getValue(HIKE)
        assertThat(partial.session.distanceMeters).isGreaterThan(edit.lengthMeters)
        export.onAppForegrounded().join()
        assertThat(gateway.writeCount).isEqualTo(2)

        val (_, restarted) = createRepository()
        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE)
        restarted.onAppForegrounded().join()
        assertThat(gateway.lastWriteTypes).containsExactly(HealthConnectDataType.DISTANCE)
        val distance = gateway.sessions.value.getValue(HIKE)
        assertThat(distance.version).isEqualTo(partial.version)
        assertThat(distance.session.distanceMeters).isWithin(1.0).of(edit.lengthMeters)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        restarted.onAppForegrounded().join()
        assertThat(gateway.lastWriteTypes).containsExactly(HealthConnectDataType.ELEVATION_GAINED)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
        assertThat(gateway.permissionRequestCount).isEqualTo(0)
    }

    @Test
    fun previouslyWrittenMetricsCanGoAheadOfExerciseWithoutBeingSentTwice() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE, HealthConnectDataType.ELEVATION_GAINED)
        val edit = trimmedEdit(route)
        val flat = edit.copy(route = edit.route.map { it.copy(elevationMeters = 500.0) })
        repository.applyRouteEdit(HIKE, route, flat)
        awaitHealthConnect()

        assertThat(gateway.lastWriteTypes).containsExactly(HealthConnectDataType.DISTANCE)
        assertThat(gateway.lastDeleteTypes).containsExactly(HealthConnectDataType.ELEVATION_GAINED)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()
        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        export.onAppForegrounded().join()
        assertThat(gateway.lastWriteTypes).containsExactly(HealthConnectDataType.EXERCISE)
        assertThat(gateway.writeCount).isEqualTo(3)
        assertThat(gateway.deleteCount).isEqualTo(1)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun anUnconfirmedFirstWriteCannotAuthorizeAStandaloneMetric() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        gateway.failNextWrites(HealthConnectOutcome.FAILED)
        recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE)
        export.onAppForegrounded().join()
        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()
    }

    @Test
    fun aClimbLostInAnEditIsRemovedWhenItsGrantReturns() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes -= HealthConnectDataType.ELEVATION_GAINED
        val edit = trimmedEdit(route)
        val flat = edit.copy(route = edit.route.map { it.copy(elevationMeters = 500.0) })
        repository.applyRouteEdit(HIKE, route, flat)
        awaitHealthConnect()
        assertThat(gateway.deleteCount).isEqualTo(0)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = setOf(HealthConnectDataType.ELEVATION_GAINED)
        gateway.failNextDeletes(HealthConnectOutcome.REFUSED)
        export.onAppForegrounded().join()
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()
        export.onAppForegrounded().join()
        assertThat(gateway.lastDeleteTypes).containsExactly(HealthConnectDataType.ELEVATION_GAINED)
        assertThat(gateway.sessions.value.getValue(HIKE).types).doesNotContain(HealthConnectDataType.ELEVATION_GAINED)
        assertThat(gateway.writeCount).isEqualTo(2)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun aNeverGrantedDistanceAndAnAbsentClimbNeedNoCatchUpOrDeletion() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet() - HealthConnectDataType.DISTANCE)
        recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()
        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        export.onAppForegrounded().join()
        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(gateway.deleteCount).isEqualTo(0)

        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        assertThat(gateway.lastDeleteTypes).containsExactly(HealthConnectDataType.EXERCISE)
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aFailedWriteMayHaveLandedAndItsDeletionFinishesAcrossDisjointGrants() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        gateway.failNextWrites(HealthConnectOutcome.FAILED)
        recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        export.onAppForegrounded().join()
        assertThat(gateway.deleteCount).isEqualTo(1)

        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE, HealthConnectDataType.ELEVATION_GAINED)
        export.onAppForegrounded().join()
        assertThat(gateway.lastDeleteTypes).isEqualTo(gateway.grantedTypes)
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aMissingRouteGrantDoesNotKeepACompletedDeletionPending() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet() - HealthConnectDataType.EXERCISE_ROUTE)
        recordHike(repository, HIKE)
        awaitHealthConnect()

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
        assertThat(gateway.deleteCount).isEqualTo(1)
    }

    @Test
    fun aDeletionWhileAPermissionIsWithdrawnStaysOwedUntilEveryRecordCanGo() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()

        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        export.onAppForegrounded().join()

        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
        assertThat(gateway.deleteCount).isEqualTo(2)
    }

    @Test
    fun aRevertFiledDuringRemovalCannotSendMetricsForADeletedSession() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        awaitHealthConnect()
        val dao = exportDao()
        dao.fileOwed(HIKE.value, clock.nowEpochMillis())
        val removal = object : HealthConnectGateway by gateway {
            override suspend fun deleteHikeSession(
                hikeId: HikeId,
                types: Set<HealthConnectDataType>,
                onRemoved: suspend (HealthConnectDataType) -> Unit
            ): HealthConnectOutcome {
                // Revert has restored the original hike before Reverse's removal is acknowledged.
                dao.fileOwed(hikeId.value, clock.nowEpochMillis())
                return gateway.deleteHikeSession(hikeId, types, onRemoved)
            }
        }
        val progress = HealthRecordProgress(checkNotNull(dao.getByHikeId(HIKE.value)), dao, removal)
        progress.remove(progress.possible)
        assertThat(gateway.sessions.value).isEmpty()

        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE)
        export.onAppForegrounded().join()
        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(dao.getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        export.onAppForegrounded().join()
        assertThat(gateway.sessions.value.getValue(HIKE).types).isEqualTo(gateway.grantedTypes)
        assertThat(dao.getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }
}
