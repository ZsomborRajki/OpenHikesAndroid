package app.openhikes

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.HikeCommonsPhotoSearch
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.feature.hikes.HikeDetailViewModel
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Wikimedia Commons answers travel with a library backup: hikes restored by the real backup into a
 * library that no longer holds them open through Hike Detail's own question, against the app's
 * graph (Room, the seeded Commons source), and an answer that came back with the hike is never
 * asked again — an empty one, or one whose every photo the hiker deleted — while a hike Commons
 * never answered is asked once the switch allows it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class RestoredHikeCommonsPhotosTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var hikeRepository: HikeRepository

    @Inject lateinit var libraryBackupRepository: LibraryBackupRepository

    @Inject lateinit var userSettingsRepository: UserSettingsRepository

    @Inject lateinit var hikeCommonsPhotoSearch: HikeCommonsPhotoSearch

    @Inject lateinit var launchConfigHolder: LaunchConfigHolder

    @Inject lateinit var offlineCountryRepository: OfflineCountryRepository

    @Inject lateinit var trailWalkController: TrailWalkController

    @Inject lateinit var recordingController: RecordingController

    @Inject lateinit var mapClaimCoordinator: MapClaimCoordinator

    @Inject lateinit var routeHighlightState: RouteHighlightState

    @Inject lateinit var trailPlacesOverlayState: TrailPlacesOverlayState

    @Inject lateinit var trailPhotosOverlayState: TrailPhotosOverlayState

    @Inject lateinit var photoCaptureController: PhotoCaptureController

    @Inject lateinit var addPlaceRequestRelay: AddPlaceRequestRelay

    @Inject lateinit var trailPointSource: TrailPointSource

    @Inject lateinit var trailGraphProvider: TrailGraphProvider

    @Inject lateinit var routeElevationSource: RouteElevationSource

    @Inject lateinit var mapProviderKeys: MapProviderKeys

    @Inject lateinit var proEntitlementRepository: ProEntitlementRepository

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject lateinit var watchTrailSender: WatchTrailSender

    @Inject lateinit var photoPinWords: PhotoPinWords

    @Inject lateinit var appReviewPrompt: AppReviewPrompt

    @Inject lateinit var keptTileStore: KeptTileStore

    private val viewModels = ViewModelStore()
    private val viewModelCount = AtomicInteger()
    private val backupFile =
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "OpenHikes Library.zip")
    private lateinit var searches: CountingCommonsSearch
    private lateinit var hikes: WatchedHikeRepository
    private lateinit var settings: WatchedUserSettings

    @Before
    fun setUp() {
        hiltRule.inject()
        searches = CountingCommonsSearch(hikeCommonsPhotoSearch)
        hikes = WatchedHikeRepository(hikeRepository)
        settings = WatchedUserSettings(userSettingsRepository)
    }

    @After
    fun tearDown() {
        viewModels.clear()
        idleMainLooper()
        backupFile.delete()
    }

    @Test
    fun answersRestoredWithTheLibraryAreNotAskedAgainAndAnUnansweredHikeWaitsForTheSwitch(): Unit = runBlocking {
        userSettingsRepository.setCommonsPhotosEnabled(true)
        val emptyAnswerId = import(TestFixtures.thumseeLoopFastGpxBytes(), "Empty.gpx")
        val deletedPhotosId = import(TestFixtures.thumseeLoopPlacesGpxBytes(), "Deleted.gpx")
        val unansweredId = import(TestFixtures.thumseeWalkThenDriveGpxBytes(), "Unanswered.gpx")
        val launch = launchConfigHolder.current.value

        // Commons answers with nothing, without reaching Wikimedia.
        launchConfigHolder.mergeWith {
            it.copy(isUiTesting = false, communityScenarioName = CommunityScenarios.EMPTY)
        }
        open(emptyAnswerId)
        idleUntil { searches.finished.get() == 1 }
        assertThat(hikeOf(emptyAnswerId).commonsPhotosAsked).isTrue()
        closeAll()

        // Commons answers with seeded photos, and the hiker deletes every one of them.
        launchConfigHolder.mergeWith { launch.copy(seedsHikeCommonsPhotos = true) }
        open(deletedPhotosId)
        idleUntil { searches.finished.get() == 2 }
        val landed = hikeOf(deletedPhotosId)
        assertThat(landed.commonsPhotosAsked).isTrue()
        assertThat(landed.photos).isNotEmpty()
        closeAll()
        landed.photos.forEach { hikeRepository.removePhoto(deletedPhotosId, it.id).getOrThrow() }
        assertThat(hikeOf(deletedPhotosId).photos).isEmpty()
        assertThat(hikeOf(unansweredId).commonsPhotosAsked).isFalse()

        assertThat(backUp()).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 0))
        listOf(emptyAnswerId, deletedPhotosId, unansweredId).forEach { hikeRepository.deleteHike(it).getOrThrow() }
        assertThat(hikeRepository.hikes.first()).isEmpty()
        assertThat(restore()).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 3, alreadyPresentCount = 0, unreadableCount = 0)
        )
        searches.asked.clear()

        open(emptyAnswerId)
        open(deletedPhotosId)
        assertThat(searches.asked).isEmpty()
        assertThat(hikeOf(emptyAnswerId).photos).isEmpty()
        assertThat(hikeOf(deletedPhotosId).photos).isEmpty()

        userSettingsRepository.setCommonsPhotosEnabled(false)
        open(unansweredId)
        assertThat(searches.asked).isEmpty()
        assertThat(hikeOf(unansweredId).commonsPhotosAsked).isFalse()

        // The switch on asks the open, never-answered hike, and only it.
        userSettingsRepository.setCommonsPhotosEnabled(true)
        idleUntil { searches.finished.get() == 3 }
        idleMainLooper()
        assertThat(searches.asked).containsExactly(unansweredId)
        val answered = hikeOf(unansweredId)
        assertThat(answered.commonsPhotosAsked).isTrue()
        assertThat(answered.photos).isNotEmpty()
    }

    private suspend fun import(bytes: ByteArray, name: String): HikeId =
        (hikeRepository.importGpxBytes(bytes, name) as GpxImportResult.Success).importedHikes.single().id

    private suspend fun hikeOf(hikeId: HikeId): Hike = checkNotNull(hikeRepository.observeHike(hikeId).first())

    private suspend fun backUp(): LibraryBackupOutcome {
        assertThat(libraryBackupRepository.startBackup(Uri.fromFile(backupFile).toString())).isTrue()
        return finishedOutcome()
    }

    private suspend fun restore(): LibraryBackupOutcome {
        assertThat(libraryBackupRepository.startRestore(Uri.fromFile(backupFile).toString())).isTrue()
        return finishedOutcome()
    }

    private suspend fun finishedOutcome(): LibraryBackupOutcome {
        val finished = libraryBackupRepository.state.first { it is LibraryBackupState.Finished }
        libraryBackupRepository.dismissOutcome()
        return (finished as LibraryBackupState.Finished).outcome
    }

    /**
     * Opens [hikeId]'s Hike Detail and returns once its screen has read the hike and the switch and
     * acted on them, so a question it did not ask is one it will not ask.
     */
    private fun open(hikeId: HikeId) {
        val viewModel = HikeDetailViewModel(
            rawHikeId = hikeId.value,
            hikeRepository = hikes,
            userSettingsRepository = settings,
            offlineCountryRepository = offlineCountryRepository,
            trailWalkController = trailWalkController,
            recordingController = recordingController,
            mapClaimCoordinator = mapClaimCoordinator,
            routeHighlightState = routeHighlightState,
            trailPlacesOverlayState = trailPlacesOverlayState,
            trailPhotosOverlayState = trailPhotosOverlayState,
            photoCaptureController = photoCaptureController,
            addPlaceRequestRelay = addPlaceRequestRelay,
            trailPointSource = trailPointSource,
            trailGraphProvider = trailGraphProvider,
            routeElevationSource = routeElevationSource,
            hikeCommonsPhotoSearch = searches,
            mapProviderKeys = mapProviderKeys,
            proEntitlementRepository = proEntitlementRepository,
            launchConfigHolder = launchConfigHolder,
            // On the main looper, which this test idles, so nothing the screen reads is still in flight.
            defaultDispatcher = Dispatchers.Main,
            applicationScope = applicationScope,
            watchTrailSender = watchTrailSender,
            photoPinWords = photoPinWords,
            appReviewPrompt = appReviewPrompt,
            keptTileStore = keptTileStore
        )
        viewModels.put("detail-${viewModelCount.incrementAndGet()}", viewModel)
        idleUntil { hikes.hasAnswered(hikeId) && settings.hasAnswered() }
    }

    private fun closeAll() {
        viewModels.clear()
        idleMainLooper()
    }

    private fun idleMainLooper() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    /** Idles the main looper until [condition] holds across a whole idle, or fails at the deadline. */
    private fun idleUntil(condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_TIMEOUT_SECONDS)
        while (System.nanoTime() < deadlineNanos) {
            idleMainLooper()
            if (condition()) {
                idleMainLooper()
                if (condition()) return
            }
        }
        assertThat(condition()).isTrue()
    }

    /** The app's [HikeCommonsPhotoSearch], counting the questions Hike Detail asks it. */
    private class CountingCommonsSearch(private val real: HikeCommonsPhotoSearch) : HikeCommonsPhotoSearch {
        val asked = CopyOnWriteArrayList<HikeId>()
        val finished = AtomicInteger()

        override val isAvailable: Boolean
            get() = real.isAvailable

        override suspend fun search(hikeId: HikeId, route: List<RouteCoordinate>, keeps: () -> Boolean): Boolean {
            asked += hikeId
            return try {
                real.search(hikeId, route, keeps)
            } finally {
                finished.incrementAndGet()
            }
        }
    }

    /** The app's [HikeRepository], noting whether every reader of a hike has had its first answer. */
    private class WatchedHikeRepository(private val real: HikeRepository) : HikeRepository by real {
        private val readers = ConcurrentHashMap<HikeId, AtomicInteger>()
        private val answered = ConcurrentHashMap<HikeId, AtomicInteger>()

        fun hasAnswered(hikeId: HikeId): Boolean {
            val count = readers[hikeId]?.get() ?: 0
            return count > 0 && answered[hikeId]?.get() == count
        }

        override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
            val hikeReaders = readers.getOrPut(hikeId) { AtomicInteger() }.apply { incrementAndGet() }
            var first = true
            try {
                real.observeHike(hikeId).collect { hike ->
                    if (first) {
                        first = false
                        answered.getOrPut(hikeId) { AtomicInteger() }.incrementAndGet()
                    }
                    emit(hike)
                }
            } finally {
                // A reader gone before its first answer is waiting for nothing.
                if (first) hikeReaders.decrementAndGet()
            }
        }
    }

    /** The app's [UserSettingsRepository], noting whether every reader has had its first answer. */
    private class WatchedUserSettings(private val real: UserSettingsRepository) : UserSettingsRepository by real {
        private val readers = AtomicInteger()
        private val answered = AtomicInteger()

        fun hasAnswered(): Boolean = readers.get().let { it > 0 && answered.get() == it }

        override val userSettings: Flow<UserSettings> = flow {
            readers.incrementAndGet()
            var first = true
            try {
                real.userSettings.collect { settings ->
                    if (first) {
                        first = false
                        answered.incrementAndGet()
                    }
                    emit(settings)
                }
            } finally {
                if (first) readers.decrementAndGet()
            }
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_SECONDS = 10L
    }
}
