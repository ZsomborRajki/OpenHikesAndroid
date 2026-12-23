package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.TrailMakerRoute
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android ends the screen while a trail is being saved, which holding Back cannot prevent. The save
 * goes on as one piece without it: the hike, its photos, and the stored drawing it was made from,
 * and an editor opened meanwhile starts from what it leaves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerSaveAfterScreenEndsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8300), name = "Thumsee", id = "a")
    private val unnamedEnd = TrailWaypoint.at(GeoCoordinate(47.7240, 12.8300), id = "b")
    private val drafts = FakeTrailDraftRepository(StoredTrailDraft(waypoints = listOf(start, unnamedEnd)))
    private val writingHike = CompletableDeferred<Unit>()
    private val hikes = FakeHikeRepository().apply { drawnTrailSaveGate = writingHike }
    private val coordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher))
    private val overlayState = TrailDraftOverlayState()
    private val placesOverlay = TrailPlacesOverlayState()
    private val staging = TemporaryPhotoStaging()
    private var stopName: String? = null
    private var savedId: HikeId? = null

    /** The activity a [TrailMakerViewModel] lives in; clearing it is Android ending the screen. */
    private var screen = ViewModelStore()

    @Test
    fun theDrawingOfAHikeAlreadyWrittenIsClearedWithoutTheScreen() = runTest(testDispatcher) {
        save(openMaker())
        assertThat(hikes.hikes.first()).hasSize(1)

        screen.clear()
        writingHike.complete(Unit)
        advanceUntilIdle()

        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        assertThat(savedId).isNull()
        assertThat(overlayState.overlay.value).isNull()
    }

    @Test
    fun anEditorOpenedDuringTheSaveLosesNothingDrawnInIt() = runTest(testDispatcher) {
        save(openMaker())
        screen.clear()

        val reopened = openMaker()
        val next = GeoCoordinate(47.7300, 12.8400)
        requireNotNull(overlayState.interactionHandler).onDropPin(next, legEnds = null)
        reopened.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        writingHike.complete(Unit)
        advanceUntilIdle()
        // The pin waited for the save with the rest of the editor, and its card is open now.
        reopened.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        assertThat(drafts.currentStoredDraft.waypoints.map { it.coordinate }).containsExactly(next)
        assertThat(reopened.uiState.value.rows.count { !it.isOpen }).isEqualTo(1)
        assertThat(hikes.hikes.first()).hasSize(1)
    }

    @Test
    fun aDrawingThatCouldNotBeClearedIsNotSavedAsASecondHikeByTheNextEditor() = runTest(testDispatcher) {
        save(openMaker())
        screen.clear()
        drafts.writeFailure = IOException("Disk full")
        writingHike.complete(Unit)
        advanceUntilIdle()
        val saved = hikes.hikes.first().single()
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()

        drafts.writeFailure = null
        // Found only now, and no change to the trail.
        stopName = "Hut"
        val reopened = openMaker()
        assertThat(drafts.currentStoredDraft.waypoints.map { it.name }).containsExactly("Thumsee", "Hut").inOrder()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)

        assertThat(reopened.uiState.value.showNameDialog).isFalse()
        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        reopened.onRetryClose(onClose = {}, onSaved = { savedId = it })
        advanceUntilIdle()
        assertThat(savedId).isEqualTo(saved.id)
        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aDrawingLeftByAHikeDeletedSinceIsSavedAnew() = runTest(testDispatcher) {
        save(openMaker())
        screen.clear()
        drafts.writeFailure = IOException("Disk full")
        writingHike.complete(Unit)
        advanceUntilIdle()
        drafts.writeFailure = null
        hikes.deleteHike(hikes.hikes.first().single().id)

        val reopened = openMaker()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)

        assertThat(reopened.uiState.value.showNameDialog).isTrue()
        assertThat(reopened.uiState.value.closeFailure).isNull()
    }

    @Test
    fun aSaveRefusedWithoutTheScreenLeavesTheDrawingToSaveAgain() = runTest(testDispatcher) {
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        save(openMaker())
        screen.clear()
        writingHike.complete(Unit)
        advanceUntilIdle()
        assertThat(hikes.hikes.first()).isEmpty()

        save(openMaker())
        advanceUntilIdle()

        assertThat(savedId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun thePhotosStayUntilTheSaveHasCopiedThemAndGoThen() = runTest(testDispatcher) {
        val maker = openMaker()
        requireNotNull(placesOverlay.claimFor(TrailMakerRoute)?.searchAreaPill).onSearchArea()
        advanceUntilIdle()
        val staged = File(requireNotNull(overlayState.overlay.value?.photoPins?.single()?.coverFilePath))
        save(maker)

        screen.clear()
        advanceUntilIdle()
        assertThat(staged.isFile).isTrue()
        writingHike.complete(Unit)
        advanceUntilIdle()

        assertThat(hikes.drawnTrailCommonsPhotos).hasSize(1)
        assertThat(hikes.drawnTrailCommonsPhotoFilesPresent).isTrue()
        assertThat(staged.exists()).isFalse()
        assertThat(staging.discarded).hasSize(1)
    }

    /** Names the trail and saves it, as far as that goes while the hike is still being written. */
    private fun TestScope.save(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave { savedId = it }
        runCurrent()
    }

    private fun TestScope.openMaker(): TrailMakerViewModel {
        val camera = MapCameraTracker().apply {
            update(MapCameraState(center = start.coordinate, zoom = SEARCHABLE_ZOOM))
        }
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(reverseNameProvider = { stopName }),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = coordinator,
            placeSources = TrailMakerPlaceSources(
                trailPointSource = FakeTrailPointSource(placesList = emptyList()),
                overlayState = placesOverlay,
                cameraTracker = camera,
                commonsPhotoSource = FakeCommonsPhotoSource(areaPhotos = listOf(photoOnTheLine)),
                photoStaging = staging
            ),
            defaultDispatcher = testDispatcher
        )
        screen = ViewModelStore().apply { put("maker", maker) }
        advanceUntilIdle()
        return maker
    }

    private val photoOnTheLine = CommonsTrailPhoto(
        id = "commons-1",
        pageId = 1,
        coordinate = GeoCoordinate(47.7220, 12.83001),
        capturedAtEpochMillis = 1_700_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/thumb/1.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:IMG_1.jpg"
            )
        )
    )

    private companion object {
        const val SEARCHABLE_ZOOM = 14.0
    }
}
