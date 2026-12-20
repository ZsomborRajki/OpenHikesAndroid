package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HealthConnectExportDao
import app.openhikes.core.database.entity.HealthConnectExportEntity
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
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

/**
 * A caller cancelled while its edit or deletion is filed with the Health Connect export: whatever
 * the cancellation interrupts, the hike's later changes still reach Health Connect on the same
 * export, and a change running alongside is never settled before it is done.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeHealthExportCancellationTest {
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
    fun aCancelledEditDuringLookupDoesNotBlockSubsequentDeletion() = runTest {
        val dao = SuspendingHealthConnectExportDao(exportDao())
        val (repository, export) = createRepository(dao)
        switchOn()
        val route = recordHike(repository)
        awaitHealthConnect()

        val entered = CompletableDeferred<Unit>()
        dao.onGetByHikeId = {
            entered.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val cancelledEdit = launch { repository.applyRouteEdit(HIKE, route, trimmedEdit(route)) }
        entered.await()
        cancelledEdit.cancelAndJoin()
        awaitHealthConnect()

        assertThat(repository.observeHike(HIKE).first()!!.route).isEqualTo(route)

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aCancelledEditBeforeFilingCommitsDoesNotBlockSubsequentEditOrDeletion() = runTest {
        val dao = SuspendingHealthConnectExportDao(exportDao())
        val (repository, export) = createRepository(dao)
        switchOn()
        val route = recordHike(repository)
        awaitHealthConnect()

        val edited = trimmedEdit(route)
        val entered = CompletableDeferred<Unit>()
        dao.beforeFileOwed = {
            entered.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val cancelledEdit = launch { repository.applyRouteEdit(HIKE, route, edited) }
        entered.await()
        cancelledEdit.cancelAndJoin()
        awaitHealthConnect()

        assertThat(repository.observeHike(HIKE).first()!!.route).isEqualTo(route)

        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(repository.applyRouteEdit(HIKE, route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))
        awaitHealthConnect()
        export.onAppForegrounded().join()

        val settled = exportDao().getByHikeId(HIKE.value)!!
        val stored = gateway.sessions.value.getValue(HIKE)
        assertThat(settled.isOwed).isFalse()
        assertThat(stored.version).isEqualTo(settled.version)
        assertThat(stored.session.route.map { it.epochMillis }).isEqualTo(edited.route.map { it.timestampEpochMillis })

        repository.deleteHike(HIKE).getOrThrow()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.sessions.value).isEmpty()
        assertThat(exportDao().getByHikeId(HIKE.value)).isNull()
    }

    @Test
    fun aFilingThatCommittedBeforeCancellationIsSettledAndDoesNotBlockSubsequentEdit() = runTest {
        val dao = SuspendingHealthConnectExportDao(exportDao())
        val (repository, export) = createRepository(dao)
        switchOn()
        val route = recordHike(repository)
        awaitHealthConnect()

        val edited = trimmedEdit(route)
        val lostReplyVersion = CompletableDeferred<Long>()
        dao.afterFileOwed = { _, version ->
            lostReplyVersion.complete(version)
            CompletableDeferred<Unit>().await()
        }
        val cancelledEdit = launch { repository.applyRouteEdit(HIKE, route, edited) }
        val committedVersion = lostReplyVersion.await()
        cancelledEdit.cancelAndJoin()
        awaitHealthConnect()

        assertThat(repository.observeHike(HIKE).first()!!.route).isEqualTo(route)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()

        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(repository.applyRouteEdit(HIKE, route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))
        awaitHealthConnect()
        export.onAppForegrounded().join()

        val newest = exportDao().getByHikeId(HIKE.value)!!
        val stored = gateway.sessions.value.getValue(HIKE)
        assertThat(newest.version).isGreaterThan(committedVersion)
        assertThat(newest.isOwed).isFalse()
        assertThat(stored.version).isEqualTo(newest.version)
        assertThat(stored.session.route.map { it.epochMillis }).isEqualTo(edited.route.map { it.timestampEpochMillis })
    }

    @Test
    fun aCancelledSetupDuringAnOverlappingChangeDoesNotSettleThatChangeEarly() = runTest {
        val dao = SuspendingHealthConnectExportDao(exportDao())
        val (repository, export, library) = createRepository(dao)
        switchOn()
        val route = recordHike(repository)
        awaitHealthConnect()

        val edited = trimmedEdit(route)
        val realChangeEntered = CompletableDeferred<Unit>()
        val allowRealChange = CompletableDeferred<Unit>()
        val realEdit = launch {
            export.fileChange<RouteEditOutcome>(
                hikeId = HIKE,
                change = {
                    realChangeEntered.complete(Unit)
                    allowRealChange.await()
                    library.applyRouteEdit(HIKE, route, edited)
                },
                committed = { it is RouteEditOutcome.Saved }
            )
        }
        realChangeEntered.await()

        val cancelledVersion = CompletableDeferred<Long>()
        dao.afterFileOwed = { _, version ->
            cancelledVersion.complete(version)
            CompletableDeferred<Unit>().await()
        }
        val cancelledEdit = launch { repository.applyRouteEdit(HIKE, route, edited) }
        val newestVersion = cancelledVersion.await()
        cancelledEdit.cancelAndJoin()

        awaitHealthConnect()
        export.onAppForegrounded().join()

        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isTrue()

        allowRealChange.complete(Unit)
        realEdit.join()
        awaitHealthConnect()
        export.onAppForegrounded().join()

        val settled = exportDao().getByHikeId(HIKE.value)!!
        val stored = gateway.sessions.value.getValue(HIKE)
        assertThat(settled.version).isEqualTo(newestVersion)
        assertThat(settled.isOwed).isFalse()
        assertThat(stored.version).isEqualTo(newestVersion)
        assertThat(stored.session.route.map { it.epochMillis }).isEqualTo(edited.route.map { it.timestampEpochMillis })
    }

    @Test
    fun aTurnPutOffByACancelledLookupIsTakenWhenThatLookupLetsGo() = runTest {
        val dao = SuspendingHealthConnectExportDao(exportDao())
        val (repository, export, library) = createRepository(dao)
        switchOn()
        val route = recordHike(repository)
        awaitHealthConnect()

        val edited = trimmedEdit(route)
        val realChangeCommitted = CompletableDeferred<Unit>()
        val releaseRealChange = CompletableDeferred<Unit>()
        // Unconfined, so the lookup letting go of the lock runs this change's cleanup and its turn
        // there and then, before the cancelled lookup's own cleanup: the turn finds it changing.
        val realEdit = launch(UnconfinedTestDispatcher(testScheduler)) {
            export.fileChange<RouteEditOutcome>(
                hikeId = HIKE,
                change = {
                    library.applyRouteEdit(HIKE, route, edited).also {
                        realChangeCommitted.complete(Unit)
                        releaseRealChange.await()
                    }
                },
                committed = { it is RouteEditOutcome.Saved }
            )
        }
        realChangeCommitted.await()
        val filedVersion = exportDao().getByHikeId(HIKE.value)!!.version

        val lookupEntered = CompletableDeferred<Unit>()
        dao.onGetByHikeId = {
            lookupEntered.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val cancelledEdit = launch {
            export.fileChange(hikeId = HIKE, change = { error("A cancelled change never runs") }, committed = { true })
        }
        lookupEntered.await()
        releaseRealChange.complete(Unit)
        cancelledEdit.cancelAndJoin()
        realEdit.join()
        awaitHealthConnect()

        val settled = exportDao().getByHikeId(HIKE.value)!!
        val stored = gateway.sessions.value.getValue(HIKE)
        assertThat(settled.version).isEqualTo(filedVersion)
        assertThat(settled.isOwed).isFalse()
        assertThat(stored.version).isEqualTo(filedVersion)
        assertThat(stored.session.route.map { it.epochMillis }).isEqualTo(edited.route.map { it.timestampEpochMillis })
    }

    @Test
    fun aCallerCancelledAsItsFilingReturnsNeverRunsItsChange() = runTest {
        val dao = SuspendingHealthConnectExportDao(exportDao())
        val (repository, export) = createRepository(dao)
        switchOn()
        val route = recordHike(repository)
        awaitHealthConnect()

        dao.afterFileOwed = { _, _ -> currentCoroutineContext().job.cancel() }
        var changeRan = false
        val cancelledEdit = launch {
            export.fileChange(hikeId = HIKE, change = { changeRan = true }, committed = { true })
        }
        cancelledEdit.join()
        awaitHealthConnect()

        assertThat(cancelledEdit.isCancelled).isTrue()
        assertThat(changeRan).isFalse()
        assertThat(exportDao().getByHikeId(HIKE.value)!!.isOwed).isFalse()

        val edited = trimmedEdit(route)
        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(repository.applyRouteEdit(HIKE, route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))
        awaitHealthConnect()

        val newest = exportDao().getByHikeId(HIKE.value)!!
        assertThat(newest.isOwed).isFalse()
        assertThat(gateway.sessions.value.getValue(HIKE).version).isEqualTo(newest.version)
    }

    private suspend fun switchOn() {
        settings.setSavesHikesToHealthConnect(true)
        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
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

    private suspend fun recordHike(repository: HikeRepository): List<RouteCoordinate> =
        recordTestHike(repository, HIKE, clock.nowEpochMillis())

    private fun TestScope.createRepository(exportDao: HealthConnectExportDao): Wiring {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val library = createTestLibrary(portableDb, localDb, clock, dispatcher)
        val export = HealthConnectHikeExport(
            gateway = gateway,
            exportDao = exportDao,
            hikes = library,
            userSettingsRepository = settings,
            clock = clock,
            applicationScope = CoroutineScope(applicationJob + dispatcher),
            ioDispatcher = dispatcher,
            libraryStorage = LibraryStorage.Durable
        )
        return Wiring(HealthConnectAwareHikeRepository(library, export), export, library)
    }
}

/** The export's store, with a hook that can hold a caller at each call a change files through. */
private class SuspendingHealthConnectExportDao(private val delegate: HealthConnectExportDao) :
    HealthConnectExportDao by delegate {
    var onGetByHikeId: (suspend (String) -> Unit)? = null
    var beforeFileOwed: (suspend (String) -> Unit)? = null
    var afterFileOwed: (suspend (String, Long) -> Unit)? = null

    override suspend fun getByHikeId(hikeId: String): HealthConnectExportEntity? {
        onGetByHikeId?.let { hook ->
            onGetByHikeId = null
            hook(hikeId)
        }
        return delegate.getByHikeId(hikeId)
    }

    override suspend fun fileOwed(hikeId: String, nowEpochMillis: Long): Long {
        beforeFileOwed?.let { hook ->
            beforeFileOwed = null
            hook(hikeId)
        }
        val version = delegate.fileOwed(hikeId, nowEpochMillis)
        afterFileOwed?.let { hook ->
            afterFileOwed = null
            hook(hikeId, version)
        }
        return version
    }
}
