package app.openhikes.feature.routeedit

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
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
import org.robolectric.annotation.Config

/**
 * Going back past Edit Route while a save is being written: the save ends with the screen, so Back
 * and a request from outside wait for it, and the request goes on once the edit is kept. A screen
 * opened over the editor meanwhile is not the one that closes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RouteEditReturnTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val hike = walkThenDriveHike()
    private val write = CompletableDeferred<Unit>()
    private val repo = FakeHikeRepository(listOf(hike)).apply { routeEditGate = write }
    private val hikeRoute = HikeDetailRoute(hike.id)
    private val editRoute = RouteEditRoute(hike.id)
    private val askedHike = HikeDetailRoute(HikeId("asked-for"))
    private val backStack = NavBackStack<NavKey>(MapHomeRoute, hikeRoute, editRoute)
    private val navigator = OpenHikesNavigator(backStack)
    private lateinit var viewModel: RouteEditViewModel

    @Test
    fun aSaveUnderWayHoldsBackAndARequestForTheHikeUntilItIsKept() {
        startGatedSave()

        composeRule.runOnIdle { navigator.returnTo(hikeRoute) }
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, hikeRoute, editRoute).inOrder()

        write.complete(Unit)

        composeRule.waitUntil(TIMEOUT_MILLIS) { backStack.lastOrNull() == hikeRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
        val saved = runBlocking { requireNotNull(repo.observeHike(hike.id).first()) }
        assertThat(saved.distanceMeters).isLessThan(hike.distanceMeters / 2.0)
    }

    @Test
    fun aScreenOpenedOverTheEditorStaysWhenTheSaveEndsAndTheEditorIsGoneBehindIt() {
        startGatedSave()
        composeRule.runOnIdle { navigator.returnTo(askedHike) }
        composeRule.waitForIdle()

        write.complete(Unit)
        composeRule.waitUntil(TIMEOUT_MILLIS) { viewModel.uiState.value.saveCompleted }
        composeRule.waitForIdle()
        assertThat(backStack.lastOrNull()).isEqualTo(askedHike)

        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, hikeRoute).inOrder()
    }

    @Test
    fun onlyAnOutsideRequestAsksAndStayingPreservesTheEditedRoute() {
        editRouteEnd()
        composeRule.runOnIdle { navigator.returnTo(hikeRoute) }
        composeRule.onNodeWithText("Keep editing").performClick()
        composeRule.runOnIdle {
            assertThat(navigator.backRequestedOn).isNull()
            assertThat(viewModel.uiState.value.hasChanges).isTrue()
            navigator.returnTo(hikeRoute)
        }
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) { backStack.lastOrNull() == hikeRoute }
        assertThat(write.isCompleted).isFalse()
    }

    @Test
    fun backWithChangesLeavesWithoutAQuestion() {
        editRouteEnd()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitUntil(TIMEOUT_MILLIS) { backStack.lastOrNull() == hikeRoute }
    }

    private fun editRouteEnd() {
        showBackStack()
        composeRule.waitUntil(TIMEOUT_MILLIS) { viewModelOrNull()?.uiState?.value?.trailingCarriedOfferMeters != null }
        composeRule.runOnUiThread { viewModel.onAction(RouteEditAction.RemoveCarriedEnd) }
        composeRule.waitUntil(TIMEOUT_MILLIS) { viewModel.uiState.value.hasChanges }
    }

    private fun startGatedSave() {
        editRouteEnd()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_SAVE).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) { viewModel.uiState.value.isSaving }
    }

    private fun viewModelOrNull(): RouteEditViewModel? = if (::viewModel.isInitialized) viewModel else null

    /** The back stack as the shell shows it: an entry taken off it takes its ViewModel along. */
    private fun showBackStack() {
        composeRule.setContent {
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
