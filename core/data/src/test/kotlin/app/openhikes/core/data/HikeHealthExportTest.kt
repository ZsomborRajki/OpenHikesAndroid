package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteSteps
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeHealthExportTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private val applicationJob = SupervisorJob()
    private val gateway = FakeHealthConnectGateway()
    private val settings = FakeUserSettingsRepository()
    private val clock = TestClock()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        applicationJob.cancel()
        portableDb.close()
        localDb.close()
    }

    @Test
    fun offByDefaultARecordingIsSavedWithoutAskingHealthConnectAnything() = runTest {
        val (repository, export) = createRepository()

        recordHike(repository, HIKE)
        export.onAppForegrounded().join()

        assertThat(settings.currentSettings.savesHikesToHealthConnect).isFalse()
        assertThat(gateway.writeCount).isEqualTo(0)
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aRecordingFinishedWithTheSwitchOnIsWrittenAsOneHikingSession() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())

        val route = recordHike(repository, HIKE)
        awaitHealthConnect()

        val stored = gateway.sessions.value.getValue(HIKE)
        assertThat(stored.types).containsExactlyElementsIn(HealthConnectDataType.entries)
        assertThat(stored.session.startedAtEpochMillis).isEqualTo(route.first().timestampEpochMillis)
        assertThat(stored.session.endedAtEpochMillis).isEqualTo(route.last().timestampEpochMillis!! + STOP_AFTER_MILLIS)
        assertThat(stored.session.route.map { it.epochMillis }).isEqualTo(route.map { it.timestampEpochMillis })
        assertThat(stored.session.distanceMeters).isWithin(0.1).of(RouteGeometry.routeLengthMeters(route))
        assertThat(stored.session.elevationGainMeters).isEqualTo(CLIMB_METERS)
        assertThat(stored.session.pauses).hasSize(2)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()

        export.onAppForegrounded().join()
        assertThat(gateway.writeCount).isEqualTo(1)
    }

    /**
     * A launch whose library could not be opened keeps its hikes in a stand-in that is gone with
     * the process, so a session written from it could never be replaced or removed again.
     */
    @Test
    fun aLaunchOnTemporaryStorageFilesNothingAndWritesNothing() = runTest {
        val (repository, export) = createRepository(libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY })
        switchOn(grant = HealthConnectDataType.entries.toSet())

        recordHike(repository, HIKE)
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(0)
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aRefusedPermissionWritesNothingAndOwesNothing() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = emptySet())

        recordHike(repository, HIKE)
        awaitHealthConnect()

        assertThat(gateway.writeCount).isEqualTo(0)
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()

        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        export.onAppForegrounded().join()
        assertThat(gateway.sessions.value).isEmpty()
    }

    @Test
    fun aWriteThatFailsForAPassingReasonIsRetriedAtTheNextReturnToTheForeground() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        gateway.failNextWrites(HealthConnectOutcome.FAILED)

        recordHike(repository, HIKE)
        awaitHealthConnect()

        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(2)
        assertThat(gateway.sessions.value.keys).containsExactly(HIKE)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun aRouteEditAndItsRevertReplaceTheSessionRatherThanAddingASecond() = runTest {
        val (repository, _) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        val firstVersion = gateway.sessions.value.getValue(HIKE).version

        clock.advanceBy(Duration.ofMinutes(5))
        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[3]),
            replacing = route
        )!!
        assertThat(repository.applyRouteEdit(HIKE, route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))
        awaitHealthConnect()

        val replaced = gateway.sessions.value.getValue(HIKE)
        assertThat(gateway.sessions.value).hasSize(1)
        assertThat(replaced.version).isGreaterThan(firstVersion)
        assertThat(
            replaced.session.route.map {
                it.epochMillis
            }
        ).isEqualTo(edited.route.map { it.timestampEpochMillis })
        assertThat(replaced.session.distanceMeters).isWithin(1.0).of(edited.lengthMeters)

        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(repository.revertRouteEdit(HIKE, edited.route)).isEqualTo(RouteEditOutcome.Saved(route))
        awaitHealthConnect()

        val reverted = gateway.sessions.value.getValue(HIKE)
        assertThat(gateway.sessions.value).hasSize(1)
        assertThat(reverted.version).isGreaterThan(replaced.version)
        assertThat(reverted.session.route.map { it.epochMillis }).isEqualTo(route.map { it.timestampEpochMillis })
    }

    @Test
    fun revertingReverseAfterRestartRestoresTheRecordedSessionUnderItsOriginalId() = runTest {
        val (repository, _) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        val original = gateway.sessions.value.getValue(HIKE)

        val reversed = reverse(repository, HIKE, route)
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)?.isOwed).isFalse()

        val (restarted, export) = createRepository()
        export.onAppForegrounded().join()
        assertThat(gateway.deleteCount).isEqualTo(1)
        assertThat(restarted.revertRouteEdit(HIKE, reversed)).isEqualTo(RouteEditOutcome.Saved(route))
        awaitHealthConnect()

        assertThat(gateway.sessions.value.keys).containsExactly(HIKE)
        val restored = gateway.sessions.value.getValue(HIKE)
        assertThat(restored.version).isGreaterThan(original.version)
        assertThat(restored.session.route).isEqualTo(original.session.route)
        assertThat(restored.types).isEqualTo(original.types)
        assertThat(exportDao().getByHikeId(HIKE.value)?.isOwed).isFalse()
    }

    @Test
    fun reverseWaitsForOutstandingMetricsAndDeletingTheReversedHikeForgetsItsLink() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        reverse(repository, HIKE, route)
        assertThat(exportDao().getByHikeId(HIKE.value)?.isOwed).isTrue()

        gateway.grantedTypes = setOf(HealthConnectDataType.DISTANCE, HealthConnectDataType.ELEVATION_GAINED)
        export.onAppForegrounded().join()
        assertThat(gateway.lastDeleteTypes).isEqualTo(gateway.grantedTypes)
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)?.isOwed).isFalse()

        settings.setSavesHikesToHealthConnect(false)
        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
        assertThat(gateway.deleteCount).isEqualTo(2)
    }

    @Test
    fun anEditMadeWithTheSwitchOffWaitsForTheSwitchAndThenReplacesTheSession() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE)
        awaitHealthConnect()
        settings.setSavesHikesToHealthConnect(false)

        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[3]),
            replacing = route
        )!!
        repository.applyRouteEdit(HIKE, route, edited)
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        settings.setSavesHikesToHealthConnect(true)
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(2)
        assertThat(gateway.sessions.value.getValue(HIKE).session.route.map { it.epochMillis })
            .isEqualTo(edited.route.map { it.timestampEpochMillis })
    }

    @Test
    fun deletingTheHikeRemovesItsSessionEvenWithTheSwitchOff() = runTest {
        val (repository, _) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        recordHike(repository, OTHER_HIKE)
        awaitHealthConnect()
        settings.setSavesHikesToHealthConnect(false)

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()

        assertThat(gateway.sessions.value.keys).containsExactly(OTHER_HIKE)
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aRemovalRefusedAfterTheGrantCheckStaysOwedUntilAccessReturns() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.failNextDeletes(HealthConnectOutcome.REFUSED)

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = emptySet()
        export.onAppForegrounded().join()
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        export.onAppForegrounded().join()
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aRemovalThatFailsIsRetriedAtTheNextReturnToTheForeground() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        awaitHealthConnect()
        gateway.failNextDeletes(HealthConnectOutcome.FAILED)

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()

        assertThat(gateway.sessions.value.keys).containsExactly(HIKE)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        export.onAppForegrounded().join()

        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aReturnToTheForegroundDuringADeletionLeavesTheSessionForTheDeletionToRemove() = runTest {
        val (repository, export, library) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        recordHike(repository, HIKE)
        awaitHealthConnect()

        // The foreground pass runs between the filing and the deletion's commit: it must not write
        // the hike as it still is and settle the version filed for its deletion.
        export.fileChange(
            hikeId = HIKE,
            change = {
                export.onAppForegrounded().join()
                library.deleteHike(HIKE)
            },
            committed = { it.isSuccess }
        )
        awaitHealthConnect()

        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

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
    fun anImportedHikeNeverReachesHealthConnectEvenWhenEdited() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val imported = repository.importGpxBytes(
            TestFixtures.thumseeLoopFastGpxBytes(),
            "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = imported.importedHikes.first().id
        val line = repository.observeHike(hikeId).first()!!.route
        val distances = RouteTrim.distances(line)
        val edited = EditedLine.build(
            whole = line,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..(distances.last() * 0.5)),
            replacing = line
        )!!

        val reversed = reverse(repository, hikeId, line)
        assertThat(repository.revertRouteEdit(hikeId, reversed)).isEqualTo(RouteEditOutcome.Saved(line))
        awaitHealthConnect()
        assertThat(exportDao().getByHikeId(hikeId.value)).isNull()

        repository.applyRouteEdit(hikeId, line, edited)
        repository.deleteHike(hikeId).getOrThrow()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(0)
        assertThat(gateway.deleteCount).isEqualTo(0)
    }

    @Test
    fun heightsFilledInFromMapDataReplaceTheSessionWithTheirAltitudesAndClimb() = runTest {
        val (repository, _) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()
        val first = gateway.sessions.value.getValue(HIKE)
        assertThat(first.session.route.map { it.altitudeMeters }.toSet()).containsExactly(null)
        assertThat(first.session.elevationGainMeters).isNull()

        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(repository.fillHikeElevation(HIKE, heightsFor(route)).getOrThrow()).isTrue()
        awaitHealthConnect()

        val filled = gateway.sessions.value.getValue(HIKE)
        val climb = repository.observeLocalState(HIKE).first()!!.climbMeters
        assertThat(gateway.sessions.value).hasSize(1)
        assertThat(filled.version).isGreaterThan(first.version)
        assertThat(filled.session.route.map { it.altitudeMeters }).isEqualTo(HEIGHTS)
        assertThat(climb).isGreaterThan(0.0)
        assertThat(filled.session.elevationGainMeters).isEqualTo(climb)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun aFillThatChangesNothingWritesNothingAndOwesNothing() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()
        assertThat(repository.fillHikeElevation(HIKE, heightsFor(route)).getOrThrow()).isTrue()
        awaitHealthConnect()
        val written = gateway.writeCount

        // The line has heights now, so a second answer for it changes nothing.
        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(repository.fillHikeElevation(HIKE, heightsFor(route)).getOrThrow()).isFalse()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(written)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun heightsFilledWithTheSwitchOffWaitForTheSwitch() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()
        settings.setSavesHikesToHealthConnect(false)

        repository.fillHikeElevation(HIKE, heightsFor(route)).getOrThrow()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        settings.setSavesHikesToHealthConnect(true)
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(2)
        assertThat(gateway.sessions.value.getValue(HIKE).session.route.map { it.altitudeMeters }).isEqualTo(HEIGHTS)
    }

    @Test
    fun heightsFilledJustBeforeTheProcessEndsAreWrittenAtTheNextStart() = runTest {
        val (repository, _) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()

        // The process ends once the heights are saved, before Health Connect hears of them.
        applicationJob.cancel()
        repository.fillHikeElevation(HIKE, heightsFor(route)).getOrThrow()
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        val (_, restarted) = createRepository(SupervisorJob())
        restarted.onAppForegrounded().join()

        assertThat(gateway.sessions.value.getValue(HIKE).session.route.map { it.altitudeMeters }).isEqualTo(HEIGHTS)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun aDeletionMadeWhileHeightsAreFilledRemovesTheSessionWithoutWaitingForTheForeground() = runTest {
        val (repository, export, library) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()

        // Filed as the repository files a fill: the deletion lands while it is under way, so the
        // deletion's own turn finds the hike changing and leaves it, and the fill finds no hike.
        val filled = export.fileChange(
            hikeId = HIKE,
            change = {
                repository.deleteHike(HIKE).getOrThrow()
                awaitHealthConnect()
                library.fillHikeElevation(HIKE, heightsFor(route))
            },
            committed = { it.getOrNull() != false },
            unchanged = { it.getOrNull() == false }
        )
        awaitHealthConnect()

        assertThat(filled.getOrThrow()).isFalse()
        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun heightsSavedByAFillCancelledBeforeItAnswersAreWrittenWithoutWaitingForTheForeground() = runTest {
        val (repository, export, library) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val route = recordHike(repository, HIKE, withHeights = false)
        awaitHealthConnect()

        // The hike's screen moves on once the heights are saved, before the fill answers.
        launch {
            export.fileChange<Result<Boolean>>(
                hikeId = HIKE,
                change = {
                    library.fillHikeElevation(HIKE, heightsFor(route)).also {
                        currentCoroutineContext().cancel()
                        currentCoroutineContext().ensureActive()
                    }
                },
                committed = { it.getOrNull() != false },
                unchanged = { it.getOrNull() == false }
            )
        }.join()
        awaitHealthConnect()

        assertThat(gateway.sessions.value.getValue(HIKE).session.route.map { it.altitudeMeters }).isEqualTo(HEIGHTS)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()
    }

    @Test
    fun heightsFilledOnADrawnTrailNeverReachHealthConnect() = runTest {
        val (repository, export) = createRepository()
        switchOn(grant = HealthConnectDataType.entries.toSet())
        val line = List(3) { index -> RouteCoordinate(47.71 + index * 0.002, 12.83) }
        val drawn = repository.saveDrawnTrail(
            title = "Ridge Path",
            distanceMeters = RouteGeometry.routeLengthMeters(line),
            route = line,
            madeOnEpochMillis = clock.nowEpochMillis()
        ).getOrThrow()
        val samples = RouteHeightSamples(
            routePointCount = line.size,
            indexes = line.indices.toList(),
            coordinates = line,
            heights = listOf(500.0, 550.0, 600.0),
            routeRevision = TrailWalkRecord.routeRevision(line)
        )

        assertThat(repository.fillHikeElevation(drawn.id, samples).getOrThrow()).isTrue()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(0)
        assertThat(exportDao().getByHikeId(drawn.id.value)).isNull()
    }

    private suspend fun reverse(
        repository: HikeRepository,
        hikeId: HikeId,
        route: List<RouteCoordinate>
    ): List<RouteCoordinate> {
        val steps = listOf(RouteStep.Reverse)
        val applied = RouteSteps.applying(steps, route)
        val edit = EditedLine.build(
            whole = applied.route,
            distances = RouteTrim.distances(applied.route),
            cuts = EditedLine.Cuts(),
            replacing = route,
            steps = EditedLine.Steps(
                made = steps,
                moving = setOf(RouteTrimHandle.START, RouteTrimHandle.END),
                recordedSeconds = applied.recordedSeconds,
                clockedRoute = applied.clockedRoute
            )
        )!!
        assertThat(repository.applyRouteEdit(hikeId, route, edit)).isEqualTo(RouteEditOutcome.Saved(edit.route))
        awaitHealthConnect()
        return edit.route
    }

    private suspend fun switchOn(grant: Set<HealthConnectDataType>) {
        settings.setSavesHikesToHealthConnect(true)
        gateway.grantedTypes = grant
    }

    /** Waits for every write or removal the repository handed to the application scope. */
    private suspend fun awaitHealthConnect() {
        while (true) {
            val running = applicationJob.children.toList()
            if (running.isEmpty()) return
            running.joinAll()
        }
    }

    private fun exportDao() = localDb.healthConnectExportDao()

    private suspend fun recordHike(
        repository: HikeRepository,
        hikeId: HikeId,
        withHeights: Boolean = true
    ): List<RouteCoordinate> = recordTestHike(repository, hikeId, clock.nowEpochMillis(), withHeights)

    private fun TestScope.createRepository(
        applicationJob: CompletableJob = this@HikeHealthExportTest.applicationJob,
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ): Wiring {
        val dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
        val library = createTestLibrary(portableDb, localDb, clock, dispatcher)
        val export = HealthConnectHikeExport(
            gateway = gateway,
            exportDao = exportDao(),
            hikes = library,
            userSettingsRepository = settings,
            clock = clock,
            applicationScope = CoroutineScope(applicationJob + dispatcher),
            ioDispatcher = dispatcher,
            libraryStorage = libraryStorage
        )
        return Wiring(HealthConnectAwareHikeRepository(library, export), export, library)
    }
}

private val OTHER_HIKE = HikeId("other-recorded-hike")

/** Map heights for every point of a recorded [route], as the hike's screen asks for them. */
private fun heightsFor(route: List<RouteCoordinate>) = RouteHeightSamples(
    routePointCount = route.size,
    indexes = route.indices.toList(),
    coordinates = route,
    heights = HEIGHTS,
    routeRevision = TrailWalkRecord.routeRevision(route)
)
