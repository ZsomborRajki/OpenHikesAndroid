package app.openhikes.feature.places

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Closing a place's card gives *Places Nearby* back at the hiker's place in it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class PlacesNearbyListPlaceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var huts by mutableStateOf((1..HUT_COUNT).toList())
    private var added by mutableStateOf(emptySet<Int>())
    private var failedFilters by mutableStateOf(emptySet<TrailPlaceSymbol>())
    private var openHut by mutableStateOf<Int?>(null)
    private var height by mutableStateOf(TALL)
    private val sheetScroll = SheetScroll()
    private var timesLeft = 0
    private lateinit var backDispatcher: OnBackPressedDispatcher

    @Test
    fun closingAPlaceLeavesTheListWhereItWas() {
        composeRule.setContent { Screen() }
        val before = composeRule.scrollToHut(TWENTIETH_HUT).getUnclippedBoundsInRoot()

        open(TWENTIETH_HUT)
        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed()
        assertThat(composeRule.hutRow(TWENTIETH_HUT).getUnclippedBoundsInRoot()).isEqualTo(before)
        composeRule.onNode(isFocused()).assertDoesNotExist()
    }

    @Test
    fun backClosesThePlaceAndLeavesTheListWhereItWas() {
        composeRule.setContent { Screen() }
        val before = composeRule.scrollToHut(TWENTIETH_HUT).getUnclippedBoundsInRoot()
        open(TWENTIETH_HUT)

        composeRule.runOnIdle { backDispatcher.onBackPressed() }

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertDoesNotExist()
        assertThat(composeRule.hutRow(TWENTIETH_HUT).getUnclippedBoundsInRoot()).isEqualTo(before)
        assertThat(timesLeft).isEqualTo(0)
    }

    @Test
    fun aRowOpenedFromTheKeyboardHasFocusAgain() {
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT).requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).requestFocus()
        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun aRowOpenedWithTalkBackTakesTheFocusItFollows() {
        turnTalkBackOn()
        composeRule.setContent { Screen(inputMode = TouchScreen) }
        composeRule.scrollToHut(TWENTIETH_HUT)
        open(TWENTIETH_HUT)

        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun aPlaceAddedFromItsCardIsFoundAgain() {
        composeRule.setContent { Screen() }
        val before = composeRule.scrollToHut(TWENTIETH_HUT).requestFocus().getUnclippedBoundsInRoot()
        open(TWENTIETH_HUT)

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_ADD).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_ADD).assertDoesNotExist()
        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused()
        assertThat(composeRule.hutRow(TWENTIETH_HUT).getUnclippedBoundsInRoot()).isEqualTo(before)
    }

    @Test
    fun aRowCutOffAtTheEdgeComesBackWholeWithoutMovingASheet() {
        composeRule.setContent { Screen() }
        composeRule.hutRow(TWENTIETH_HUT).performScrollTo()
        height = TALL - CUT_OFF
        composeRule.hutRow(TWENTIETH_HUT).performTouchInput { click(topCenter + Offset(0f, TAP_INSET.toPx())) }
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
        sheetScroll.deltas.clear()

        close()

        assertThat(composeRule.hutRow(TWENTIETH_HUT).getUnclippedBoundsInRoot().bottom).isAtMost(height)
        assertThat(sheetScroll.deltas).isEmpty()
    }

    @Test
    fun aRowThatNearerHutsFoundMeanwhilePushedAwayComesBackIntoView() {
        huts = (LATER_HUTS..HUT_COUNT).toList()
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT)
        open(TWENTIETH_HUT)

        huts = (1..HUT_COUNT).toList()
        failedFilters = setOf(TrailPlaceSymbol.WATER)
        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed()
    }

    @Test
    fun aPlaceNoLongerListedLeavesTheListWhereItWas() {
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT)
        val before = composeRule.hutRow(TWENTIETH_HUT - 1).getUnclippedBoundsInRoot()
        open(TWENTIETH_HUT)

        huts = huts - TWENTIETH_HUT
        close()

        assertThat(composeRule.hutRow(TWENTIETH_HUT - 1).getUnclippedBoundsInRoot()).isEqualTo(before)
    }

    private fun open(hut: Int) {
        composeRule.hutRow(hut).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
    }

    private fun close() {
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertDoesNotExist()
    }

    @Composable
    private fun Screen(inputMode: InputModeManager = LocalInputModeManager.current) {
        backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
        CompositionLocalProvider(LocalInputModeManager provides inputMode) {
            OpenHikesTheme(dynamicColor = false) {
                PlacesNearbyScreen(
                    uiState = PlacesNearbyUiState(
                        failedFilterSymbols = failedFilters,
                        entries = hutsNearby(huts, added),
                        selectedCard = openHut?.let { number ->
                            SelectedAroundCard(row = hut(number, number in added), isOnHike = number in added)
                        }
                    ),
                    onBack = { timesLeft++ },
                    onToggleSymbol = { _, _ -> },
                    onRetry = {},
                    onOpenPlace = { openHut = hutNumber(it) },
                    onAddPlace = { added = added + hutNumber(it) },
                    onCloseCard = { openHut = null },
                    onShareCard = {},
                    onOpenUrl = {},
                    onDismissSaveRefusal = {},
                    modifier = Modifier.height(height).nestedScroll(sheetScroll)
                )
            }
        }
    }

    private companion object {
        const val LATER_HUTS = 13
        val TALL: Dp = 800.dp
        val CUT_OFF: Dp = 30.dp
        val TAP_INSET: Dp = 8.dp
    }
}
