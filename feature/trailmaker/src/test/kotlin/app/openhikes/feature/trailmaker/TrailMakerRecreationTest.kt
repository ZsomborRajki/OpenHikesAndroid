package app.openhikes.feature.trailmaker

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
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
 * Turning the phone, folding it, or a change of theme while Trail Maker saves or closes: the activity
 * is another one by the time that ends, with a back stack of its own, and that is the one that moves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerRecreationTest {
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
    private var draftRepository: TrailDraftRepository = drafts
    private val hikes = FakeHikeRepository()
    private val router = FakeTrailLegRouter()
    private lateinit var viewModel: TrailMakerViewModel

    /** One for each activity there has been, over the back stack that activity shows. */
    private val navigators = mutableListOf<OpenHikesNavigator>()

    @After
    fun tearDown() {
        writeScope.cancel()
    }

    @Test
    fun aSaveThatEndsOnAnotherActivityOpensTheHikeThereOnce() {
        startGatedSave()

        recreate()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).assertIsNotEnabled()
        gate.complete(Unit)

        waitUntilShown { shown().last() is HikeDetailRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikeId())).inOrder()
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        assertThat(navigators).hasSize(2)
        assertThat(navigators.first().backStack.toList())
            .containsExactly(MapHomeRoute, RecordingRoute, TrailMakerRoute)
            .inOrder()

        // Left and turned again: it was opened, and does not come back.
        composeRule.runOnIdle { navigators.last().pop() }
        recreate()
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
    }

    @Test
    fun aSaveThatEndsWhileNoActivityIsShownOpensTheHikeOnTheNextOne() {
        startGatedSave()
        composeRule.mainClock.autoAdvance = false
        gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        // Done, and not one frame drawn since: the activity goes before it could open the hike.
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        assertThat(shown().last()).isEqualTo(TrailMakerRoute)

        composeRule.mainClock.autoAdvance = true
        recreate()

        waitUntilShown { shown().last() is HikeDetailRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikeId())).inOrder()
    }

    @Test
    fun aRequestThatWaitedForTheSaveIsCarriedOutOnTheNewActivity() {
        startGatedSave()
        composeRule.runOnIdle { navigators.last().returnTo(RecordingRoute) }

        recreate()
        assertThat(shown().last()).isEqualTo(TrailMakerRoute)
        gate.complete(Unit)

        waitUntilShown { shown().last() == RecordingRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(navigators.last().backRequestedOn).isNull()
    }

    @Test
    fun aDiscardThatEndsOnAnotherActivityClosesTrailMakerThere() {
        draftRepository = object : TrailDraftRepository by drafts {
            override suspend fun clearDraft(): Result<Unit> {
                gate.await()
                return drafts.clearDraft()
            }
        }
        openTrailMaker()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_DISCARD).performClick()
        waitUntilShown { viewModel.uiState.value.isClosing }

        recreate()
        assertThat(shown().last()).isEqualTo(TrailMakerRoute)
        gate.complete(Unit)

        waitUntilShown { shown().last() == RecordingRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aSaveThatFailsOnAnotherActivitySaysSoThereAndTryAgainOpensTheHike() {
        drafts.writeFailure = IOException("Disk full")
        startGatedSave()

        recreate()
        gate.complete(Unit)

        waitUntilShown { viewModel.uiState.value.closeFailure != null }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_DIALOG).assertIsDisplayed()
        recreate()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_DIALOG).assertIsDisplayed()
        drafts.writeFailure = null
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_RETRY).performClick()

        waitUntilShown { shown().last() is HikeDetailRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikeId())).inOrder()
    }

    @Test
    fun aSaveStoppedByALegWithNoPathSaysSoOnEachActivityUntilItIsAnswered() {
        router.handler = { ends, _ ->
            gate.await()
            TrailLegRoute.straight(ends, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        }
        openTrailMaker()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
        waitUntilShown { viewModel.uiState.value.isSaving }

        recreate()
        gate.complete(Unit)
        waitUntilShown { viewModel.uiState.value.savePathWarning != null }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG).assertIsDisplayed()
        recreate()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE).performClick()

        waitUntilShown { shown().last() is HikeDetailRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, RecordingRoute, HikeDetailRoute(savedHikeId())).inOrder()
    }

    private fun startGatedSave() {
        hikes.drawnTrailSaveGate = gate
        openTrailMaker()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
        waitUntilShown { viewModel.uiState.value.isSaving }
    }

    private fun shown(): List<NavKey> = navigators.last().backStack.toList()

    private fun savedHikeId(): HikeId = runBlocking { hikes.hikes.first() }.single().id

    private fun openTrailMaker() {
        showBackStack()
        waitUntilShown { viewModel.uiState.value.let { it.canBeSaved && it.isEditingEnabled } }
    }

    private fun recreate() {
        composeRule.activityRule.scenario.recreate()
        showBackStack()
        composeRule.waitForIdle()
    }

    /** Runs what the ViewModel posted to the main looper between two looks at [condition]. */
    private fun waitUntilShown(condition: () -> Boolean) {
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        composeRule.waitForIdle()
    }

    /** The back stack as the shell shows it, saved and restored with the activity it is shown in. */
    private fun showBackStack() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val backStack = rememberNavBackStack(MapHomeRoute, RecordingRoute, TrailMakerRoute)
                val returnDepth = rememberSaveable { mutableIntStateOf(0) }
                val navigator = remember {
                    OpenHikesNavigator(backStack, returnDepthState = returnDepth).also(navigators::add)
                }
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
                        entry<TrailMakerRoute> { route ->
                            TrailMakerRoute(
                                onBack = { navigator.removeRoutesMatching { it == route } },
                                onSaved = { hikeId -> navigator.replace(route, HikeDetailRoute(hikeId)) },
                                isBackRequested = navigator.backRequestedOn == route,
                                isReturnedTo = navigator.returnedTo == route,
                                onBackRequestTaken = { navigator.onBackRequestTaken(route) },
                                viewModel = viewModel { createViewModel() }
                            )
                        }
                    }.withRouteBackHandlers(navigator)
                )
            }
        }
    }

    private fun createViewModel() = TrailMakerViewModel(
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
    }
}
