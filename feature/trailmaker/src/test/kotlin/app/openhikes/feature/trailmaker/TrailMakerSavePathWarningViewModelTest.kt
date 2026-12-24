package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegPath
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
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

/** A line without a path is only saved once the hiker has been told of it, whenever its leg failed. */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerSavePathWarningViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8200), name = "Thumsee", id = "a")
    private val end = TrailWaypoint.at(GeoCoordinate(47.7280, 12.8320), name = "Hut", id = "b")
    private val drafts = FakeTrailDraftRepository(StoredTrailDraft(waypoints = listOf(start, end)))
    private val hikes = FakeHikeRepository()
    private val router = FakeTrailLegRouter()
    private val mapClaims = MapClaimCoordinator()
    private val coverage = FakeTrailGraphCoverage()
    private val overlays = TrailDraftOverlayState()
    private val offline = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
    private val noPath = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
    private val bend = GeoCoordinate(47.7240, 12.8300)

    @Test
    fun aLegThatFailsWhileTheNameIsAskedIsToldBeforeTheTrailIsSaved() = runTest(testDispatcher) {
        val answer = CompletableDeferred<TrailLegSnap>()
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, answer.await()) }
        val maker = openMaker()
        nameTrail(maker)
        assertThat(maker.uiState.value.isRouting).isTrue()
        answer.complete(offline)
        advanceUntilIdle()

        maker.onConfirmSave()
        advanceUntilIdle()

        assertStoppedWithWarning(maker, offline)
        assertThat(maker.uiState.value.showNameDialog).isFalse()

        maker.onAction(TrailMakerAction.SaveWithoutPath)
        advanceUntilIdle()
        assertSavedAsNamed(maker)
    }

    @Test
    fun aLegRefusedBeforeTheNameWasAskedIsToldBeforeTheTrailIsSaved() = runTest(testDispatcher) {
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, offline) }
        val maker = openMaker()
        nameTrail(maker)

        maker.onConfirmSave()
        advanceUntilIdle()

        assertStoppedWithWarning(maker, offline)
    }

    @Test
    fun aLegThatFailsWhileTheSaveWaitsIsTold() = runTest(testDispatcher) {
        val answer = CompletableDeferred<TrailLegSnap>()
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, answer.await()) }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        runCurrent()
        assertThat(maker.uiState.value.isSaving).isTrue()

        answer.complete(noPath)
        runCurrent()

        assertStoppedWithWarning(maker, noPath)
    }

    @Test
    fun aLegThatDoesNotArriveInTimeIsTold() = runTest(testDispatcher) {
        router.handler = { _, _ -> awaitCancellation() }
        val maker = openMaker()
        nameTrail(maker)

        maker.onConfirmSave()
        advanceUntilIdle()

        assertStoppedWithWarning(maker, TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
    }

    @Test
    fun aSecondTapOnSaveIsNoAnswerToTheWarning() = runTest(testDispatcher) {
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, offline) }
        val maker = openMaker()
        nameTrail(maker)

        maker.onConfirmSave()
        maker.onConfirmSave()
        advanceUntilIdle()

        assertStoppedWithWarning(maker, offline)
    }

    @Test
    fun tryAgainAsksForTheLegAndGoesOnWithTheSave() = runTest(testDispatcher) {
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, offline) }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        val answer = CompletableDeferred<Unit>()
        router.handler = { ends, _ ->
            answer.await()
            TrailLegRoute(listOf(ends.start, bend, ends.end), distanceMeters = 1_000.0, snap = TrailLegSnap.Snapped)
        }

        maker.onAction(TrailMakerAction.RetryPathsAndSave)
        runCurrent()

        assertThat(maker.uiState.value.isSaving).isTrue()
        assertThat(maker.uiState.value.savePathWarning).isNull()
        answer.complete(Unit)
        advanceUntilIdle()
        assertSavedAsNamed(maker)
        assertThat(savedHike().route.map { it.coordinate }).contains(bend)
    }

    @Test
    fun tryAgainThatFindsNoPathEitherSaysSoAgain() = runTest(testDispatcher) {
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, offline) }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        maker.onStopSeen()
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, noPath) }

        maker.onAction(TrailMakerAction.RetryPathsAndSave)
        advanceUntilIdle()

        assertStoppedWithWarning(maker, noPath)
    }

    @Test
    fun showOnMapGoesBackToTheDrawingWithTheLegWithoutAPathFramed() = runTest(testDispatcher) {
        val beyond = TrailWaypoint.at(GeoCoordinate(47.7360, 12.8420), name = "Summit", id = "c")
        drafts.saveDraft(StoredTrailDraft(waypoints = listOf(start, end, beyond)))
        val pathless = TrailLegEnds.between(end, beyond)
        router.handler = { ends, _ ->
            TrailLegRoute.straight(ends, if (ends == pathless) noPath else TrailLegSnap.Snapped)
        }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()

        maker.onAction(TrailMakerAction.ShowLegsWithoutPath)
        advanceUntilIdle()

        assertThat(maker.uiState.value.savePathWarning).isNull()
        assertThat(maker.uiState.value.isEditingEnabled).isTrue()
        assertThat(maker.uiState.value.savedHikeId).isNull()
        val framed = mapClaims.pendingCameraCommand.value as MapCameraCommand.FitBounds
        assertThat(framed.bounds).isEqualTo(GeoBoundingBox.from(listOf(end.coordinate, beyond.coordinate)))
    }

    @Test
    fun showOnMapFramesWhatWasToldEvenOnceADownloadGaveItAPath() = runTest(testDispatcher) {
        val beyond = TrailWaypoint.at(GeoCoordinate(47.7360, 12.8420), name = "Summit", id = "c")
        drafts.saveDraft(StoredTrailDraft(waypoints = listOf(start, end, beyond)))
        val pathless = TrailLegEnds.between(end, beyond)
        router.handler = { ends, _ ->
            TrailLegRoute.straight(ends, if (ends == pathless) noPath else TrailLegSnap.Snapped)
        }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, TrailLegSnap.Snapped) }
        coverage.install(pathless)
        advanceUntilIdle()
        assertThat(maker.uiState.value.worstLegSnap).isNull()
        assertThat(maker.uiState.value.savePathWarning).isEqualTo(noPath)

        maker.onAction(TrailMakerAction.ShowLegsWithoutPath)
        advanceUntilIdle()

        val framed = mapClaims.pendingCameraCommand.value as MapCameraCommand.FitBounds
        assertThat(framed.bounds).isEqualTo(GeoBoundingBox.from(listOf(end.coordinate, beyond.coordinate)))
    }

    @Test
    fun choosingAnotherWayForALegMakesTheSaveAskAgain() = runTest(testDispatcher) {
        val beyond = TrailWaypoint.at(GeoCoordinate(47.7360, 12.8420), name = "Summit", id = "c")
        drafts.saveDraft(StoredTrailDraft(waypoints = listOf(start, end, beyond)))
        val pathless = TrailLegEnds.between(end, beyond)
        router.handler = { ends, _ ->
            if (ends == pathless) {
                TrailLegRoute.straight(ends, noPath)
            } else {
                TrailLegRoute(
                    coordinates = ends.straightCoordinates,
                    distanceMeters = ends.straightDistanceMeters,
                    snap = TrailLegSnap.Snapped,
                    alternatives = listOf(TrailLegPath(listOf(ends.start, bend, ends.end), distanceMeters = 1_000.0))
                )
            }
        }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        maker.onAction(TrailMakerAction.DismissPathWarning)

        requireNotNull(overlays.interactionHandler).onChooseAlternative(legIndex = 0, alternativeIndex = 0)
        nameTrail(maker)
        maker.onConfirmSave()
        advanceUntilIdle()

        assertStoppedWithWarning(maker, noPath)
    }

    @Test
    fun aLegToldOnceIsSavedWithoutAskingAgainUntilTheDrawingChanges() = runTest(testDispatcher) {
        val beyond = TrailWaypoint.at(GeoCoordinate(47.7360, 12.8420), name = "Summit", id = "c")
        drafts.saveDraft(StoredTrailDraft(waypoints = listOf(start, end, beyond)))
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, noPath) }
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        maker.onAction(TrailMakerAction.DismissPathWarning)
        advanceUntilIdle()
        assertThat(maker.uiState.value.savePathWarning).isNull()

        // Another leg without a path, which nobody has told the hiker of.
        maker.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()
        nameTrail(maker)
        maker.onConfirmSave()
        advanceUntilIdle()
        assertStoppedWithWarning(maker, noPath)

        maker.onAction(TrailMakerAction.DismissPathWarning)
        nameTrail(maker)
        maker.onConfirmSave()
        advanceUntilIdle()
        assertSavedAsNamed(maker)
    }

    @Test
    fun aSaveThatStorageRefusedDoesNotAskAboutTheSameLegAgain() = runTest(testDispatcher) {
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, offline) }
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        val maker = openMaker()
        nameTrail(maker)
        maker.onConfirmSave()
        maker.onAction(TrailMakerAction.SaveWithoutPath)
        advanceUntilIdle()
        assertThat(maker.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertThat(maker.uiState.value.savePathWarning).isNull()
        maker.onAction(TrailMakerAction.DismissRefusal)

        nameTrail(maker)
        maker.onConfirmSave()
        advanceUntilIdle()

        assertSavedAsNamed(maker)
    }

    @Test
    fun aLineDrawnByHandHasNothingToTell() = runTest(testDispatcher) {
        val maker = openMaker()
        maker.onAction(TrailMakerAction.ToggleSnapToPaths(false))
        nameTrail(maker)

        maker.onConfirmSave()
        advanceUntilIdle()

        assertSavedAsNamed(maker)
    }

    private fun nameTrail(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onAction(TrailMakerAction.UpdateNameDraft(NAME))
    }

    private suspend fun assertStoppedWithWarning(maker: TrailMakerViewModel, snap: TrailLegSnap) {
        with(maker.uiState.value) {
            assertThat(savePathWarning).isEqualTo(snap)
            assertThat(hasUnseenStop).isTrue()
            assertThat(isEditingEnabled).isTrue()
            assertThat(savedHikeId).isNull()
        }
        assertThat(hikes.hikes.first()).isEmpty()
    }

    private suspend fun assertSavedAsNamed(maker: TrailMakerViewModel) {
        val saved = savedHike()
        assertThat(maker.uiState.value.savedHikeId).isEqualTo(saved.id)
        assertThat(maker.uiState.value.savePathWarning).isNull()
        assertThat(saved.title).isEqualTo(NAME)
    }

    private suspend fun savedHike(): Hike = requireNotNull(hikes.observeHike(hikes.hikes.first().single().id).first())

    private fun TestScope.openMaker(): TrailMakerViewModel {
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = coverage,
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = mapClaims,
            trailDraftOverlayState = overlays,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return maker
    }

    private companion object {
        const val NAME = "Thumsee to the Hut"
    }
}
