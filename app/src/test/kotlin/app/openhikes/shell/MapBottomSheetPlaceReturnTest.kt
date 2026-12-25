package app.openhikes.shell

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceAnchor
import app.openhikes.core.model.TrailPlaceAroundListing
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.places.PlacesAroundPhase
import app.openhikes.feature.places.PlacesAroundScreen
import app.openhikes.feature.places.PlacesAroundUiState
import app.openhikes.feature.places.SelectedAroundCard
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * *Places Around Trail* in the real sheet at half height: the list comes back to the place that was
 * opened, and the sheet stays where the hiker left it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class MapBottomSheetPlaceReturnTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var detent by mutableStateOf(SheetDetent.HALF)
    private var openPlace by mutableStateOf<String?>(null)
    private val rows = List(PLACE_COUNT) { index ->
        TrailPlaceRow(
            place = TrailPoint(
                id = "place-$index",
                hikeId = HikeId("h1"),
                coordinate = GeoCoordinate(47.70 + index / 1_000.0, 12.84),
                name = "Hut $index."
            ),
            anchor = TrailPlaceAnchor(distanceAlongRouteMeters = index * 100.0, offRouteMeters = 5.0)
        )
    }

    @Test
    fun aRowCutOffAtTheWindowsEdgeComesBackWholeInASheetLeftAtHalfHeight() {
        showPlaces()
        val cutOff = rows.indices.first { index ->
            val bounds = row(index).getUnclippedBoundsInRoot()
            bounds.top + TAP_INSET * 2 < windowBottom() && bounds.bottom > windowBottom()
        }
        row(cutOff).performTouchInput { click(topCenter + Offset(0f, TAP_INSET.toPx())) }

        assertTheSheetStaysAsTheCardCloses(cutOff)
    }

    @Test
    fun aRowTheSheetWasLoweredPastTakesFocusInASheetLeftAtHalfHeight() {
        detent = SheetDetent.EXPANDED
        showPlaces()
        row(LOW_ROW).requestFocus()
        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeRule.runOnIdle { detent = SheetDetent.HALF }

        assertTheSheetStaysAsTheCardCloses(LOW_ROW)

        row(LOW_ROW).assertIsFocused()
    }

    @Test
    fun aSheetCanStillBeLoweredOnceTalkBackIsAtTheRowAgain() {
        turnTalkBackOn()
        detent = SheetDetent.EXPANDED
        showPlaces(TouchScreen)
        row(LOW_ROW).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).performClick()
        row(LOW_ROW).assertIsFocused()

        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performTouchInput {
            swipeDown(startY = centerY, endY = centerY + DRAG_TO_HALF.toPx(), durationMillis = SETTLE_WAIT_MILLIS)
        }
        composeRule.mainClock.advanceTimeBy(SETTLE_WAIT_MILLIS)
        composeRule.waitForIdle()

        assertThat(detent).isEqualTo(SheetDetent.HALF)
    }

    private fun assertTheSheetStaysAsTheCardCloses(opened: Int) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD).assertExists()
        val sheetTop = sheetTop()

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CLOSE).performClick()
        composeRule.mainClock.advanceTimeBy(SETTLE_WAIT_MILLIS)
        composeRule.waitForIdle()

        assertThat(detent).isEqualTo(SheetDetent.HALF)
        assertThat(sheetTop()).isEqualTo(sheetTop)
        val bounds = row(opened).getUnclippedBoundsInRoot()
        assertThat(bounds.top).isGreaterThan(sheetTop)
        assertThat(bounds.bottom).isAtMost(windowBottom())
    }

    private fun row(index: Int) =
        composeRule.onNode(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ROW) and hasText("Hut $index."))

    private fun sheetTop(): Dp = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top

    private fun windowBottom(): Dp = composeRule.onRoot().getUnclippedBoundsInRoot().bottom

    /** As far as Compose can tell, which gives a row it opened focus again even on a touch screen. */
    private fun turnTalkBackOn() = shadowOf(
        ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
    ).run {
        setEnabled(true)
        setTouchExplorationEnabled(true)
        setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    private object TouchScreen : InputModeManager {
        override val inputMode = InputMode.Touch
        override fun requestInputMode(inputMode: InputMode): Boolean = false
    }

    private fun showPlaces(inputMode: InputModeManager? = null) {
        composeRule.setContent {
            val mode = inputMode ?: LocalInputModeManager.current
            CompositionLocalProvider(LocalInputModeManager provides mode) {
                OpenHikesTheme(dynamicColor = false) {
                    MapBottomSheet(
                        detent = detent,
                        onDetentChange = { detent = it },
                        onSheetTopOffsetChange = {}
                    ) { _ ->
                        PlacesAroundScreen(
                            uiState = PlacesAroundUiState(
                                phase = PlacesAroundPhase.FOUND,
                                listing = TrailPlaceAroundListing.from(held = emptyList(), candidates = rows),
                                selectedCard = rows.firstOrNull { it.id == openPlace }
                                    ?.let { SelectedAroundCard(row = it, isOnHike = false) }
                            ),
                            onBack = {},
                            onSelectReach = {},
                            onToggleSymbol = { _, _ -> },
                            onRetrySearch = {},
                            onOpenPlace = { openPlace = it },
                            onAddPlace = {},
                            onCloseCard = { openPlace = null },
                            onShareCard = {},
                            onOpenUrl = {},
                            onDismissSaveRefusal = {}
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val PLACE_COUNT = 20

        /** In view in the sheet at full height, and below the window's edge at half height. */
        const val LOW_ROW = 5
        const val SETTLE_WAIT_MILLIS = 1_000L
        val TAP_INSET = 6.dp

        /** From full height, closer to half height than to any other. */
        val DRAG_TO_HALF = 400.dp
    }
}
