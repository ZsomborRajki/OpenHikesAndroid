package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeMapRouteChunkRow
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Each hike's line is thinned once, whoever asks for it and whenever they come and go. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LibraryLineStoreTest {
    private lateinit var database: OpenHikesDatabase

    /** What the library's query answers, as Room would after each write. */
    private val rows = MutableStateFlow((1..HIKES).map { row(it) })

    /** The latitude of the first point of every route thinned, which tells the hikes apart. */
    private val thinned = mutableListOf<Double>()
    private var onThin: () -> Unit = {}

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun twoCollectorsAtOnceGetEveryLineAndThinEachOnce() = runTest {
        val store = store()
        val map = Collected()
        val list = Collected()

        map.collect(store, this)
        list.collect(store, this)
        runCurrent()

        assertThat(map.lines.map { it.hikeId.value }).containsExactlyElementsIn((1..HIKES).map(::id)).inOrder()
        assertThat(list.lines).isEqualTo(map.lines)
        assertThat(thinned).hasSize(HIKES)

        // One that comes later is given what is there.
        val search = Collected()
        search.collect(store, this)
        runCurrent()
        assertThat(search.lines).isEqualTo(map.lines)
        assertThat(thinned).hasSize(HIKES)
        listOf(map, list, search).forEach { it.leave() }
    }

    @Test
    fun aCollectorThatLeavesInTheMiddleCostsTheOthersNothing() = runTest {
        val store = store()
        val map = Collected()
        val list = Collected()
        map.collect(store, this)
        list.collect(store, this)
        onThin = { if (thinned.size == HIKES / 2) map.leave() }

        runCurrent()

        assertThat(map.lines).isEmpty()
        assertThat(list.lines).hasSize(HIKES)
        assertThat(thinned).hasSize(HIKES)
        list.leave()
    }

    @Test
    fun whatWasThinnedBeforeEveryoneLeftIsNotThinnedAgain() = runTest {
        val store = store()
        val map = Collected()
        map.collect(store, this)
        onThin = { if (thinned.size == HIKES / 2) map.leave() }
        runCurrent()
        assertThat(thinned.size).isLessThan(HIKES)

        val list = Collected()
        list.collect(store, this)
        runCurrent()

        assertThat(list.lines).hasSize(HIKES)
        assertThat(thinned).hasSize(HIKES)
        list.leave()
    }

    @Test
    fun otherWorkGetsItsTurnBetweenTwoHikes() = runTest {
        val store = store()
        var thinnedBeforeTheOtherWork = -1
        onThin = {
            if (thinned.size == 1) {
                launch(StandardTestDispatcher(testScheduler)) { thinnedBeforeTheOtherWork = thinned.size }
            }
        }
        val map = Collected()
        map.collect(store, this)

        runCurrent()

        assertThat(thinnedBeforeTheOtherWork).isEqualTo(1)
        assertThat(map.lines).hasSize(HIKES)
        map.leave()
    }

    @Test
    fun onlyAChangedRouteIsThinnedAgain() = runTest {
        val store = store()
        val map = Collected()
        map.collect(store, this)
        runCurrent()
        val before = map.lines
        thinned.clear()

        rows.value = rows.value.map { if (it.hikeId == id(1)) it.copy(tintHex = "#D85A17") else it }
        runCurrent()
        assertThat(map.lines.first().tintHex).isEqualTo("#D85A17")
        assertThat(map.lines.first().runs).isEqualTo(before.first().runs)
        assertThat(thinned).isEmpty()

        rows.value = rows.value.map { if (it.hikeId == id(2)) row(2, latitude = 60.0) else it } - rows.value[2]
        runCurrent()
        assertThat(map.lines).hasSize(HIKES - 1)
        assertThat(map.lines[1].runs.first().first().latitude).isEqualTo(60.0)
        assertThat(thinned).containsExactly(60.0)
        map.leave()
    }

    @Test
    fun aCollectorAfterEveryoneLeftIsGivenTheLibraryAsItIsNow() = runTest {
        val store = store()
        val map = Collected()
        map.collect(store, this)
        runCurrent()
        map.leave()
        runCurrent()

        rows.value = rows.value.drop(1)
        val list = Collected()
        list.collect(store, this)
        runCurrent()

        assertThat(list.given.map { it.size }).containsExactly(HIKES - 1)
        list.leave()
    }

    private fun TestScope.store() = LibraryLineStore(
        hikeDao = RowsHikeDao(database.hikeDao(), rows),
        defaultDispatcher = StandardTestDispatcher(testScheduler),
        sharingScope = backgroundScope,
        thin = ::countedThinning
    )

    private fun countedThinning(route: List<RouteCoordinate>): List<List<GeoCoordinate>> {
        thinned += route.first().latitude
        onThin()
        return LibraryLineOutline.runs(route)
    }

    private fun id(number: Int) = "hike-$number"

    private fun row(number: Int, latitude: Double = 40.0 + number) = HikeMapRouteChunkRow(
        hikeId = id(number),
        chunkIndex = 0,
        chunkBlob = RouteBlobCodec.encode((0..20).map { RouteCoordinate(latitude + it * 0.001, 11.0 + (it % 3) * 0.001) }),
        tintHex = "#1A73E8",
        routeBorderHex = "",
        routeWidthDp = 3.0,
        routeLinePatternId = "solid"
    )

    private class Collected {
        val given = mutableListOf<List<LibraryLine>>()
        val lines: List<LibraryLine>
            get() = given.lastOrNull().orEmpty()
        private var job: Job? = null

        fun collect(store: LibraryLineStore, scope: TestScope) {
            job = scope.launch { store.lines.collect(given::add) }
        }

        fun leave() {
            job?.cancel()
        }
    }

    private class RowsHikeDao(delegate: HikeDao, private val rows: Flow<List<HikeMapRouteChunkRow>>) :
        HikeDao by delegate {
        override fun observeAllMapRouteChunks(): Flow<List<HikeMapRouteChunkRow>> = rows
    }

    private companion object {
        const val HIKES = 6
    }
}
