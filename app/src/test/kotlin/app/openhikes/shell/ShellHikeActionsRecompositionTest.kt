package app.openhikes.shell

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCountryOutline
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.components.SheetContextActions
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The map shows the actions of the hike on top, and the shell runs once for each change of hike or layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class ShellHikeActionsRecompositionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val restorationTester = StateRestorationTester(composeRule)
    private val renderer = FakeTrailMapRenderer()
    private val chrome = mutableStateOf(MapChromeUiState())
    private val map = ShellMapState(chrome)
    private val first = HikeId("hike-1")
    private val second = HikeId("hike-2")
    private lateinit var navigator: OpenHikesNavigator
    private var window by mutableStateOf(PORTRAIT)
    private val addedPlaceTo = mutableListOf<HikeId>()

    @Test
    fun changingCountrySelectionRedrawsTheMapAlone() {
        showShell()
        val outline = MapCountryOutline("AT", emptyList(), isInstalled = false, isSelected = true)
        val selected = MapOverlayState(countryOutlines = listOf(outline))
        val runs = shellRunsDuring { chrome.value = MapChromeUiState(overlayState = selected) }
        assertThat(renderer.lastOverlayState.value).isEqualTo(selected)
        assertThat(runs).isEqualTo(0)
    }

    @Test
    fun openingClosingAndResizingRunTheShellOnceEach() {
        showShell()

        assertThat(shellRunsDuring { navigator.navigate(HikeDetailRoute(first)) }).isEqualTo(1)
        assertMapActsOn(first)

        assertThat(shellRunsDuring { window = LANDSCAPE }).isEqualTo(1)
        assertMapHasNoHikeActions()

        assertThat(shellRunsDuring { window = PORTRAIT }).isEqualTo(1)
        assertMapActsOn(first)

        assertThat(shellRunsDuring { navigator.pop() }).isEqualTo(1)
        assertMapHasNoHikeActions()
    }

    @Test
    fun theMapFollowsTheHikeOnTopThroughBackRestorationAndDeletion() {
        showShell()
        composeRule.runOnIdle { navigator.navigate(HikeDetailRoute(first)) }
        composeRule.runOnIdle { navigator.navigate(HikeDetailRoute(second)) }
        assertMapActsOn(second)

        swipeBack { dispatchOnBackCancelled() }
        assertMapActsOn(second)
        swipeBack { onBackPressed() }
        assertMapActsOn(first)

        composeRule.runOnIdle { navigator.navigate(HikeDetailRoute(second)) }
        restorationTester.emulateSavedInstanceStateRestore()
        assertMapActsOn(second)

        composeRule.runOnIdle { navigator.removeRoutesForHike(second) }
        assertMapActsOn(first)
        composeRule.runOnIdle { navigator.removeRoutesForHike(first) }
        assertMapHasNoHikeActions()
    }

    private fun showShell() {
        val hikePages: EntryProviderInstaller = { shellNavigator ->
            navigator = shellNavigator
            entry<HikeDetailRoute> { route ->
                shellNavigator.hikeDetailMapActions()?.Publish(
                    route.hikeId,
                    SheetContextActions(showAddPlace = true, onAddPlace = { addedPlaceTo += route.hikeId })
                )
            }
        }
        val searchQuery = mutableStateOf("")
        restorationTester.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OpenHikesShellContent(
                    trailMapRenderer = renderer,
                    entryProviderInstallers = setOf(hikePages),
                    launchConfig = LaunchConfig(isUiTesting = true, simulatesOffline = true),
                    windowSizeClass = window,
                    chromeUiState = map,
                    searchQueryState = searchQuery,
                    initialCameraState = MapCameraState(),
                    pendingCameraCommandState = MutableStateFlow(null),
                    routeHighlightState = MutableStateFlow(null),
                    onSyncBackStack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    homeContent = {}
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun shellRunsDuring(change: () -> Unit): Int {
        composeRule.waitForIdle()
        return ComposableRunWatch.open("app.openhikes.shell.OpenHikesShellContent (").use { watch ->
            composeRule.runOnIdle(change)
            composeRule.waitForIdle()
            watch.runs.size
        }
    }

    private fun swipeBack(end: OnBackPressedDispatcher.() -> Unit) {
        val dispatcher = composeRule.activity.onBackPressedDispatcher
        composeRule.runOnIdle { dispatcher.dispatchOnBackStarted(backEvent(progress = 0f)) }
        composeRule.runOnIdle { dispatcher.dispatchOnBackProgressed(backEvent(progress = 0.5f)) }
        composeRule.runOnIdle { dispatcher.end() }
    }

    private fun backEvent(progress: Float) =
        BackEventCompat(touchX = 0f, touchY = 0f, progress = progress, swipeEdge = BackEventCompat.EDGE_LEFT)

    private fun assertMapActsOn(hikeId: HikeId) {
        addedPlaceTo.clear()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performClick()
        composeRule.runOnIdle { assertThat(addedPlaceTo).containsExactly(hikeId) }
    }

    private fun assertMapHasNoHikeActions() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).assertDoesNotExist()
    }

    private companion object {
        val PORTRAIT = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(411f, 891f)
        val LANDSCAPE = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(891f, 411f)
    }
}
