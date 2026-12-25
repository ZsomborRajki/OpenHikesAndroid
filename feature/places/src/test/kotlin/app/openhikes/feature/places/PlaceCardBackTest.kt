package app.openhikes.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.PlacesAroundRoute
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Back over a place's card in *Places Around Trail* and *Places Nearby* while one screen fades into
 * another: it is for the screen that is on top by then, whichever is still drawn.
 */
@RunWith(RobolectricTestRunner::class)
class PlaceCardBackTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var isCardOpen by mutableStateOf(true)

    @Test
    fun backClosesAScreenOpenedOverACardOfPlacesAroundBeforeItHasFadedIn() =
        backClosesTheScreenFadingInOver(PlacesAroundRoute(HIKE_ID))

    @Test
    fun backClosesAScreenOpenedOverACardOfPlacesNearbyBeforeItHasFadedIn() =
        backClosesTheScreenFadingInOver(PlacesNearbyRoute(HIKE_ID))

    @Test
    fun backTwiceClosesAScreenAndTheCardOfPlacesAroundUnderIt() = backTwiceClosesTheCardOf(PlacesAroundRoute(HIKE_ID))

    @Test
    fun backTwiceClosesAScreenAndTheCardOfPlacesNearbyUnderIt() = backTwiceClosesTheCardOf(PlacesNearbyRoute(HIKE_ID))

    private fun backClosesTheScreenFadingInOver(places: OpenHikesRoute) {
        val backStack = show(places)

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { backStack.add(MapModesRoute) }
        fadeUntilBothScreensAreDrawn()
        pressBack()
        composeRule.mainClock.autoAdvance = true

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, places).inOrder()
    }

    private fun backTwiceClosesTheCardOf(places: OpenHikesRoute) {
        val backStack = show(places)
        composeRule.runOnUiThread { backStack.add(MapModesRoute) }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        pressBack()
        fadeUntilBothScreensAreDrawn()
        pressBack()
        composeRule.mainClock.autoAdvance = true

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertDoesNotExist()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, places).inOrder()
    }

    private fun fadeUntilBothScreensAreDrawn() {
        repeat(FRAMES_INTO_THE_FADE) {
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
        }
        composeRule.onNodeWithText(MAP_MODES).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertExists()
    }

    private fun pressBack() = composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

    /** The back stack as the shell shows it, with [places] on top and a card open in it. */
    private fun show(places: OpenHikesRoute): NavBackStack<NavKey> {
        val backStack = NavBackStack<NavKey>(MapHomeRoute, places)
        val navigator = OpenHikesNavigator(backStack)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                NavDisplay(
                    backStack = backStack,
                    onBack = { navigator.pop() },
                    entryProvider = entryProvider {
                        entry<MapHomeRoute> { Text("Home") }
                        entry<MapModesRoute> { Text(MAP_MODES) }
                        entry<PlacesAroundRoute> { route -> PlacesAround(isOnTop = navigator.currentRoute == route) }
                        entry<PlacesNearbyRoute> { route -> PlacesNearby(isOnTop = navigator.currentRoute == route) }
                    }
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
        return backStack
    }

    @Composable
    private fun PlacesAround(isOnTop: Boolean) = PlacesAroundScreen(
        uiState = PlacesAroundUiState(selectedCard = openCard()),
        onBack = {},
        onSelectReach = {},
        onToggleSymbol = { _, _ -> },
        onRetrySearch = {},
        onOpenPlace = {},
        onAddPlace = {},
        onCloseCard = { isCardOpen = false },
        onShareCard = {},
        onOpenUrl = {},
        onDismissSaveRefusal = {},
        isOnTop = isOnTop
    )

    @Composable
    private fun PlacesNearby(isOnTop: Boolean) = PlacesNearbyScreen(
        uiState = PlacesNearbyUiState(selectedCard = openCard()),
        onBack = {},
        onToggleSymbol = { _, _ -> },
        onRetry = {},
        onOpenPlace = {},
        onAddPlace = {},
        onCloseCard = { isCardOpen = false },
        onShareCard = {},
        onOpenUrl = {},
        onDismissSaveRefusal = {},
        isOnTop = isOnTop
    )

    private fun openCard() = SelectedAroundCard(row = hut(TWENTIETH_HUT), isOnHike = false).takeIf { isCardOpen }

    private companion object {
        val HIKE_ID = HikeId("h1")
        const val MAP_MODES = "Map Modes"
        const val FRAMES_INTO_THE_FADE = 3
    }
}
