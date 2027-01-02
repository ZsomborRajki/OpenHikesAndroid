package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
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
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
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
 * A drawing that was saved as a hike but could not be cleared, opened again once Android has closed
 * the app: only what was stored can still tell that it is a hike already.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerSavedDrawingAfterRestartViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val drawn = StoredTrailDraft(
        waypoints = listOf(
            TrailWaypoint.at(GeoCoordinate(47.7200, 12.8300), name = "Thumsee", id = "a"),
            TrailWaypoint.at(GeoCoordinate(47.7240, 12.8300), id = "b")
        )
    )
    private val drafts = FakeTrailDraftRepository(drawn)
    private val hikes = FakeHikeRepository()
    private val router = FakeTrailLegRouter()
    private var stopName: String? = null
    private lateinit var overlayState: TrailDraftOverlayState

    @Test
    fun savingItAgainFinishesTheClearAndAddsNoSecondHike() = runTest(testDispatcher) {
        val saved = saveWithoutClearing()

        val reopened = openMakerAfterRestart()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()
        assertThat(reopened.uiState.value.showNameDialog).isFalse()
        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        reopened.onRetryClose()
        advanceUntilIdle()

        assertThat(reopened.uiState.value.savedHikeId).isEqualTo(saved)
        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(drafts.currentStoredDraft).isEqualTo(StoredTrailDraft.Empty)
    }

    @Test
    fun aStopNameStoredSinceDoesNotMakeItUnsaved() = runTest(testDispatcher) {
        saveWithoutClearing()
        stopName = "Hut"
        openMakerAfterRestart()
        assertThat(drafts.currentStoredDraft.waypoints.map { it.name }).containsExactly("Thumsee", "Hut").inOrder()

        val reopened = openMakerAfterRestart()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()

        assertThat(reopened.uiState.value.showNameDialog).isFalse()
        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
    }

    @Test
    fun aDrawingChangedSinceIsSavedAsAHikeOfItsOwn() = runTest(testDispatcher) {
        val saved = saveWithoutClearing()
        val reopened = openMakerAfterRestart()
        requireNotNull(overlayState.interactionHandler).onDropPin(GeoCoordinate(47.7300, 12.8400), legEnds = null)
        reopened.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        save(reopened)
        advanceUntilIdle()

        assertThat(hikes.hikes.first()).hasSize(2)
        assertThat(reopened.uiState.value.savedHikeId).isNotNull()
        assertThat(reopened.uiState.value.savedHikeId).isNotEqualTo(saved)
        assertThat(drafts.currentStoredDraft).isEqualTo(StoredTrailDraft.Empty)
    }

    @Test
    fun aDrawingWhoseHikeWasDeletedIsSavedAnew() = runTest(testDispatcher) {
        hikes.deleteHike(saveWithoutClearing())
        val reopened = openMakerAfterRestart()

        save(reopened)
        advanceUntilIdle()

        assertThat(reopened.uiState.value.savedHikeId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(drafts.currentStoredDraft).isEqualTo(StoredTrailDraft.Empty)
    }

    @Test
    fun aDrawingWhoseHikeWasNeverWrittenIsUnsaved() = runTest(testDispatcher) {
        // Android closed the app between the two: the drawing names a hike there never was.
        drafts.saveDraft(drawn.copy(savedAs = HikeId("never-written")))
        val reopened = openMakerAfterRestart()

        save(reopened)
        advanceUntilIdle()

        assertThat(reopened.uiState.value.savedHikeId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(drafts.currentStoredDraft).isEqualTo(StoredTrailDraft.Empty)
    }

    @Test
    fun saveTappedBeforeThePathsAreBackWaitsForThemAndFindsTheHike() = runTest(testDispatcher) {
        saveWithoutClearing()
        val paths = CompletableDeferred<Unit>()
        router.handler = { ends, _ ->
            paths.await()
            TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
        }
        val reopened = openMakerAfterRestart()

        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        // A second tap meanwhile asks nothing more.
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()
        assertThat(reopened.uiState.value.showNameDialog).isFalse()
        assertThat(reopened.uiState.value.holdsBack).isTrue()
        paths.complete(Unit)
        runCurrent()

        assertThat(reopened.uiState.value.showNameDialog).isFalse()
        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        assertThat(reopened.uiState.value.holdsBack).isFalse()
    }

    @Test
    fun pathsThatNeverArriveStillLeadToTheNameQuestion() = runTest(testDispatcher) {
        saveWithoutClearing()
        router.handler = { _, _ -> awaitCancellation() }
        val reopened = openMakerAfterRestart()

        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        advanceUntilIdle()

        assertThat(reopened.uiState.value.showNameDialog).isTrue()
        assertThat(reopened.uiState.value.holdsBack).isFalse()
    }

    @Test
    fun aDrawingWhoseHikeIsGoneIsNamedWithoutWaitingForPaths() = runTest(testDispatcher) {
        hikes.deleteHike(saveWithoutClearing())
        router.handler = { _, _ -> awaitCancellation() }
        val reopened = openMakerAfterRestart()

        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()

        assertThat(reopened.uiState.value.showNameDialog).isTrue()
    }

    @Test
    fun theAppClosedBetweenTheHikeAndTheClearLeavesADrawingKnownToBeSaved() = runTest(testDispatcher) {
        val process = SupervisorJob()
        val writingHike = CompletableDeferred<Unit>()
        hikes.drawnTrailSaveGate = writingHike
        save(openMakerAfterRestart(process))
        // The fake writes the hike before its gate, so this ends the app with the clear still to come.
        process.cancel()
        advanceUntilIdle()
        hikes.drawnTrailSaveGate = null
        assertThat(drafts.currentStoredDraft.savedAs).isEqualTo(hikes.hikes.first().single().id)

        val reopened = openMakerAfterRestart()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()

        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
    }

    /** The hike is written, and the phone is too full by the time its drawing is to be cleared. */
    private suspend fun TestScope.saveWithoutClearing(): HikeId {
        val writingHike = CompletableDeferred<Unit>()
        hikes.drawnTrailSaveGate = writingHike
        save(openMakerAfterRestart())
        drafts.writeFailure = IOException("Disk full")
        writingHike.complete(Unit)
        advanceUntilIdle()
        drafts.writeFailure = null
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
        return hikes.hikes.first().single().id
    }

    private fun TestScope.save(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()
        assertThat(maker.uiState.value.showNameDialog).isTrue()
        maker.onConfirmSave()
        runCurrent()
    }

    /** An editor of a new process: of the one before, only the stored drawing and the hikes are left. */
    private fun TestScope.openMakerAfterRestart(process: Job = SupervisorJob()): TrailMakerViewModel {
        overlayState = TrailDraftOverlayState()
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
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
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(process + testDispatcher)),
            placeSources = TrailMakerPlaceSources(
                trailPointSource = FakeTrailPointSource(),
                overlayState = TrailPlacesOverlayState(),
                cameraTracker = MapCameraTracker(),
                commonsPhotoSource = FakeCommonsPhotoSource(),
                photoStaging = TemporaryPhotoStaging()
            ),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return maker
    }
}
