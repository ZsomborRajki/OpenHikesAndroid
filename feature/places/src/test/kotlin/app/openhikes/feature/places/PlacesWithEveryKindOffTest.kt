package app.openhikes.feature.places

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What *Places Around Trail* and *Places Nearby* say with every kind off: never how a search went. */
@RunWith(RobolectricTestRunner::class)
class PlacesWithEveryKindOffTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun placesAroundAsksForAKindInsteadOfSayingNothingIsMapped() {
        show { Around(PlacesAroundUiState(needsKind = true, phase = PlacesAroundPhase.FOUND)) }

        assertOnlyThePrompt()
    }

    @Test
    fun placesAroundAsksForAKindInsteadOfSearching() {
        show { Around(PlacesAroundUiState(needsKind = true, phase = PlacesAroundPhase.SEARCHING)) }

        assertOnlyThePrompt()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_SEARCHING).assertDoesNotExist()
    }

    @Test
    fun placesAroundAsksForAKindInsteadOfOfferingARetryThatCouldNotAsk() {
        show {
            Around(
                PlacesAroundUiState(
                    needsKind = true,
                    phase = PlacesAroundPhase.FAILED,
                    outage = PlaceSearchOutage.OFFLINE
                )
            )
        }

        assertOnlyThePrompt()
    }

    @Test
    fun placesAroundKeepsTheHikesOwnPlacesListedUnderThePrompt() {
        val listing = hutsAround(onTrail = listOf(1), nearby = emptyList(), added = setOf(1))
        show { Around(PlacesAroundUiState(needsKind = true, phase = PlacesAroundPhase.FOUND, listing = listing)) }

        assertOnlyThePrompt()
        composeRule.hutRow(1).assertIsDisplayed()
    }

    @Test
    fun placesNearbyAsksForAKindWhenItIsOpenedWithNone() {
        show { Nearby(PlacesNearbyUiState(needsKind = true)) }

        assertOnlyThePrompt()
    }

    @Test
    fun placesNearbyAsksForAKindInsteadOfSayingNothingIsMapped() {
        show { Nearby(PlacesNearbyUiState(needsKind = true, hasAnsweredEmpty = true)) }

        assertOnlyThePrompt()
    }

    @Test
    fun placesNearbyAsksForAKindInsteadOfOfferingARetryThatCouldNotAsk() {
        show { Nearby(PlacesNearbyUiState(needsKind = true, outage = PlaceSearchOutage.OFFLINE)) }

        assertOnlyThePrompt()
    }

    private fun assertOnlyThePrompt() {
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_CHOOSE_KIND).assertIsDisplayed()
        composeRule.onNodeWithText("Choose a kind of place to look for.").assertIsDisplayed()
        composeRule.onNodeWithText("Nothing Mapped").assertDoesNotExist()
        composeRule.onNodeWithText("Try Again").assertDoesNotExist()
    }

    private fun show(content: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesTheme(dynamicColor = false) { content() } }
    }

    @Composable
    private fun Around(uiState: PlacesAroundUiState) {
        PlacesAroundScreen(
            uiState = uiState,
            onBack = {},
            onSelectReach = {},
            onToggleSymbol = { _, _ -> },
            onRetrySearch = {},
            onOpenPlace = {},
            onAddPlace = {},
            onCloseCard = {},
            onShareCard = {},
            onOpenUrl = {},
            onDismissSaveRefusal = {}
        )
    }

    @Composable
    private fun Nearby(uiState: PlacesNearbyUiState) {
        PlacesNearbyScreen(
            uiState = uiState,
            onBack = {},
            onToggleSymbol = { _, _ -> },
            onRetry = {},
            onOpenPlace = {},
            onAddPlace = {},
            onCloseCard = {},
            onShareCard = {},
            onOpenUrl = {},
            onDismissSaveRefusal = {}
        )
    }
}
