package app.openhikes.feature.places

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.test.junit4.StateRestorationTester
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

/** Closing a place's card gives *Places Around Trail* back at the hiker's place in it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class PlacesAroundListPlaceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var onTrail by mutableStateOf((1..HUT_COUNT).toList())
    private var nearby by mutableStateOf(emptyList<Int>())
    private var added by mutableStateOf(emptySet<Int>())
    private var failedFilters by mutableStateOf(emptySet<TrailPlaceSymbol>())
    private var openHut by mutableStateOf<Int?>(null)

    /** Huts on the trail that a search finds just as the list is composed again. */
    private var foundAsTheListComesBack: List<Int>? = null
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
    fun aRowOpenedByTouchLeavesFocusAlone() {
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT)

        open(TWENTIETH_HUT)
        close()

        composeRule.onNode(isFocused()).assertDoesNotExist()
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
    fun aPlaceThatIsAddedOnceItsCardIsClosedKeepsItsRowsFocus() {
        composeRule.setContent { Screen() }
        val before = composeRule.scrollToHut(TWENTIETH_HUT).requestFocus().getUnclippedBoundsInRoot()
        open(TWENTIETH_HUT)
        close()
        composeRule.hutRow(TWENTIETH_HUT).assertIsFocused()

        added = setOf(TWENTIETH_HUT)

        composeRule.hutRow(TWENTIETH_HUT).assertIsFocused()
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
    fun aRowLeftBelowASheetsEdgeTakesFocusWithoutMovingIt() {
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT).requestFocus()
        open(TWENTIETH_HUT)
        height = SHORT
        composeRule.waitForIdle()
        sheetScroll.deltas.clear()

        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsFocused()
        assertThat(composeRule.hutRow(TWENTIETH_HUT).getUnclippedBoundsInRoot().bottom).isAtMost(SHORT)
        assertThat(sheetScroll.deltas).isEmpty()
    }

    @Test
    fun aSectionFoundAsTheListComesBackDoesNotTakeTheRowsPlace() {
        onTrail = emptyList()
        nearby = (FIRST_NEARBY_HUT..TWENTIETH_HUT).toList()
        composeRule.setContent { Screen() }
        composeRule.hutRow(TWENTIETH_HUT).requestFocus()
        open(TWENTIETH_HUT)
        height = FILTERS_ONLY
        composeRule.waitForIdle()

        foundAsTheListComesBack = (TWENTIETH_HUT + 1..HUT_COUNT).toList()
        close()

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_NEARBY).assertIsDisplayed()
        assertThat(onTrail).isNotEmpty()
        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun aRowThatHutsFoundMeanwhilePushedAwayComesBackIntoView() {
        onTrail = (LATER_HUTS..HUT_COUNT).toList()
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT)
        open(TWENTIETH_HUT)

        onTrail = (1..HUT_COUNT).toList()
        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed()
    }

    @Test
    fun aRowWhoseSectionWasPushedOutOfSightComesBackWithItsFocus() {
        onTrail = listOf(1)
        nearby = listOf(TWENTIETH_HUT)
        composeRule.setContent { Screen() }
        composeRule.hutRow(TWENTIETH_HUT).requestFocus()
        open(TWENTIETH_HUT)

        onTrail = (1..HUT_COUNT).toList() - TWENTIETH_HUT
        failedFilters = setOf(TrailPlaceSymbol.WATER)
        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun aPlaceNoLongerListedLeavesTheListWhereItWasForGood() {
        composeRule.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT).requestFocus()
        val before = composeRule.hutRow(TWENTIETH_HUT - 1).getUnclippedBoundsInRoot()
        open(TWENTIETH_HUT)

        onTrail = onTrail - TWENTIETH_HUT
        close()

        assertThat(composeRule.hutRow(TWENTIETH_HUT - 1).getUnclippedBoundsInRoot()).isEqualTo(before)

        // Listed again, it no longer takes the hiker anywhere.
        onTrail = (1..HUT_COUNT).toList()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed()
        composeRule.onNode(isFocused()).assertDoesNotExist()
    }

    @Test
    fun aPlaceOpenedFromTheMapLeavesTheListWhereItWas() {
        composeRule.setContent { Screen() }
        val before = composeRule.scrollToHut(TWENTIETH_HUT).getUnclippedBoundsInRoot()

        openHut = HUT_COUNT
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
        close()

        assertThat(composeRule.hutRow(TWENTIETH_HUT).getUnclippedBoundsInRoot()).isEqualTo(before)
    }

    @Test
    fun aWindowTurnedUnderTheCardStillComesBackToTheRow() {
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { Screen() }
        composeRule.scrollToHut(TWENTIETH_HUT).requestFocus()
        open(TWENTIETH_HUT)

        height = SHORT
        recreation.emulateSavedInstanceStateRestore()
        close()

        composeRule.hutRow(TWENTIETH_HUT).assertIsDisplayed().assertIsFocused()
    }

    private fun open(hut: Int) {
        composeRule.hutRow(hut).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertIsDisplayed()
    }

    private fun close() {
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertDoesNotExist()
    }

    /** The screen over the state its view model holds, which outlives a turn of the window. */
    @Composable
    private fun Screen(inputMode: InputModeManager = LocalInputModeManager.current) {
        backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
        CompositionLocalProvider(LocalInputModeManager provides inputMode) {
            OpenHikesTheme(dynamicColor = false) {
                PlacesAroundScreen(
                    uiState = PlacesAroundUiState(
                        phase = PlacesAroundPhase.FOUND,
                        failedFilterSymbols = failedFilters,
                        listing = hutsAround(onTrail = onTrail, nearby = nearby, added = added),
                        selectedCard = openHut?.let { number ->
                            SelectedAroundCard(row = hut(number, number in added), isOnHike = number in added)
                        }
                    ),
                    onBack = { timesLeft++ },
                    onSelectReach = {},
                    onToggleSymbol = { _, _ -> },
                    onRetrySearch = {},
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
        LaunchedEffect(openHut) {
            if (openHut == null) foundAsTheListComesBack?.let { onTrail = it }
        }
    }

    private companion object {
        const val LATER_HUTS = 13
        const val FIRST_NEARBY_HUT = 18
        val TALL: Dp = 800.dp
        val SHORT: Dp = 360.dp

        /** Low enough that the filters above the places fill the list. */
        val FILTERS_ONLY: Dp = 150.dp
        val CUT_OFF: Dp = 30.dp
        val TAP_INSET: Dp = 8.dp
    }
}
