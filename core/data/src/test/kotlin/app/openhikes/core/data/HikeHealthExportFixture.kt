package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class HikeHealthExportFixture {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    protected val applicationJob = SupervisorJob()
    protected val gateway = FakeHealthConnectGateway()
    protected val settings = FakeUserSettingsRepository()
    protected val clock = TestClock()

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

    protected suspend fun switchOn(grant: Set<HealthConnectDataType>) {
        settings.setSavesHikesToHealthConnect(true)
        gateway.grantedTypes = grant
    }

    /** Waits for every write or removal the repository handed to the application scope. */
    protected suspend fun awaitHealthConnect() {
        while (true) {
            val running = applicationJob.children.toList()
            if (running.isEmpty()) return
            running.joinAll()
        }
    }

    protected fun exportDao() = localDb.healthConnectExportDao()

    protected suspend fun recordHike(
        repository: HikeRepository,
        hikeId: HikeId,
        withHeights: Boolean = true
    ): List<RouteCoordinate> = recordTestHike(repository, hikeId, clock.nowEpochMillis(), withHeights)

    protected fun TestScope.createRepository(
        applicationJob: CompletableJob = this@HikeHealthExportFixture.applicationJob,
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
