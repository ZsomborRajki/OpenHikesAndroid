package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The sweep behind Totals and History, over a library whose routes may not be held all at once. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LibrarySweepRoutesTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private var decodedRoutes = 0

    private val ridge = trail(latitude = 47.0, stepMeters = 20.0)
    private val lake = trail(latitude = 46.0, stepMeters = 10.0)
    private val length = RouteProfile.from(ridge).totalDistanceMeters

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
    fun noRouteIsReadOnceTheNextWasDecodedAndEveryWalkKeepsItsFiguresAndPlace() = runTest {
        val imports = importStore()
        val ridgeId = imports.keep("Ridge", ridge)
        val lakeId = imports.keep("Lake", lake)
        val walks = portableDb.hikeWalkDao()
        // Two trails walked turn about, one of them also before it was edited.
        walks.insert(walk("ridge-whole", ridgeId, day = 1, ridge))
        walks.insert(walk("lake-whole", lakeId, day = 2, lake))
        walks.insert(walk("ridge-before-edit", ridgeId, day = 3, ridge).copy(routeRevision = "before"))
        walks.insert(walk("ridge-half", ridgeId, day = 4, ridge, until = length / 2 + 1))
        // Along a trail saved after the hikes were read and before the walks were.
        val unread = walk("unread", "unread", day = 5, lake)
        val store = metricsStore(
            imports,
            object : HikeWalkDao by walks {
                override suspend fun getAllWalks(): List<HikeWalkEntity> = listOf(unread) + walks.getAllWalks()
            }
        )

        val totals = store.computeLibraryTotals(asOfEpochMillis = AS_OF, zoneId = ZoneOffset.UTC).getOrThrow()
        val history = store.computeLibraryHistory(asOfEpochMillis = AS_OF, zoneId = ZoneOffset.UTC).getOrThrow()

        assertThat(totals.allTime.outings).isEqualTo(5)
        assertThat(totals.allTime.distanceMeters).isWithin(2.0).of(length * 4.5)
        // The whole ridge, half of it, and the lake: nothing for the line as it was, nor for the trail not read.
        assertThat(totals.allTime.climbMeters).isWithin(1.0).of(800.0 + 400.0 + 400.0)
        assertThat(totals.allTime.outingsWithoutClimb).isEqualTo(1)
        assertThat(totals.highest?.hikeId).isEqualTo(HikeId(ridgeId))
        assertThat(totals.highest?.highestMeters).isEqualTo(1_800.0)
        assertThat(history.months.flatMap { month -> month.entries.map { it.walk?.id } })
            .containsExactly("unread", "ridge-half", "ridge-before-edit", "lake-whole", "ridge-whole")
            .inOrder()
    }

    private suspend fun GpxImportStore.keep(title: String, route: List<RouteCoordinate>): String = persistDrawnTrails(
        listOf(GpxImportStore.DrawnTrailDraft(title, length, route, madeOnEpochMillis = FIRST_DAY))
    ).single().id.value

    private fun walk(
        id: String,
        hikeId: String,
        day: Int,
        route: List<RouteCoordinate>,
        until: Double = length
    ): HikeWalkEntity {
        val coverage = TrailWalkCoverage.fromStored(listOf(0.0, until), until)
        val startedAt = FIRST_DAY + day * DAY_MILLIS
        return HikeWalkEntity(
            id = id,
            hikeId = hikeId,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = startedAt + 3_600_000L,
            distanceMeters = until,
            durationSeconds = 3_600.0,
            coveredIntervalsJson = coverage.ranges.flatMap { listOf(it.start, it.endInclusive) }.toString(),
            furthestDistanceMeters = until,
            routeDistanceMeters = length,
            endReasonId = TrailWalkEndReason.ENDED.storedId,
            routeRevision = TrailWalkRecord.routeRevision(route)
        )
    }

    private fun trail(latitude: Double, stepMeters: Double): List<RouteCoordinate> = (0..40).map { step ->
        RouteCoordinate(latitude + step * 0.0009, 11.0, elevationMeters = 1_000.0 + step * stepMeters)
    }

    private fun TestScope.metricsStore(imports: GpxImportStore, walks: HikeWalkDao): LibraryMetricsStore {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return LibraryMetricsStore(
            hikeDao = portableDb.hikeDao(),
            hikeWalkDao = walks,
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            gpxImportStore = imports,
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            clock = TestClock(),
            shouldFailFirstSave = { false },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            decodeRoute = { chunks -> LastDecodedRoute(RouteBlobCodec.decodeChunksOrEmpty(chunks), ++decodedRoutes) }
        )
    }

    private fun TestScope.importStore(): GpxImportStore {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return GpxImportStore(
            titleWords = EnglishHikeTitleWords,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            localStateRepairer = HikeLocalStateRepairer(
                hikeDao = portableDb.hikeDao(),
                hikeLocalStateDao = localDb.hikeLocalStateDao(),
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            ),
            clock = TestClock(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }

    /** A route that only the one decoded last may be read of: a sweep that needs an earlier one held on to it. */
    private inner class LastDecodedRoute(private val points: List<RouteCoordinate>, private val number: Int) :
        AbstractList<RouteCoordinate>() {
        override val size: Int
            get() = points.size

        override fun get(index: Int): RouteCoordinate {
            check(number == decodedRoutes) { "Route $number is read after route $decodedRoutes was decoded" }
            return points[index]
        }
    }

    private companion object {
        const val FIRST_DAY = 1_760_000_000_000L
        const val DAY_MILLIS = 86_400_000L
        const val AS_OF = FIRST_DAY + 30 * DAY_MILLIS
    }
}
