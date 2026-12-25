package app.openhikes.feature.places

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TalkBack finds its way back to the row it opened, with animations off, so that nothing gives it
 * time to learn of the row, and the focus it was led there with never scrolls the list by itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class PlaceListTalkBackTest {
    @get:Rule
    val composeRule = createComposeRule(effectContext = AnimationsOff)

    private var huts by mutableStateOf((LATER_HUTS..HUT_COUNT).toList())
    private var openHut by mutableStateOf<Int?>(null)
    private var height by mutableStateOf(800.dp)
    private val sheetScroll = SheetScroll()

    @Test
    fun talkBackIsToldOfARowOfPlacesAroundThatWasPushedOutOfSight() = assertToldOfARowPushedOutOfSight { Around() }

    @Test
    fun talkBackIsToldOfARowOfPlacesNearbyThatWasPushedOutOfSight() = assertToldOfARowPushedOutOfSight { Nearby() }

    @Test
    fun aSheetLoweredWithTalkBackAtARowOfPlacesAroundStaysLow() = assertASheetStaysWhereItIsLowered { Around() }

    @Test
    fun aSheetLoweredWithTalkBackAtARowOfPlacesNearbyStaysLow() = assertASheetStaysWhereItIsLowered { Nearby() }

    private fun assertToldOfARowPushedOutOfSight(screen: @Composable () -> Unit) {
        openAHut(screen)

        huts = (1..HUT_COUNT).toList()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).performClick()
        repeat(FRAMES_TO_COME_BACK) {
            // As on a phone, Compose tells TalkBack what is on screen between one frame and the next.
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
        }
        composeRule.mainClock.autoAdvance = true

        val row = composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused().fetchSemanticsNode().id
        assertThat(controlsReportedFocused().lastOrNull()).isEqualTo(row)
    }

    private fun assertASheetStaysWhereItIsLowered(screen: @Composable () -> Unit) {
        openAHut(screen)
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).performClick()
        composeRule.hutRow(TWENTIETH_HUT).assertIsFocused()
        sheetScroll.deltas.clear()

        height = 360.dp
        composeRule.waitForIdle()

        assertThat(sheetScroll.deltas).isEmpty()
    }

    private fun openAHut(screen: @Composable () -> Unit) {
        turnTalkBackOn()
        composeRule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides TouchScreen) {
                OpenHikesTheme(dynamicColor = false, content = screen)
            }
        }
        composeRule.scrollToHut(TWENTIETH_HUT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
    }

    @Composable
    private fun Around() = PlacesAroundScreen(
        uiState = PlacesAroundUiState(
            phase = PlacesAroundPhase.FOUND,
            listing = hutsAround(onTrail = huts, nearby = emptyList(), added = emptySet()),
            selectedCard = openCard()
        ),
        onBack = {},
        onSelectReach = {},
        onToggleSymbol = { _, _ -> },
        onRetrySearch = {},
        onOpenPlace = { openHut = hutNumber(it) },
        onAddPlace = {},
        onCloseCard = { openHut = null },
        onShareCard = {},
        onOpenUrl = {},
        onDismissSaveRefusal = {},
        modifier = Modifier.height(height).nestedScroll(sheetScroll)
    )

    @Composable
    private fun Nearby() = PlacesNearbyScreen(
        uiState = PlacesNearbyUiState(entries = hutsNearby(huts, added = emptySet()), selectedCard = openCard()),
        onBack = {},
        onToggleSymbol = { _, _ -> },
        onRetry = {},
        onOpenPlace = { openHut = hutNumber(it) },
        onAddPlace = {},
        onCloseCard = { openHut = null },
        onShareCard = {},
        onOpenUrl = {},
        onDismissSaveRefusal = {},
        modifier = Modifier.height(height).nestedScroll(sheetScroll)
    )

    private fun openCard() = openHut?.let { SelectedAroundCard(row = hut(it), isOnHike = false) }

    private object AnimationsOff : MotionDurationScale {
        override val scaleFactor: Float = 0f
    }

    private companion object {
        const val LATER_HUTS = 13
        const val FRAMES_TO_COME_BACK = 5
    }
}
