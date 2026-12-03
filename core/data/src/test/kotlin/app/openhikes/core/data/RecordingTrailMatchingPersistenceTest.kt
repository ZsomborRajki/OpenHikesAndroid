package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteTrimLine
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RecordingTrailMatchingPersistenceTest {
    private val fixtureJson = Json { ignoreUnknownKeys = true }
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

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
        portableDb.close()
        localDb.close()
    }

    @Test
    fun finalizePersistsRawRouteAndAssemblyAndSupportsEditRevertAndLooksGood() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("matched-recording-1")
        val baseMillis = 1_780_000_000_000L
        val prepared = prepareMatchedFixture(baseMillis)

        repo.createOrClaimRecordingDraft(hikeId, baseMillis, "Draft").getOrThrow()
        val finalized = repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Thumsee Ridge Path",
            customName = null,
            startedAtEpochMillis = baseMillis,
            endedAtEpochMillis = baseMillis + 20_000L,
            prepared = prepared
        ).getOrThrow()

        assertThat(finalized.routeEdit?.isOwedALook).isTrue()
        assertThat(finalized.routeEdit?.uncheckedCount).isEqualTo(1)

        val sources = repo.loadRouteEditSources(hikeId)!!
        assertThat(sources.raw).hasSize(3)
        assertThat(sources.raw.map { it.coordinate }).isEqualTo(TestFixtures.REVIEWABLE_TRACE)
        assertThat(sources.edit?.assembly?.checks).hasSize(1)

        val originalAssembly = sources.edit!!.assembly!!
        val gpsAssembly = originalAssembly.copy(
            checks = originalAssembly.checks.map { it.copy(choice = RouteCheck.Choice.Gps) }
        )
        val gpsLine = RouteTrimLine.measure(sources, assembly = gpsAssembly)
        val edited = EditedLine.build(
            whole = gpsLine.route,
            distances = gpsLine.distances,
            cuts = EditedLine.Cuts(),
            replacing = sources.current,
            assembly = gpsAssembly.looked
        )!!
        assertThat(repo.applyRouteEdit(hikeId, sources.current, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))

        val afterEdit = repo.observeHike(hikeId).first()!!
        assertThat(afterEdit.routeEdit?.isOwedALook).isFalse()
        assertThat(afterEdit.route.map { it.coordinate }).isEqualTo(TestFixtures.REVIEWABLE_TRACE)

        assertThat(repo.revertRouteEdit(hikeId, afterEdit.route)).isEqualTo(RouteEditOutcome.Saved(prepared.route))
        val afterRevert = repo.observeHike(hikeId).first()!!
        assertThat(afterRevert.routeEdit?.isOwedALook).isFalse()
        assertThat(afterRevert.routeEdit?.assembly?.isAsSaved).isTrue()
        assertThat(afterRevert.routeEdit?.assembly?.checks?.single()?.isChecked).isTrue()
    }

    @Test
    fun markRouteChecksLookedClearsNoticeAndRefusesStaleEdit() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("matched-recording-2")
        val baseMillis = 1_780_000_000_000L
        val prepared = prepareMatchedFixture(baseMillis)

        repo.createOrClaimRecordingDraft(hikeId, baseMillis, "Draft").getOrThrow()
        val finalized = repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Thumsee Ridge Path",
            customName = null,
            startedAtEpochMillis = baseMillis,
            endedAtEpochMillis = baseMillis + 20_000L,
            prepared = prepared
        ).getOrThrow()
        val initialEdit = finalized.routeEdit!!

        val lookedOutcome = repo.markRouteChecksLooked(hikeId, finalized.route, initialEdit)
        assertThat(lookedOutcome).isEqualTo(RouteEditOutcome.Saved(finalized.route))

        val afterLook = repo.observeHike(hikeId).first()!!
        assertThat(afterLook.routeEdit?.isOwedALook).isFalse()
        assertThat(afterLook.route).isEqualTo(finalized.route)

        val staleOutcome = repo.markRouteChecksLooked(hikeId, finalized.route, initialEdit)
        assertThat(staleOutcome).isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))
    }

    private fun prepareMatchedFixture(baseMillis: Long) = (
        RecordingPreparation.prepareForSave(
            points = TestFixtures.REVIEWABLE_TRACE.mapIndexed { idx, coord ->
                RecordingPoint(
                    latitude = coord.latitude,
                    longitude = coord.longitude,
                    timestampEpochMillis = baseMillis + idx * 10_000L,
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0 + idx * 2.0
                )
            },
            startedAtEpochMillis = baseMillis,
            graph = fixtureJson.decodeFromString(
                TrailGraph.serializer(),
                TestFixtures.thumseeRidgePathGraphJson()
            )
        ) as RecordingPreparationResult.Success
        ).prepared

    private fun createRepository(dispatcher: kotlinx.coroutines.CoroutineDispatcher): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (_, photoStore) = createTestPhotoStore(dispatcher, context)
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = photoStore,
            photoLibraryMirror = TestPhotoLibraryMirror(),
            photoFileIo = TestPhotoFileIo(),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = null
            },
            gpxFileSink = object : GpxFileSink {
                override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            clock = TestClock(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
