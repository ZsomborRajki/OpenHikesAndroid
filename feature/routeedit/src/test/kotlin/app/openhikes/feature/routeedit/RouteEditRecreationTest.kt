package app.openhikes.feature.routeedit

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.RouteEditRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Turning the phone, folding it, or a change of theme while Edit Route saves: the activity is another
 * one by the time the save ends, with a back stack of its own, and that is the one the editor leaves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RouteEditRecreationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val hike = walkThenDriveHike()
    private val write = CompletableDeferred<Unit>()
    private val repo = FakeHikeRepository(listOf(hike))
    private val hikeRoute = HikeDetailRoute(hike.id)
    private val editRoute = RouteEditRoute(hike.id)
    private lateinit var viewModel: RouteEditViewModel

    /** One for each activity there has been, over the back stack that activity shows. */
    private val navigators = mutableListOf<OpenHikesNavigator>()

    @Test
    fun aSaveThatEndsOnAnotherActivityClosesTheEditorThereOnce() {
        startGatedSave()

        recreate()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_BACK).assertIsNotEnabled()
        write.complete(Unit)

        waitUntilShown { shown().last() == hikeRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
        assertThat(navigators).hasSize(2)
        assertThat(navigators.first().backStack.toList()).containsExactly(MapHomeRoute, hikeRoute, editRoute).inOrder()
        assertThat(savedDistanceMeters()).isLessThan(hike.distanceMeters / 2.0)

        // Turned again: only the editor closed, and nothing else closes after it.
        recreate()
        assertThat(shown()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
    }

    @Test
    fun aSaveThatEndsWhileNoActivityIsShownClosesTheEditorOnTheNextOne() {
        startGatedSave()
        composeRule.mainClock.autoAdvance = false
        write.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        // Done, and not one frame drawn since: the activity goes before it could close the editor.
        assertThat(savedDistanceMeters()).isLessThan(hike.distanceMeters / 2.0)
        assertThat(shown().last()).isEqualTo(editRoute)

        composeRule.mainClock.autoAdvance = true
        recreate()

        waitUntilShown { shown().last() == hikeRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
    }

    @Test
    fun aRevertThatEndsOnAnotherActivityClosesTheEditorThere() {
        startGatedSave()
        write.complete(Unit)
        waitUntilShown { shown().last() == hikeRoute }
        val revert = CompletableDeferred<Unit>()
        repo.routeEditGate = revert
        composeRule.runOnIdle { navigators.last().navigate(editRoute) }
        waitUntilShown { viewModel.uiState.value.hasOriginal }
        composeRule.runOnUiThread { viewModel.onAction(RouteEditAction.RequestRevert) }
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_REVERT_CONFIRM).performClick()
        waitUntilShown { viewModel.uiState.value.isSaving }

        recreate()
        revert.complete(Unit)

        waitUntilShown { shown().last() == hikeRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
        assertThat(savedDistanceMeters()).isWithin(0.1).of(hike.distanceMeters)
    }

    @Test
    fun aRequestThatWaitedForTheSaveIsCarriedOutOnTheNewActivity() {
        startGatedSave()
        composeRule.runOnIdle { navigators.last().returnTo(hikeRoute) }

        recreate()
        assertThat(shown().last()).isEqualTo(editRoute)
        write.complete(Unit)

        waitUntilShown { shown().last() == hikeRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
        assertThat(navigators.last().backRequestedOn).isNull()
    }

    @Test
    fun aSaveRefusedOnAnotherActivitySaysSoThereAndTheNextOneClosesTheEditor() {
        repo.nextRouteEditRefusal = RouteEditRefusal.NOT_SAVED
        startGatedSave()

        recreate()
        write.complete(Unit)

        waitUntilShown { viewModel.uiState.value.refusal != null }
        assertThat(shown().last()).isEqualTo(editRoute)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.route_edit_ok)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_SAVE).performClick()

        waitUntilShown { shown().last() == hikeRoute }
        assertThat(shown()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
        assertThat(savedDistanceMeters()).isLessThan(hike.distanceMeters / 2.0)
    }

    private fun startGatedSave() {
        repo.routeEditGate = write
        showBackStack()
        waitUntilShown { viewModel.uiState.value.trailingCarriedOfferMeters != null }
        composeRule.runOnUiThread { viewModel.onAction(RouteEditAction.RemoveCarriedEnd) }
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_SAVE).performClick()
        waitUntilShown { viewModel.uiState.value.isSaving }
    }

    private fun shown(): List<NavKey> = navigators.last().backStack.toList()

    private fun savedDistanceMeters(): Double =
        runBlocking { requireNotNull(repo.observeHike(hike.id).first()) }.distanceMeters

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
                val backStack = rememberNavBackStack(MapHomeRoute, hikeRoute, editRoute)
                val returnDepth = rememberSaveable { mutableIntStateOf(0) }
                val navigator = remember {
                    OpenHikesNavigator(backStack, returnDepthState = returnDepth).also(navigators::add)
                }
                NavDisplay(
                    backStack = backStack,
                    onBack = { navigator.pop() },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator()
                    ),
                    entryProvider = entryProvider {
                        entry<MapHomeRoute> { Text("Home") }
                        entry<HikeDetailRoute> { Text("Hike") }
                        entry<RouteEditRoute> { route ->
                            RouteEditRoute(
                                hikeId = route.hikeId,
                                onBack = { navigator.pop() },
                                onDone = { navigator.removeRoutesMatching { it == route } },
                                isBackRequested = navigator.backRequestedOn == route,
                                onBackRequestTaken = { navigator.onBackRequestTaken(route) },
                                viewModel = viewModel { createViewModel() }
                            )
                        }
                    }
                )
            }
        }
    }

    private fun createViewModel() = RouteEditViewModel(
        rawHikeId = hike.id.value,
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        trailWalkController = FakeTrailWalkController(),
        routeStretchRouter = FakeRouteStretchRouter(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeEditOverlayState = RouteEditOverlayState(),
        defaultDispatcher = Dispatchers.Main
    ).also { viewModel = it }

    private fun walkThenDriveHike(): Hike {
        val parsed = GpxParser.parseAll(TestFixtures.thumseeWalkThenDriveGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        return Hike(
            id = HikeId("walk-drive"),
            title = track.name.orEmpty(),
            distanceMeters = track.distanceMeters,
            dateEpochMillis = track.startTimeEpochMillis ?: 0L,
            route = track.route
        )
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
