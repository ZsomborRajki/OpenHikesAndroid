package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Each hike's line is thinned once, whoever asks for it, whenever they come and go, and however
 * often the app is started.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LibraryLineStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var directory: File
    private var database: OpenHikesDatabase? = null

    /** The latitude of the first point of every route thinned, which tells the hikes apart. */
    private val thinned = mutableListOf<Double>()
    private var onThin: () -> Unit = {}

    @Before
    fun setUp() {
        directory = File(folder.root, KeptLibraryLines.DIRECTORY_NAME)
    }

    @After
    fun tearDown() {
        database?.close()
    }

    @Test
    fun twoCollectorsAtOnceGetEveryLineAndThinEachOnce() = runTest {
        val store = store(library())
        val map = Collected()
        val list = Collected()

        map.collect(store, this)
        list.collect(store, this)
        runCurrent()

        assertThat(map.lines.map { it.hikeId }).containsExactlyElementsIn((1..HIKES).map(::id)).inOrder()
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
        val store = store(library())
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
        val store = store(library())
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
        val store = store(library())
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
        val library = library()
        val map = Collected()
        map.collect(store(library), this)
        runCurrent()
        val before = map.lines
        thinned.clear()

        library.hikeDao()
            .updateRouteStyle(id(1).value, "#D85A17", RouteBorder.WHITE_HEX, 5.5, RouteLinePattern.DASHED.id)
        runCurrent()
        assertThat(map.lines.first().tintHex).isEqualTo("#D85A17")
        assertThat(map.lines.first().routeBorderHex).isEqualTo(RouteBorder.WHITE_HEX)
        assertThat(map.lines.first().routeWidthDp).isEqualTo(5.5)
        assertThat(map.lines.first().linePattern).isEqualTo(RouteLinePattern.DASHED)
        assertThat(map.lines.first().runs).isEqualTo(before.first().runs)
        assertThat(thinned).isEmpty()

        library.hikeDao().replaceHikeWithRoute(hike(2), route(2, latitude = 60.0))
        library.hikeDao().deleteHikeById(id(3).value)
        runCurrent()
        assertThat(map.lines).hasSize(HIKES - 1)
        assertThat(map.lines[1].startLatitude).isEqualTo(60.0)
        assertThat(thinned).containsExactly(60.0)
        map.leave()
    }

    @Test
    fun aCollectorAfterEveryoneLeftIsGivenTheLibraryAsItIsNow() = runTest {
        val library = library()
        val store = store(library)
        val map = Collected()
        map.collect(store, this)
        runCurrent()
        map.leave()
        runCurrent()

        library.hikeDao().deleteHikeById(id(1).value)
        val list = Collected()
        list.collect(store, this)
        runCurrent()

        assertThat(list.given.map { it.size }).containsExactly(HIKES - 1)
        list.leave()
    }

    @Test
    fun aLaunchWithNothingChangedThinsNothing() = runTest {
        val library = library()
        val firstLaunch = linesOfALaunch(library)
        assertThat(thinned).hasSize(HIKES)
        thinned.clear()

        assertThat(linesOfALaunch(library)).isEqualTo(firstLaunch)
        assertThat(thinned).isEmpty()
    }

    @Test
    fun theNextLaunchThinsOnlyTheRouteThatChanged() = runTest {
        val library = library()
        linesOfALaunch(library)
        thinned.clear()

        library.hikeDao().replaceHikeWithRoute(hike(2), route(2, latitude = 60.0))
        val lines = linesOfALaunch(library)

        assertThat(lines[1].startLatitude).isEqualTo(60.0)
        assertThat(thinned).containsExactly(60.0)
    }

    @Test
    fun aNewThinningRuleThinsEveryLineAgain() = runTest {
        val library = library()
        linesOfALaunch(library)
        thinned.clear()

        linesOfALaunch(library, ruleVersion = LibraryLineOutline.RULE_VERSION + 1)

        assertThat(thinned).hasSize(HIKES)
    }

    @Test
    fun aHikeGoneFromTheLibraryLeavesNoLineBehind() = runTest {
        val library = library()
        linesOfALaunch(library)
        assertThat(keptFiles()).hasSize(HIKES)

        // Gone without a word to the store, as when the process ended right after the deletion.
        library.hikeDao().deleteHikeById(id(1).value)
        linesOfALaunch(library)
        assertThat(keptFiles()).hasSize(HIKES - 1)

        (2..HIKES).forEach { library.hikeDao().deleteHikeById(id(it).value) }
        linesOfALaunch(library)
        assertThat(keptFiles()).isEmpty()
    }

    @Test
    fun aHikeDeletedWhileItIsThinnedLeavesNoLineBehind() = runTest {
        val library = library()
        onThin = {
            if (thinned.size == 1) {
                library.openHelper.writableDatabase.execSQL("DELETE FROM hikes WHERE id = '${id(1).value}'")
            }
        }

        linesOfALaunch(library)

        assertThat(thinned).hasSize(HIKES)
        assertThat(keptFiles()).hasSize(HIKES - 1)
    }

    @Test
    fun linesAreGivenBeforeAnyIsWrittenAndSlowWritesHoldNoReadingBack() = runTest {
        val library = library()
        val map = Collected()
        map.collect(store(library, keptLines(), hikeDao = SlowToAnswer(library.hikeDao())), this)

        runCurrent()
        assertThat(map.lines).hasSize(HIKES)
        assertThat(keptFiles()).isEmpty()

        library.hikeDao().updateHike(hike(1).copy(tintHex = "#D85A17"))
        advanceTimeBy(ANSWER_MILLIS * 2 + 1)
        assertThat(map.lines.first().tintHex).isEqualTo("#D85A17")
        assertThat(keptFiles().size).isLessThan(HIKES)

        advanceTimeBy(ANSWER_MILLIS * HIKES)
        assertThat(keptFiles()).hasSize(HIKES)
        map.leave()
    }

    @Test
    fun aNewColorWaitsForNoWriteInEachBatch() = runTest {
        val library = library()
        val map = Collected()
        val slow = SlowToAnswer(library.hikeDao())
        map.collect(store(library, keptLines(), hikeDao = slow, maxBatchBytes = ROUTE_BYTES), this)
        runCurrent()

        library.hikeDao().updateHike(hike(1).copy(tintHex = "#D85A17"))
        advanceTimeBy(ANSWER_MILLIS * 2 + 1)

        assertThat(map.lines.first().tintHex).isEqualTo("#D85A17")
        map.leave()
    }

    @Test
    fun linesNobodyWaitsForAnyMoreAreStillKeptForTheNextLaunch() = runTest {
        val library = library()
        val map = Collected()
        map.collect(store(library, keptLines(), hikeDao = SlowToAnswer(library.hikeDao())), this)
        runCurrent()
        assertThat(map.lines).hasSize(HIKES)

        map.leave()
        advanceTimeBy(ANSWER_MILLIS * HIKES + 1)
        thinned.clear()

        assertThat(linesOfALaunch(library)).isEqualTo(map.lines)
        assertThat(thinned).isEmpty()
    }

    @Test
    fun whatWasThinnedBeforeEveryoneLeftIsKeptForTheNextLaunch() = runTest {
        val library = library()
        val map = Collected()
        map.collect(store(library, keptLines()), this)
        onThin = { if (thinned.size == HIKES / 2) map.leave() }
        runCurrent()
        assertThat(map.given).isEmpty()
        val thinnedBefore = thinned.toList()
        thinned.clear()

        assertThat(linesOfALaunch(library)).hasSize(HIKES)

        assertThat(thinned).hasSize(HIKES - thinnedBefore.size)
        assertThat(thinned).containsNoneIn(thinnedBefore)
    }

    @Test
    fun aLibraryThatCannotSayWhetherAHikeIsStillThereCostsOnlyTheKeptLine() = runTest {
        val library = library()
        val failing = object : HikeDao by library.hikeDao() {
            override suspend fun getHikeById(hikeId: String): HikeEntity? {
                if (hikeId == id(1).value) throw SQLException("disk I/O error")
                return library.hikeDao().getHikeById(hikeId)
            }
        }
        val map = Collected()
        map.collect(store(library, keptLines(), hikeDao = failing), this)

        runCurrent()

        assertThat(map.lines).hasSize(HIKES)
        assertThat(keptFiles()).hasSize(HIKES - 1)
        map.leave()
    }

    @Test
    fun aTemporaryLaunchLeavesTheKeptLinesForTheNextOne() = runTest {
        val library = library()
        linesOfALaunch(library)
        thinned.clear()

        val standIn = database(hikes = 0)
        assertThat(linesOfALaunch(standIn, LibraryStorage { LibraryStorageState.TEMPORARY })).isEmpty()
        standIn.close()

        assertThat(linesOfALaunch(library)).hasSize(HIKES)
        assertThat(thinned).isEmpty()
    }

    @Test
    fun noMoreRoutesAreHeldAtOnceThanFitTheBatch() = runTest {
        val library = library()
        // The fourth hike's route alone is longer than a batch may be.
        library.hikeDao().replaceHikeWithRoute(hike(4), route(4, points = ROUTE_POINTS * 4))
        val reads = RecordedReads(library.hikeDao())
        val map = Collected()
        map.collect(store(library, hikeDao = reads, maxBatchBytes = ROUTE_BYTES * 2), this)

        runCurrent()
        val batches = listOf(listOf(1, 2), listOf(3), listOf(4), listOf(5, 6)).map { it.map(::id) }
        assertThat(reads.answers).containsExactlyElementsIn(batches).inOrder()
        assertThat(map.lines.map { it.hikeId }).containsExactlyElementsIn((1..HIKES).map(::id)).inOrder()

        reads.answers.clear()
        library.hikeDao().updateCustomName(id(1).value, "Renamed")
        runCurrent()
        assertThat(reads.answers).containsExactlyElementsIn(batches).inOrder()
        assertThat(map.given).hasSize(2)
        assertThat(map.given.last()).isEqualTo(map.given.first())
        map.leave()
    }

    @Test
    fun aHikeDeletedBetweenTheTwoReadsIsLeftOut() = runTest {
        val library = library()
        val reads = RecordedReads(library.hikeDao())
        val map = Collected()
        map.collect(store(library, hikeDao = reads), this)
        runCurrent()
        assertThat(map.lines).hasSize(HIKES)

        reads.beforeNext = { library.hikeDao().deleteHikeById(id(2).value) }
        library.hikeDao().updateCustomName(id(1).value, "Renamed")
        runCurrent()

        assertThat(map.given.drop(1).flatten().map { it.hikeId }).doesNotContain(id(2))
        assertThat(map.lines).hasSize(HIKES - 1)
        map.leave()
    }

    @Test
    fun aHikeEditedBetweenTheTwoReadsIsDrawnAsItIsNow() = runTest {
        val library = library()
        val reads = RecordedReads(library.hikeDao())
        reads.beforeNext = {
            library.hikeDao().replaceHikeWithRoute(hike(2).copy(tintHex = "#D85A17"), route(2, latitude = 60.0))
        }
        val map = Collected()
        map.collect(store(library, hikeDao = reads), this)

        runCurrent()

        assertThat(map.given.map { it[1].startLatitude }.toSet()).containsExactly(60.0)
        assertThat(map.lines[1].tintHex).isEqualTo("#D85A17")
        assertThat(thinned).hasSize(HIKES)
        map.leave()
    }

    /** What the map is given in a process of its own, which leaves only its files to the next one. */
    private fun TestScope.linesOfALaunch(
        library: OpenHikesDatabase,
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        ruleVersion: Int = LibraryLineOutline.RULE_VERSION
    ): List<LibraryLine> {
        val map = Collected()
        map.collect(store(library, keptLines(libraryStorage), ruleVersion), this)
        runCurrent()
        map.leave()
        runCurrent()
        return map.lines
    }

    private fun TestScope.keptLines(libraryStorage: LibraryStorage = LibraryStorage.Durable) =
        KeptLibraryLines(directory, libraryStorage, StandardTestDispatcher(testScheduler))

    private fun keptFiles(): List<File> = directory.listFiles().orEmpty().toList()

    private fun TestScope.store(
        library: OpenHikesDatabase,
        keptLines: KeptLibraryLines? = null,
        ruleVersion: Int = LibraryLineOutline.RULE_VERSION,
        hikeDao: HikeDao = library.hikeDao(),
        maxBatchBytes: Long = Long.MAX_VALUE
    ) = LibraryLineStore(
        hikeDao = hikeDao,
        defaultDispatcher = StandardTestDispatcher(testScheduler),
        sharingScope = backgroundScope,
        keptLines = keptLines,
        ruleVersion = ruleVersion,
        maxBatchBytes = maxBatchBytes,
        thin = ::countedThinning
    )

    private fun countedThinning(route: List<RouteCoordinate>): List<List<GeoCoordinate>> {
        thinned += route.first().latitude
        onThin()
        return LibraryLineOutline.runs(route)
    }

    /** A library of [HIKES] hikes, the first the newest. */
    private suspend fun TestScope.library(): OpenHikesDatabase = database(hikes = HIKES).also { database = it }

    private suspend fun TestScope.database(hikes: Int): OpenHikesDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
            .build()
        (1..hikes).forEach { database.hikeDao().insertHikeWithRoute(hike(it), route(it)) }
        return database
    }

    private fun id(number: Int) = HikeId("hike-$number")

    private fun hike(number: Int) = HikeEntity(
        id = id(number).value,
        title = "Hike $number",
        customName = null,
        distanceMeters = 2_000.0,
        durationSeconds = null,
        dateEpochMillis = 1_780_000_000_000L - number,
        tintHex = RouteTint.DEFAULT_HEX,
        routeWidthDp = 4.0,
        routeLinePatternId = RouteLinePattern.Default.id,
        routeBorderHex = RouteBorder.NONE_HEX,
        isRecording = false,
        autoFollowEnabled = true,
        trackDescription = null,
        author = null,
        keywords = null,
        routePointCount = ROUTE_POINTS
    )

    /** In two chunks, as a long route is stored. */
    private fun route(
        number: Int,
        latitude: Double = 40.0 + number,
        points: Int = ROUTE_POINTS
    ): List<HikeRouteChunkEntity> {
        val route = List(points) { RouteCoordinate(latitude + it * 0.001, 11.0 + (it % 3) * 0.001) }
        return RouteBlobCodec.encodeChunked(route, maxChunkBytes = 300).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = id(number).value, chunkIndex = index, chunkBlob = blob)
        }
    }

    private val LibraryLine.startLatitude: Double
        get() = runs.first().first().latitude

    /** A library that takes its time to say whether a hike is still there, which each write asks first. */
    private class SlowToAnswer(private val hikeDao: HikeDao) : HikeDao by hikeDao {
        override suspend fun getHikeById(hikeId: String): HikeEntity? {
            delay(ANSWER_MILLIS)
            return hikeDao.getHikeById(hikeId)
        }
    }

    /** Says which hikes' routes were in each answer, and can have the library change just before one. */
    private class RecordedReads(private val hikeDao: HikeDao) : HikeDao by hikeDao {
        val answers = mutableListOf<List<HikeId>>()
        var beforeNext: (suspend () -> Unit)? = null

        override suspend fun getRouteChunksOf(hikeIds: List<String>): List<HikeRouteChunkEntity> {
            beforeNext?.also { beforeNext = null }?.invoke()
            return hikeDao.getRouteChunksOf(hikeIds).also { chunks ->
                answers += chunks.map { HikeId(it.hikeId) }.distinct()
            }
        }
    }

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

    private companion object {
        const val HIKES = 6
        const val ROUTE_POINTS = 21

        /** Five bytes at the front, and two coordinates and the flags for each point. */
        const val ROUTE_BYTES = 5L + ROUTE_POINTS * 17
        const val ANSWER_MILLIS = 1_000L
    }
}
