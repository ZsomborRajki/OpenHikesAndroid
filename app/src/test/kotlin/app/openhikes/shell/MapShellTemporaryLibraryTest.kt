package app.openhikes.shell

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.data.PhotoStagingManager
import app.openhikes.core.data.StagedPlacePhotoStore
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.navigation.MapHomeRoute
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A launch whose library could not be opened says so once it is known, and leaves the photos on
 * disk alone: the temporary library has none, which a sweep would read as every photo orphaned. Nor
 * does its emptiness make the hiker a new one, which first-run tips would keep for later launches.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapShellTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aTemporaryLibraryIsSaidUntilDismissedAndSweepsNoPhotos() = runTest {
        val hikes = FakeHikeRepository()
        val shell = shellViewModel(hikes) { LibraryStorageState.TEMPORARY }

        advanceUntilIdle()

        assertThat(shell.showsTemporaryLibraryNotice.value).isTrue()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(0)

        shell.onDismissTemporaryLibraryNotice()

        assertThat(shell.showsTemporaryLibraryNotice.value).isFalse()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(0)
    }

    /** With no storage left the library opens on some launches and not on others: both say why nothing is saved. */
    @Test
    fun aFullPhoneIsSaidWhicheverWayTheLibraryOpenedUntilDismissed() = runTest {
        for (state in LibraryStorageState.entries) {
            val shell = shellViewModel(
                FakeHikeRepository(),
                libraryStorage = object : LibraryStorage {
                    override suspend fun open() = state
                    override suspend fun isPhoneFull() = true
                }
            )
            advanceUntilIdle()

            assertThat(shell.showsFullPhoneNotice.value).isTrue()
            assertThat(shell.showsTemporaryLibraryNotice.value).isEqualTo(state == LibraryStorageState.TEMPORARY)

            shell.onDismissTemporaryLibraryNotice()

            assertThat(shell.showsFullPhoneNotice.value).isFalse()
            assertThat(shell.showsTemporaryLibraryNotice.value).isFalse()
        }
    }

    /** Told in parts, the hiker could dismiss the first and never read why nothing can be saved. */
    @Test
    fun nothingIsSaidBeforeAllThatIsWrongIsKnown() = runTest {
        val recovery = CompletableDeferred<Boolean>()
        val shell = shellViewModel(
            FakeHikeRepository(),
            libraryStorage = object : LibraryStorage {
                override suspend fun open() = LibraryStorageState.TEMPORARY
                override suspend fun isPhoneFull() = true
                override suspend fun canRecoverCorruption() = recovery.await()
            }
        )
        advanceUntilIdle()
        assertThat(shell.showsFullPhoneNotice.value).isNull()
        assertThat(shell.showsTemporaryLibraryNotice.value).isFalse()

        recovery.complete(true)
        advanceUntilIdle()

        assertThat(shell.showsFullPhoneNotice.value).isTrue()
        assertThat(shell.showsTemporaryLibraryNotice.value).isTrue()
        assertThat(shell.canRecoverLibrary.value).isTrue()
    }

    @Test
    fun cancellingTheRecoveryPickerLeavesTheNoticeAndNeverStartsRestore() = runTest {
        val backup = FakeLibraryBackupRepository()
        val shell = shellViewModel(
            FakeHikeRepository(),
            libraryBackupRepository = backup,
            libraryStorage = object : LibraryStorage {
                override suspend fun open() = LibraryStorageState.TEMPORARY
                override suspend fun canRecoverCorruption() = true
            }
        )
        advanceUntilIdle()

        shell.onRecoverySourcePicked(null)
        assertThat(shell.canRecoverLibrary.value).isTrue()
        assertThat(shell.showsTemporaryLibraryNotice.value).isTrue()
        assertThat(backup.recoveryUris).isEmpty()

        shell.onRecoverySourcePicked("content://picked/recovery.zip")
        assertThat(backup.recoveryUris).containsExactly("content://picked/recovery.zip")
    }

    @Test
    fun aLibraryOnDiskSaysNothingAndSweepsOrphanedPhotos() = runTest {
        val hikes = FakeHikeRepository()
        val shell = shellViewModel(hikes) { LibraryStorageState.DURABLE }

        advanceUntilIdle()

        assertThat(shell.showsTemporaryLibraryNotice.value).isFalse()
        assertThat(shell.showsFullPhoneNotice.value).isFalse()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(1)
    }

    /** Add Place drafts a dead process left behind are no library state, so they go either way. */
    @Test
    fun aTemporaryLibraryStillSweepsAddPlaceDraftsADeadProcessLeft() = runTest {
        val stagingDir = tempFolder.newFolder("staged_place_photos")
        val leftover = File(stagingDir, "staged-dead-process.img").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val stagedStore = DiskStagedPlacePhotoStore(
            rootDir = stagingDir,
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = backgroundScope,
            ioDispatcher = mainDispatcherRule.testDispatcher
        )
        val hikes = FakeHikeRepository()

        shellViewModel(hikes, stagedPlacePhotoStore = stagedStore) { LibraryStorageState.TEMPORARY }
            .syncBackStack(listOf(MapHomeRoute))
        advanceUntilIdle()

        assertThat(leftover.exists()).isFalse()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(0)
    }

    /** Nor are the Commons photos a dead process staged, and a second window leaves the first's alone. */
    @Test
    fun aTemporaryLibraryStillSweepsCommonsPhotosADeadProcessLeft() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val leftover = CommunityStagingManager(context, mainDispatcherRule.testDispatcher).createVisitDirectory("area")
        val staging = CommunityStagingManager(context, mainDispatcherRule.testDispatcher)

        shellViewModel(FakeHikeRepository(), communityStagingManager = staging) { LibraryStorageState.TEMPORARY }
        advanceUntilIdle()
        assertThat(leftover.exists()).isFalse()

        val inUse = staging.createVisitDirectory("area")
        shellViewModel(FakeHikeRepository(), communityStagingManager = staging) { LibraryStorageState.TEMPORARY }
        advanceUntilIdle()
        assertThat(inUse.exists()).isTrue()
    }

    /** Nor are an ended import's copies of photos, which may be what fills a phone too full to open the library. */
    @Test
    fun aTemporaryLibraryStillSweepsPhotosAnEndedImportLeft() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val leftover = File(context.cacheDir, "${PhotoStagingManager.ARCHIVES_DIR_NAME}/ended/photo-0").apply {
            checkNotNull(parentFile).mkdirs()
            writeText("x")
        }
        val staging = PhotoStagingManager(context, mainDispatcherRule.testDispatcher)

        shellViewModel(FakeHikeRepository(), photoStagingManager = staging) { LibraryStorageState.TEMPORARY }
        advanceUntilIdle()

        assertThat(leftover.exists()).isFalse()
    }

    @Test
    fun aTemporaryLibraryNeverMakesTheHikerANewOne() = runTest {
        val tips = FakeFirstRunTipsRepository(initialEnabled = true)
        shellViewModel(FakeHikeRepository(), firstRunTips = tips) { LibraryStorageState.TEMPORARY }

        advanceUntilIdle()
        tips.onCreationPillUsed(FirstRunTip.RECORD_HIKE)

        // The stand-in's empty library says nothing about the hikes kept on disk: a tap on Record
        // would otherwise keep the hiker as a new one, and the creation tips, at every later launch.
        assertThat(tips.state.value.audience.isNewHiker).isFalse()
    }

    @Test
    fun recordingFromAnEmptyLibraryOnDiskMakesTheHikerANewOne() = runTest {
        val tips = FakeFirstRunTipsRepository(initialEnabled = true)
        shellViewModel(FakeHikeRepository(), firstRunTips = tips) { LibraryStorageState.DURABLE }

        advanceUntilIdle()
        tips.onCreationPillUsed(FirstRunTip.RECORD_HIKE)

        assertThat(tips.state.value.audience.isNewHiker).isTrue()
    }

    /**
     * The recording on such a launch becomes a hike only when a later launch saves it, so the map
     * has no hike to add a place to meanwhile.
     */
    @Test
    fun aRecordingOnATemporaryLaunchIsNoHikeToAddPlacesTo() = runTest {
        val recording = FakeRecordingController().apply { keepsStopsUnsaved = true }
        val shell = shellViewModel(FakeHikeRepository(), recording = recording) { LibraryStorageState.TEMPORARY }
        val collector = backgroundScope.launch { shell.activeRecordingHikeId.collect {} }

        recording.start()
        advanceUntilIdle()

        assertThat(recording.state.value.isActive).isTrue()
        assertThat(shell.activeRecordingHikeId.value).isNull()
        collector.cancel()
    }

    @Test
    fun aRecordingOnALaunchThatOpenedTheLibraryIsTheHikePlacesJoin() = runTest {
        val recording = FakeRecordingController()
        val shell = shellViewModel(FakeHikeRepository(), recording = recording) { LibraryStorageState.DURABLE }
        val collector = backgroundScope.launch { shell.activeRecordingHikeId.collect {} }

        recording.start()
        advanceUntilIdle()

        assertThat(shell.activeRecordingHikeId.value).isEqualTo(recording.state.value.sessionId?.let(::HikeId))
        collector.cancel()
    }

    private fun shellViewModel(
        hikes: FakeHikeRepository,
        firstRunTips: FakeFirstRunTipsRepository = FakeFirstRunTipsRepository(),
        recording: FakeRecordingController = FakeRecordingController(),
        stagedPlacePhotoStore: StagedPlacePhotoStore? = null,
        communityStagingManager: CommunityStagingManager? = null,
        photoStagingManager: PhotoStagingManager? = null,
        libraryBackupRepository: FakeLibraryBackupRepository? = null,
        libraryStorage: LibraryStorage
    ) = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = hikes,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = firstRunTips,
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = recording,
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt(),
        libraryStorage = libraryStorage,
        libraryBackupRepository = libraryBackupRepository,
        stagedPlacePhotoStore = stagedPlacePhotoStore,
        communityStagingManager = communityStagingManager,
        photoStagingManager = photoStagingManager
    )
}
