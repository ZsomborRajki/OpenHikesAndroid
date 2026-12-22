package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PhotoMetadataCodec
import app.openhikes.core.data.SeededPhotoGenerator
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapShellPhotoCaptureTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun cameraCaptureResolvesRecordingAnchorWithExifShutterTimeAndFallsBackWhenExifAbsent() = runTest {
        val recordingController = FakeRecordingController()
        recordingController.start()
        val recordingHikeId = HikeId(requireNotNull(recordingController.state.value.sessionId))
        val exifShutterMillis = 1_781_510_460_000L
        val callbackFallbackMillis = 1_781_510_700_000L
        val exifPoint = GeoCoordinate(47.7185, 12.8318)
        val fallbackPoint = GeoCoordinate(47.7215, 12.8350)
        recordingController.photoCoordinateLookup = { shutterMillis ->
            when (shutterMillis) {
                exifShutterMillis -> exifPoint
                callbackFallbackMillis -> fallbackPoint
                else -> null
            }
        }
        val repo = FakeHikeRepository(listOf(recordingDraftHike(recordingHikeId)))
        val viewModel = createShellViewModel(repo, recordingController)

        viewModel.onCameraPhotoCaptured(
            hikeId = recordingHikeId,
            placeId = null,
            bytes = createExifStampedJpeg(exifShutterMillis),
            fallbackCapturedAtMillis = callbackFallbackMillis
        )
        advanceUntilIdle()

        val firstPhoto = repo.observeHike(recordingHikeId).first()!!.photos.single()
        assertThat(recordingController.lastPhotoCoordinateShutterMillis).isEqualTo(exifShutterMillis)
        assertThat(firstPhoto.capturedAtEpochMillis).isEqualTo(exifShutterMillis)
        assertThat(firstPhoto.coordinate).isEqualTo(exifPoint)

        // When EXIF omits capture time, callback fallback timestamp is used for anchor and saved time.
        viewModel.onCameraPhotoCaptured(
            hikeId = recordingHikeId,
            placeId = null,
            bytes = SeededPhotoGenerator.generateJpeg(2),
            fallbackCapturedAtMillis = callbackFallbackMillis
        )
        advanceUntilIdle()

        val photos = repo.observeHike(recordingHikeId).first()!!.photos
        assertThat(photos).hasSize(2)
        val secondPhoto = photos.last()
        assertThat(recordingController.lastPhotoCoordinateShutterMillis).isEqualTo(callbackFallbackMillis)
        assertThat(secondPhoto.capturedAtEpochMillis).isEqualTo(callbackFallbackMillis)
        assertThat(secondPhoto.coordinate).isEqualTo(fallbackPoint)
    }

    @Test
    fun aRecordingPhotoTakenAroundAClockChangeIsSavedWithoutAPosition() = runTest {
        val recordingController = FakeRecordingController()
        recordingController.start()
        val hikeId = HikeId(requireNotNull(recordingController.state.value.sessionId))
        recordingController.photoCoordinateLookup = { GeoCoordinate(47.7185, 12.8318) }
        val repo = FakeHikeRepository(listOf(recordingDraftHike(hikeId)))
        val viewModel = createShellViewModel(repo, recordingController)

        viewModel.onCameraPhotoCaptured(
            hikeId = hikeId,
            placeId = null,
            bytes = createExifStampedJpeg(1_781_510_460_000L),
            fallbackCapturedAtMillis = 1_781_506_860_000L,
            clockChanged = true
        )
        advanceUntilIdle()

        val photo = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(photo.capturedAtEpochMillis).isEqualTo(1_781_510_460_000L)
        assertThat(photo.coordinate).isNull()
    }

    @Test
    fun cameraCaptureSavesToOriginalHikeAndPlaceWithLibraryOptInAfterOpeningAnotherHike() = runTest {
        val hikeA = HikeId("hike-original")
        val hikeB = HikeId("hike-other")
        val placeA = TrailPoint(
            id = "place-original",
            hikeId = hikeA,
            coordinate = GeoCoordinate(47.721, 12.833),
            name = "Lookout"
        )
        val placeB = TrailPoint(
            id = "place-other",
            hikeId = hikeB,
            coordinate = GeoCoordinate(47.730, 12.840),
            name = "Summit"
        )
        val repo = FakeHikeRepository(
            listOf(
                recordingDraftHike(hikeA).copy(isRecording = false, places = listOf(placeA)),
                recordingDraftHike(hikeB).copy(isRecording = false, places = listOf(placeB))
            )
        )
        val settings = FakeUserSettingsRepository(UserSettings(savePhotosToLibrary = true))
        val photoController = PhotoCaptureController()
        val viewModel = createShellViewModel(repo, FakeRecordingController(), settings, photoController)
        val fallbackMillis = 1_781_520_000_000L

        // Simulate hiker opening Hike B before Hike A's capture is handed off and saved.
        viewModel.syncBackStack(listOf("home", "hike-b"))
        photoController.registerSubject(
            PhotoCaptureSubject(routeKey = "hike-b", depth = 1, hikeId = hikeB, placeId = placeB.id)
        )

        viewModel.onCameraCaptureBusyChanged(true)
        assertThat(photoController.isBusy.value).isTrue()

        viewModel.onCameraPhotoCaptured(
            hikeId = hikeA,
            placeId = placeA.id,
            bytes = SeededPhotoGenerator.generateJpeg(3),
            fallbackCapturedAtMillis = fallbackMillis
        )
        viewModel.onCameraCaptureBusyChanged(false)
        assertThat(photoController.isBusy.value).isTrue()

        advanceUntilIdle()

        val savedOnA = repo.observeHike(hikeA).first()!!.photos.single()
        assertThat(savedOnA.placeId).isEqualTo(placeA.id)
        assertThat(savedOnA.coordinate).isEqualTo(placeA.coordinate)
        assertThat(savedOnA.capturedAtEpochMillis).isEqualTo(fallbackMillis)
        assertThat(repo.mirroredCameraPhotoIds).containsExactly(savedOnA.id)
        assertThat(repo.observeHike(hikeB).first()!!.photos).isEmpty()
        assertThat(photoController.isBusy.value).isFalse()
    }

    @Test
    fun librarySelectionForwardsSingleBatchAndHonorsCancellationEpoch() = runTest {
        val hikeId = HikeId("hike-batch")
        val fakeRepo = FakeHikeRepository(listOf(recordingDraftHike(hikeId).copy(isRecording = false)))
        val uris = listOf("content://picker/1", "content://picker/2", "content://picker/3")
        uris.forEachIndexed { index, uri ->
            fakeRepo.registerPickedPhotoUriForTest(
                uriString = uri,
                bytes = SeededPhotoGenerator.generateJpeg(index + 1),
                assetId = "asset-$index"
            )
        }
        val photoController = PhotoCaptureController()
        var batchCalls = 0
        val spyRepo = object : HikeRepository by fakeRepo {
            override suspend fun addPickedPhotoUris(
                hikeId: HikeId,
                uriStrings: List<String>,
                placeId: String?,
                fallbackCoordinate: suspend () -> GeoCoordinate?,
                shouldContinue: () -> Boolean
            ): List<Result<HikePhoto>> {
                batchCalls += 1
                var count = 0
                return fakeRepo.addPickedPhotoUris(
                    hikeId = hikeId,
                    uriStrings = uriStrings,
                    placeId = placeId,
                    fallbackCoordinate = fallbackCoordinate,
                    shouldContinue = {
                        if (count++ == 1) {
                            photoController.syncBackStack(listOf("home"))
                        }
                        shouldContinue()
                    }
                )
            }
        }
        val viewModel = createShellViewModel(
            repo = spyRepo,
            recordingController = FakeRecordingController(),
            photoCaptureController = photoController
        )

        viewModel.onLibraryPhotosPicked(hikeId = hikeId, placeId = null, uriStrings = uris)
        advanceUntilIdle()

        assertThat(batchCalls).isEqualTo(1)
        assertThat(fakeRepo.observeHike(hikeId).first()!!.photos).hasSize(1)
        assertThat(photoController.isBusy.value).isFalse()
    }

    private fun createExifStampedJpeg(capturedAtEpochMillis: Long): ByteArray {
        val stampedFile = File.createTempFile("shell-camera-exif-", ".jpg")
        return try {
            stampedFile.writeBytes(SeededPhotoGenerator.generateJpeg(1))
            assertThat(
                PhotoMetadataCodec.stampCaptureMetadata(
                    file = stampedFile,
                    capturedAtEpochMillis = capturedAtEpochMillis,
                    coordinate = null,
                    zone = ZoneOffset.UTC
                )
            ).isTrue()
            stampedFile.readBytes()
        } finally {
            stampedFile.delete()
        }
    }

    private fun recordingDraftHike(hikeId: HikeId): Hike = Hike(
        id = hikeId,
        title = "Recording Draft",
        distanceMeters = 0.0,
        dateEpochMillis = 1_781_510_400_000L,
        isRecording = true
    )

    private fun createShellViewModel(
        repo: HikeRepository,
        recordingController: FakeRecordingController,
        userSettingsRepository: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        photoCaptureController: PhotoCaptureController = PhotoCaptureController()
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = userSettingsRepository,
        hikeRepository = repo,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = recordingController,
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = app.openhikes.core.map.CommunityOverlayState(),
        photoCaptureController = photoCaptureController,
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )
}
