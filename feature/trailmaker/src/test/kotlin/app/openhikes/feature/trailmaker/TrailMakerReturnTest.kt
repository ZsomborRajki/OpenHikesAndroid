package app.openhikes.feature.trailmaker

import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.data.TrailDraftLoadResult
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.core.ui.navigation.commitBack
import app.openhikes.core.ui.navigation.withRouteBackHandlers
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Going back past Trail Maker while a trail is being saved or its drawing cleared: Back, the header
 * arrow and a request from outside all wait for it, and the request goes on once the trail is kept,
 * or stays where the screen says why it is not. A request for a screen that is not open yet opens it
 * over Trail Maker, and the saved hike never takes its place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerReturnTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val gate = CompletableDeferred<Unit>()
    private val drafts = FakeTrailDraftRepository(
        initialDraft = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint.at(GeoCoordinate(47.7200, 12.8200), name = "Thumsee", id = "a"),
                TrailWaypoint.at(GeoCoordinate(47.7280, 12.8320), name = "Hut", id = "b")
            )
        )
    )
    private val hikes = FakeHikeRepository()
    private val router = FakeTrailLegRouter()
    private val backStack = NavBackStack<NavKey>(MapHomeRoute, RecordingRoute, TrailMakerRoute)
    private val navigator = OpenHikesNavigator(backStack)
    private val askedHike = HikeDetailRoute(HikeId("asked-for"))
    private val form = AddHikePlaceRoute(HikeId("recorded"), 47.7, 12.8)
    private lateinit var viewModel: TrailMakerViewModel

    /**
     * Runs once, as a request is about to be shown to Trail Maker: a save started here is one the
     * screen has not been drawn with yet, as when the hiker's tap lands in the same frame.
     */
    private var onRequestShown: (() -> Unit)? = null

    @After
    fun tearDown() {
        writeScope.cancel()
    }

    @Test
    fun headerBackWaitsForTheLatestEditAndOffersRetryWhenItFails() {
        val slowDrafts = object : TrailDraftRepository by drafts {
            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                gate.await()
                return drafts.saveDraft(draft)
            }
        }
        openTrailMaker(slowDrafts)
        drafts.writeFailure = IOException("Disk full")
        composeRule.runOnIdle { viewModel.onAction(TrailMakerAction.DeleteStop("b")) }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).performClick()
        assertTrailMakerIsOpen()
        assertThat(viewModel.uiState.value.isClosing).isTrue()

        gate.complete(Unit)
        waitUntilShown { viewModel.uiState.value.closeFailure == TrailDraftCloseFailure.KEEP_FOR_LATER }
        assertTrailMakerIsOpen()
        assertThat(drafts.currentStoredDraft.waypoints).hasSize(2)
        assertThat(viewModel.uiState.value.rows.count { !it.isOpen }).isEqualTo(1)

        drafts.writeFailure = null
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_RETRY).performClick()
        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        assertThat(drafts.currentStoredDraft.waypoints.single().id).isEqualTo("a")
    }

    @Test
    fun aStoredDrawingPreviewsTheRecordingAndOnlyLeavesOnCommit() {
        openTrailMaker()
        val recording = composeRule.onNodeWithText("Recording")
        recording.assertDoesNotExist()
        previewBack()
        recording.assertExists()
        assertTrailMakerIsOpen()

        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        assertTrailMakerIsOpen()
        recording.assertDoesNotExist()

        previewBack()
        recording.assertExists()
        pressBack()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        pressBack()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute)
    }

    @Test
    fun systemBackInTheFrameOfAnEditCannotLeaveBeforeTheWriteIsDurable() {
        val slowDrafts = object : TrailDraftRepository by drafts {
            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                gate.await()
                return drafts.saveDraft(draft)
            }
        }
        openTrailMaker(slowDrafts)
        drafts.writeFailure = IOException("Disk full")
        composeRule.runOnIdle {
            viewModel.onAction(TrailMakerAction.DeleteStop("b"))
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        assertTrailMakerIsOpen()
        gate.complete(Unit)
        waitUntilShown { viewModel.uiState.value.closeFailure == TrailDraftCloseFailure.KEEP_FOR_LATER }
        assertTrailMakerIsOpen()
        assertThat(drafts.currentStoredDraft.waypoints).hasSize(2)
    }

    @Test
    fun systemBackRetriesARefusedClearEvenThoughTheDrawingIsEmpty() {
        openTrailMaker()
        composeRule.runOnIdle { viewModel.onAction(TrailMakerAction.DeleteStop("b")) }
        waitUntilShown { drafts.currentStoredDraft.waypoints.size == 1 }
        drafts.writeFailure = IOException("Disk full")
        composeRule.runOnIdle { viewModel.onAction(TrailMakerAction.DeleteStop("a")) }
        assertThat(viewModel.uiState.value.isEmpty).isTrue()
        pressBack()

        waitUntilShown { viewModel.uiState.value.closeFailure == TrailDraftCloseFailure.DISCARD }
        assertTrailMakerIsOpen()
        assertThat(drafts.currentStoredDraft.waypoints).hasSize(1)

        drafts.writeFailure = null
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_RETRY).performClick()
        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun anEarlierWriteCannotReleaseARequestWhileTheLastStopIsBeingCleared() {
        val firstWrite = CompletableDeferred<Unit>()
        val slowDrafts = object : TrailDraftRepository by drafts {
            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                firstWrite.await()
                return drafts.saveDraft(draft)
            }

            override suspend fun clearDraft(): Result<Unit> {
                gate.await()
                return drafts.clearDraft()
            }
        }
        openTrailMaker(slowDrafts)
        composeRule.runOnIdle {
            viewModel.onAction(TrailMakerAction.DeleteStop("b"))
            viewModel.onAction(TrailMakerAction.DeleteStop("a"))
        }
        firstWrite.complete(Unit)
        waitUntilShown { drafts.currentStoredDraft.waypoints.size == 1 }
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        assertTrailMakerIsOpen()
        assertThat(navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        assertThat(viewModel.uiState.value.isClosing).isTrue()

        gate.complete(Unit)
        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aSaveUnderWayHoldsBackAndARequestForTheRecordingUntilTheTrailIsKept() {
        hikes.drawnTrailSaveGate = gate
        openTrailMaker()
        saveTrail()

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).assertIsNotEnabled().performClick()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        pressBack()
        assertTrailMakerIsOpen()
        // The hike is in the library already, and its drawing is still stored.
        assertThat(savedHikes()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()

        gate.complete(Unit)

        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(savedHikes()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun backAloneWaitsForTheSaveAndThenTheSavedHikeOpens() {
        hikes.drawnTrailSaveGate = gate
        openTrailMaker()
        saveTrail()
        pressBack()
        assertTrailMakerIsOpen()

        gate.complete(Unit)

        waitUntilShown { backStack.lastOrNull() is HikeDetailRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikes().single().id))
            .inOrder()
    }

    @Test
    fun aDiscardUnderWayHoldsBackAndARequestAndClosesTrailMakerOnce() {
        val slowDrafts = object : TrailDraftRepository by drafts {
            override suspend fun clearDraft(): Result<Unit> {
                gate.await()
                return drafts.clearDraft()
            }
        }
        openTrailMaker(slowDrafts)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_DISCARD).performClick()
        waitUntilShown { viewModel.uiState.value.isClosing }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).assertIsNotEnabled()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        pressBack()
        assertTrailMakerIsOpen()

        gate.complete(Unit)

        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aSaveThatFailsShowsWhyToARequestThatWaitedAndGivesBackToTheHikerAgain() {
        hikes.drawnTrailSaveGate = gate
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        openTrailMaker()
        saveTrail()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        composeRule.waitForIdle()

        gate.complete(Unit)

        waitUntilShown { viewModel.uiState.value.refusal != null }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_REFUSAL_DIALOG).assertIsDisplayed()
        assertTrailMakerIsOpen()
        assertThat(navigator.backRequestedOn).isNull()

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.trail_refusal_ok)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).assertIsEnabled()
        pressBack()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(savedHikes()).isEmpty()
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
    }

    @Test
    fun aSaveStoppedByALegWithNoPathKeepsItsWarningOnScreenForARequestThatWaited() {
        router.handler = { ends, _ ->
            gate.await()
            TrailLegRoute.straight(ends, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        }
        openTrailMaker()
        saveTrail()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        pressBack()
        assertTrailMakerIsOpen()

        gate.complete(Unit)

        waitUntilShown { viewModel.uiState.value.isEditingEnabled }
        assertTrailMakerIsOpen()
        assertThat(navigator.backRequestedOn).isNull()
        assertThat(savedHikes()).isEmpty()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG).assertIsDisplayed()

        // Seen now: the next request leaves the kept drawing as Back does.
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
    }

    @Test
    fun aStartFreshThatCannotClearTheDrawingSaysSoToARequestThatWaited() {
        drafts.loadResultOverride = TrailDraftLoadResult.Malformed(IOException("Not a drawing"))
        val slowDrafts = object : TrailDraftRepository by drafts {
            override suspend fun clearDraft(): Result<Unit> {
                gate.await()
                return Result.failure(IOException("Disk full"))
            }
        }
        openTrailMaker(slowDrafts) { restoreFailure != null }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_START_FRESH).performClick()
        waitUntilShown { viewModel.uiState.value.isClosing }
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        assertTrailMakerIsOpen()

        gate.complete(Unit)

        waitUntilShown { viewModel.uiState.value.startFreshFailed }
        assertTrailMakerIsOpen()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_START_FRESH_ERROR).assertIsDisplayed()
        assertThat(navigator.backRequestedOn).isNull()

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_CLOSE).performClick()
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
    }

    @Test
    fun aRequestThatMeetsASaveJustStartedIsStillCarriedOut() {
        hikes.drawnTrailSaveGate = gate
        onRequestShown = { viewModel.onConfirmSave() }
        openTrailMaker()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        waitUntilShown { viewModel.uiState.value.isSaving }
        assertTrailMakerIsOpen()
        assertThat(navigator.backRequestedOn).isEqualTo(TrailMakerRoute)

        gate.complete(Unit)

        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(savedHikes()).hasSize(1)
    }

    @Test
    fun aRequestGoesOnToAFormUnderTrailMakerOnceThatHasClosed() {
        backStack.add(2, form)
        openTrailMaker()

        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }

        waitUntilShown { backStack.lastOrNull() == form }
        assertThat(navigator.backRequestedOn).isEqualTo(form)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute, form).inOrder()
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
    }

    @Test
    fun aRequestGoesOnToAFormUnderTrailMakerOnceADrawingStorageRefusedIsKept() {
        var isDiskFull = true
        val refusingDrafts = object : TrailDraftRepository by drafts {
            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                if (isDiskFull) return Result.failure(IOException("Disk full"))
                gate.await()
                return drafts.saveDraft(draft)
            }
        }
        backStack.add(2, form)
        openTrailMaker(refusingDrafts)
        composeRule.runOnIdle { viewModel.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING)) }
        waitUntilShown { viewModel.uiState.value.isDrawingUnstored }
        isDiskFull = false

        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        composeRule.waitForIdle()
        assertThat(navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        gate.complete(Unit)

        waitUntilShown { backStack.lastOrNull() == form }
        assertThat(navigator.backRequestedOn).isEqualTo(form)
        assertThat(drafts.currentStoredDraft.travelMode).isEqualTo(TrailTravelMode.WALKING)
    }

    @Test
    fun aRequestThatMeetsASaveRefusedAtOnceStaysToShowWhyAndTheNextOneLeaves() {
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        onRequestShown = { viewModel.onConfirmSave() }
        openTrailMaker()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }

        waitUntilShown { viewModel.uiState.value.refusal != null }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_REFUSAL_DIALOG).assertIsDisplayed()
        assertTrailMakerIsOpen()
        assertThat(navigator.backRequestedOn).isNull()

        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
    }

    @Test
    fun aScreenOpenedOverTrailMakerAsTheSaveEndsStaysInFrontOfTheSavedHike() {
        hikes.drawnTrailSaveGate = gate
        openTrailMaker()
        saveTrail()
        composeRule.mainClock.autoAdvance = false

        composeRule.runOnUiThread {
            navigator.returnTo(askedHike)
            gate.complete(Unit)
        }
        // Trail Maker is still on its way out while the save ends.
        repeat(FRAMES_WHILE_LEAVING) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.mainClock.advanceTimeByFrame()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikes().single().id), askedHike)
            .inOrder()
    }

    @Test
    fun theSavedHikeOpensOnceTheScreenOverTrailMakerIsLeft() {
        saveUnderAnotherScreen()

        pressBack()

        waitUntilShown { backStack.lastOrNull() is HikeDetailRoute }
        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikes().single().id))
            .inOrder()
    }

    @Test
    fun aHeldBackSwipeKeepsTheNameQuestionCoveredAndFinishingItRestoresTheTypedName() {
        openTrailMaker()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).performClick()
        val name = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME)
        name.performTextInput("Hut loop")
        composeRule.runOnIdle { navigator.returnTo(askedHike) }
        composeRule.waitForIdle()

        previewBack()
        name.assertDoesNotExist()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        composeRule.waitForIdle()
        name.assertDoesNotExist()
        assertThat(backStack.lastOrNull()).isEqualTo(askedHike)
        assertThat(viewModel.nameDraft.value).isEqualTo("Hut loop")

        previewBack()
        name.assertDoesNotExist()
        pressBack()
        assertTrailMakerIsOpen()
        name.assertIsDisplayed().assertTextContains("Hut loop")
    }

    @Test
    fun aWarningThatCameUnderAnotherScreenWaitsUntilThatScreenIsLeft() {
        router.handler = { ends, _ ->
            gate.await()
            TrailLegRoute.straight(ends, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        }
        openTrailMaker()
        saveTrail()
        composeRule.runOnIdle { navigator.returnTo(askedHike) }
        composeRule.waitForIdle()
        gate.complete(Unit)
        waitUntilShown { viewModel.uiState.value.savePathWarning != null }
        val warning = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG)

        // Trail Maker is drawn under the hike's screen while the finger is still on its way.
        previewBack()
        warning.assertDoesNotExist()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        composeRule.waitForIdle()
        warning.assertDoesNotExist()
        assertThat(backStack.lastOrNull()).isEqualTo(askedHike)
        assertThat(viewModel.uiState.value.hasUnseenStop).isTrue()

        previewBack()
        pressBack()
        assertTrailMakerIsOpen()
        warning.assertIsDisplayed()
        assertThat(viewModel.uiState.value.hasUnseenStop).isFalse()
    }

    @Test
    fun aHikeDeletedFromAScreenOverTrailMakerIsNotOpenedAnyMore() {
        saveUnderAnotherScreen()
        val saved = savedHikes().single().id
        runBlocking { hikes.deleteHike(saved) }
        waitUntilShown { viewModel.uiState.value.closeCompleted }

        pressBack()

        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
    }

    @Test
    fun askingForTrailMakerAfterASaveEndedUnderAnotherScreenStartsANewTrail() {
        saveUnderAnotherScreen {
            viewModel.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
            viewModel.onAction(TrailMakerAction.ToggleDrawing)
        }

        composeRule.runOnIdle { navigator.returnTo(TrailMakerRoute) }

        assertTrailMakerIsOpen()
        with(viewModel.uiState.value) {
            assertThat(savedHikeId).isNull()
            assertThat(isEmpty).isTrue()
            assertThat(isEditingEnabled).isTrue()
            // As a newly opened one is, with nothing left of how the saved trail was made.
            assertThat(travelMode).isEqualTo(TrailTravelMode.HIKING)
            assertThat(drawing).isFalse()
        }
        pressBack()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(savedHikes()).hasSize(1)
    }

    @Test
    fun aTrailMakerAskedForWhileItStillSavesOpensTheSavedHikeAfterwards() {
        hikes.drawnTrailSaveGate = gate
        openTrailMaker()
        saveTrail()
        composeRule.runOnIdle { navigator.returnTo(askedHike) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { navigator.returnTo(TrailMakerRoute) }
        assertTrailMakerIsOpen()

        gate.complete(Unit)

        waitUntilShown { backStack.lastOrNull() is HikeDetailRoute }
        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikes().single().id))
            .inOrder()
    }

    @Test
    fun askingForTrailMakerAfterADrawingWasKeptUnderAnotherScreenGoesOnWithIt() {
        val slowDrafts = object : TrailDraftRepository by drafts {
            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                gate.await()
                return drafts.saveDraft(draft)
            }
        }
        openTrailMaker(slowDrafts)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_KEEP_LATER).performClick()
        waitUntilShown { viewModel.uiState.value.isClosing }
        composeRule.runOnIdle { navigator.returnTo(askedHike) }
        composeRule.waitForIdle()
        gate.complete(Unit)
        waitUntilShown { viewModel.uiState.value.closeCompleted }

        composeRule.runOnIdle { navigator.returnTo(TrailMakerRoute) }

        assertTrailMakerIsOpen()
        assertThat(viewModel.uiState.value.isEditingEnabled).isTrue()
        assertThat(viewModel.uiState.value.canBeSaved).isTrue()
        assertThat(drafts.currentStoredDraft.waypoints).hasSize(2)
    }

    /** The save ends with another hike's screen, as a widget opens it, all the way over Trail Maker. */
    private fun saveUnderAnotherScreen(beforeSaving: () -> Unit = {}) {
        hikes.drawnTrailSaveGate = gate
        openTrailMaker()
        composeRule.runOnIdle(beforeSaving)
        waitUntilShown { viewModel.uiState.value.canBeSaved }
        saveTrail()
        composeRule.runOnIdle { navigator.returnTo(askedHike) }
        composeRule.waitForIdle()
        gate.complete(Unit)
        waitUntilShown { viewModel.uiState.value.savedHikeId != null }
        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, TrailMakerRoute, askedHike)
            .inOrder()
    }

    private fun saveTrail() {
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
        waitUntilShown { viewModel.uiState.value.isSaving }
    }

    private fun pressBack() {
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    /** Half of a back gesture from the left edge, held there. */
    private fun previewBack() {
        composeRule.runOnIdle {
            with(composeRule.activity.onBackPressedDispatcher) {
                dispatchOnBackStarted(backEvent(progress = 0f))
                dispatchOnBackProgressed(backEvent(progress = 0.5f))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).assertExists()
    }

    private fun backEvent(progress: Float) = BackEventCompat(
        touchX = 0f,
        touchY = 0f,
        progress = progress,
        swipeEdge = BackEventCompat.EDGE_LEFT
    )

    private fun assertTrailMakerIsOpen() {
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute, TrailMakerRoute).inOrder()
    }

    private fun savedHikes(): List<HikeSummary> = runBlocking { hikes.hikes.first() }

    /** Runs what the ViewModel posted to the main looper between two looks at [condition]. */
    private fun waitUntilShown(condition: () -> Boolean) {
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        composeRule.waitForIdle()
    }

    /** The back stack as the shell shows it: an entry taken off it takes its ViewModel along. */
    private fun openTrailMaker(
        draftRepository: TrailDraftRepository = drafts,
        isReady: TrailMakerUiState.() -> Boolean = { canBeSaved && isEditingEnabled }
    ) {
        composeRule.setContent {
            NavDisplay(
                backStack = backStack,
                onBack = { navigator.commitBack() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator()
                ),
                entryProvider = entryProvider<NavKey> {
                    entry<MapHomeRoute> { Text("Home") }
                    entry<RecordingRoute> { Text("Recording") }
                    entry<HikeDetailRoute> { Text("Hike") }
                    entry<AddHikePlaceRoute> { Text("Add Place") }
                    entry<TrailMakerRoute> { route ->
                        if (navigator.backRequestedOn == route) onRequestShown?.also { onRequestShown = null }?.invoke()
                        TrailMakerRoute(
                            onBack = { navigator.removeRoutesMatching { it == route } },
                            onSaved = { hikeId -> navigator.replace(route, HikeDetailRoute(hikeId)) },
                            isBackRequested = navigator.backRequestedOn == route,
                            isReturnedTo = navigator.returnedTo == route,
                            onBackRequestTaken = { navigator.onBackRequestTaken(route) },
                            viewModel = viewModel { createViewModel(draftRepository) }
                        )
                    }
                }.withRouteBackHandlers(navigator)
            )
        }
        waitUntilShown { viewModel.uiState.value.isReady() }
    }

    private fun createViewModel(draftRepository: TrailDraftRepository) = TrailMakerViewModel(
        trailDraftRepository = draftRepository,
        hikeRepository = hikes,
        userSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        trailLegRouter = router,
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        trailGraphCoverage = FakeTrailGraphCoverage(),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        stopPlaceSearchSource = FakeStopPlaceSearchSource(),
        trailStopGround = FakeTrailStopGround(),
        stopWords = EnglishTrailStopWords,
        locationFeed = FakeLocationFeed(),
        clock = TestClock(1_780_000_000_000L),
        mapClaimCoordinator = MapClaimCoordinator(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        draftWriteCoordinator = TrailDraftWriteCoordinator(writeScope),
        placeSources = dormantPlaceSources(),
        defaultDispatcher = Dispatchers.Main
    ).also { viewModel = it }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
        const val FRAMES_WHILE_LEAVING = 5
    }
}
