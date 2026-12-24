package app.openhikes.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.dataStoreFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.datastore.OpenHikesPreferencesDataSource
import app.openhikes.core.datastore.UserPreferences
import app.openhikes.core.datastore.di.DataStoreModule
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies how [DataStoreModule]'s production corruption handler and [OpenHikesPreferencesDataSource]'s
 * IO fallback gate automatic Wikimedia Commons searches through [StoredCommonsPhotosConsent] and
 * [DefaultHikeCommonsPhotoSearch].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeCommonsPhotoConsentRecoveryTest {
    private lateinit var database: OpenHikesDatabase
    private lateinit var photosDir: File
    private lateinit var downloadsDir: File
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefsFile: File = context.dataStoreFile("user_preferences.pb")
    private val line = CommunityTestFixtures.almbachklammTrail().route
    private val source = FakeCommonsPhotoSource()

    @Before
    fun setUp() {
        prefsFile.delete()
        database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        downloadsDir = File(context.cacheDir, "commons_downloads_${UUID.randomUUID()}").apply { mkdirs() }
        val staged = File(downloadsDir, "gorge.jpg").apply { writeBytes(SeededPhotoGenerator.generateJpeg(1)) }
        source.trailPhotos = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = staged.absolutePath)
    }

    @After
    fun tearDown() {
        database.close()
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
        downloadsDir.deleteRecursively()
        prefsFile.delete()
    }

    @Test
    fun repairedMalformedPreferencesSuppressesAutomaticSearchAcrossReopenUntilOptIn() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val hikeId = HikeId("repaired-hike")
        prefsFile.parentFile?.mkdirs()
        prefsFile.writeBytes(byteArrayOf(0x00, 0x7F, 0xFF.toByte()))
        insertHike(line, id = hikeId)

        val firstJob = Job()
        val reopenedJob = Job()
        try {
            // First read triggers the production corruption handler and blocks automatic search.
            val (firstRepo, firstSearch) = createProductionPipeline(dispatcher, firstJob)
            assertThat(firstRepo.userSettings.first().commonsPhotosEnabled).isFalse()
            assertThat(firstSearch.search(hikeId, line, keeps = { true })).isFalse()
            assertThat(source.trailRequests).isEmpty()
            assertThat(loadHike(hikeId).photos).isEmpty()
            assertThat(HikeCommonsPhotos.isOwed(loadHike(hikeId))).isTrue()
            firstJob.cancelAndJoin()

            // Reopening the repaired file keeps automatic search off until explicit opt-in.
            val (reopenedRepo, reopenedSearch) = createProductionPipeline(dispatcher, reopenedJob)
            assertThat(reopenedRepo.userSettings.first().commonsPhotosEnabled).isFalse()
            assertThat(reopenedSearch.search(hikeId, line, keeps = { true })).isFalse()
            assertThat(source.trailRequests).isEmpty()
            assertThat(HikeCommonsPhotos.isOwed(loadHike(hikeId))).isTrue()

            // Explicit opt-in re-enables automatic search against the fake source.
            reopenedRepo.setCommonsPhotosEnabled(true)
            assertThat(reopenedRepo.userSettings.first().commonsPhotosEnabled).isTrue()
            assertThat(reopenedSearch.search(hikeId, line, keeps = { true })).isTrue()
            assertThat(source.trailRequests).containsExactly(line)
            assertThat(loadHike(hikeId).photos).hasSize(2)
            assertThat(HikeCommonsPhotos.isOwed(loadHike(hikeId))).isFalse()
        } finally {
            firstJob.cancelAndJoin()
            reopenedJob.cancelAndJoin()
        }
    }

    @Test
    fun transientIoFailureSuppressesAutomaticSearchAndLeavesHikeOwed() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val hikeId = HikeId("io-error-hike")
        insertHike(line, id = hikeId)
        val failingStore = object : DataStore<UserPreferences> {
            override val data: Flow<UserPreferences> = flow { throw IOException("Transient read error") }
            override suspend fun updateData(
                transform: suspend (t: UserPreferences) -> UserPreferences
            ): UserPreferences = throw IOException("Transient write error")
        }
        val (repo, search) = createPipeline(dispatcher, failingStore)

        assertThat(repo.userSettings.first().commonsPhotosEnabled).isFalse()
        assertThat(search.search(hikeId, line, keeps = { true })).isFalse()
        assertThat(source.trailRequests).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(loadHike(hikeId))).isTrue()
    }

    @Test
    fun freshInstallAndLegacyPreferencesPreserveDefaultAutomaticSearch() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val freshHikeId = HikeId("fresh-hike")
        insertHike(line, id = freshHikeId)
        val freshJob = Job()
        val legacyJob = Job()
        try {
            assertThat(prefsFile.exists()).isFalse()
            val (freshRepo, freshSearch) = createProductionPipeline(dispatcher, freshJob)
            assertThat(freshRepo.userSettings.first().commonsPhotosEnabled).isTrue()
            assertThat(freshSearch.search(freshHikeId, line, keeps = { true })).isTrue()
            assertThat(source.trailRequests).containsExactly(line)
            assertThat(loadHike(freshHikeId).photos).hasSize(2)
            freshJob.cancelAndJoin()

            // Legacy preferences file (field 1 = DISTANCE_UNIT_IMPERIAL, field 19 unset) retains default-on.
            source.trailRequests.clear()
            val legacyHikeId = HikeId("legacy-hike")
            insertHike(line, id = legacyHikeId)
            prefsFile.parentFile?.mkdirs()
            prefsFile.writeBytes(byteArrayOf(0x08, 0x02))

            val (legacyRepo, legacySearch) = createProductionPipeline(dispatcher, legacyJob)
            val legacySettings = legacyRepo.userSettings.first()
            assertThat(legacySettings.distanceUnit).isEqualTo(DistanceUnit.METRIC)
            assertThat(legacySettings.commonsPhotosEnabled).isTrue()
            assertThat(legacySearch.search(legacyHikeId, line, keeps = { true })).isTrue()
            assertThat(source.trailRequests).containsExactly(line)
            assertThat(loadHike(legacyHikeId).photos).hasSize(2)
        } finally {
            freshJob.cancelAndJoin()
            legacyJob.cancelAndJoin()
        }
    }

    private fun createProductionPipeline(
        dispatcher: CoroutineDispatcher,
        job: Job
    ): Pair<UserSettingsRepository, HikeCommonsPhotoSearch> {
        val store = DataStoreModule.provideUserPreferencesDataStore(
            context = context,
            ioDispatcher = dispatcher,
            applicationScope = CoroutineScope(dispatcher + job),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = TestClock()
        )
        return createPipeline(dispatcher, store)
    }

    private fun createPipeline(
        dispatcher: CoroutineDispatcher,
        dataStore: DataStore<UserPreferences>
    ): Pair<UserSettingsRepository, HikeCommonsPhotoSearch> {
        val repo = OfflineFirstUserSettingsRepository(
            OpenHikesPreferencesDataSource(dataStore, TestClock()),
            dispatcher,
            RegionalUnitsSource(flowOf(RegionalUnits())),
            DarkModeAtLaunch { false }
        )
        val (dir, photoStore) = createTestPhotoStore(dispatcher, context)
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
        photosDir = dir
        val clock = TestClock()
        val search = DefaultHikeCommonsPhotoSearch(
            source = source,
            store = HikeCommonsPhotoStore(
                database = database,
                hikeDao = database.hikeDao(),
                hikePhotoDao = database.hikePhotoDao(),
                photoStore = photoStore,
                clock = clock,
                ioDispatcher = dispatcher
            ),
            stagingManager = CommunityStagingManager(context, dispatcher),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            consent = StoredCommonsPhotosConsent(repo),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        return repo to search
    }

    private suspend fun insertHike(route: List<RouteCoordinate>, id: HikeId) {
        val entity = HikeEntity(
            id = id.value,
            title = "Drawn Trail",
            customName = null,
            distanceMeters = 1_800.0,
            durationSeconds = null,
            dateEpochMillis = 0L,
            tintHex = "#2E7D32",
            routeWidthDp = 3.0,
            routeLinePatternId = "solid",
            routeBorderHex = "",
            isRecording = false,
            autoFollowEnabled = true,
            trackDescription = null,
            author = null,
            keywords = null,
            routePointCount = route.size
        )
        val chunks = RouteBlobCodec.encodeChunked(route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = id.value, chunkIndex = index, chunkBlob = blob)
        }
        database.hikeDao().insertHikeWithRoute(entity, chunks)
    }

    private suspend fun loadHike(id: HikeId): Hike {
        val dao = database.hikeDao()
        val entity = requireNotNull(dao.getHikeById(id.value))
        return entity.toDomain(
            routeChunks = dao.getRouteChunks(id.value),
            trailPoints = emptyList(),
            photos = database.hikePhotoDao().getByHikeId(id.value)
        )
    }
}
