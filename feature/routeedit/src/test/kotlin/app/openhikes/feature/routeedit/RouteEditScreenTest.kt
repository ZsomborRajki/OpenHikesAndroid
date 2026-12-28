package app.openhikes.feature.routeedit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class RouteEditScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleProfile(): RouteProfile {
        val parsed = GpxParser.parseAll(TestFixtures.thumseeWalkThenDriveGpxBytes()) as GpxParseResult.Success
        return RouteProfile.from(parsed.value.first().route)
    }

    @Test
    fun minimumStretchKeepsTheGripTouchedAtEachCenter() {
        assertOverlappingDrags(sampleProfile(), gapMeters = 10.0, isStretch = true)
    }

    @Test
    fun narrowTrimOnALongRouteKeepsTheGripTouchedAtEachCenter() {
        val profile = RouteProfile.from(listOf(RouteCoordinate(47.0, 12.0), RouteCoordinate(47.5, 12.0)))
        assertOverlappingDrags(profile, gapMeters = 50.0, isStretch = false)
    }

    private fun assertOverlappingDrags(profile: RouteProfile, gapMeters: Double, isStretch: Boolean) {
        val midpoint = profile.totalDistanceMeters / 2
        val selection = RouteTrimRangeState(
            startMeters = midpoint - gapMeters / 2,
            endMeters = midpoint + gapMeters / 2,
            totalMeters = profile.totalDistanceMeters,
            displayedDistanceMeters = gapMeters
        )
        val range = MutableStateFlow(selection)
        val moves = mutableListOf<RouteEditAction.MoveHandle>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = RouteEditUiState(
                        hikeId = HikeId("h1"),
                        profile = profile,
                        isSelectingStretch = isStretch
                    ),
                    rangeStateFlow = range,
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = {},
                    onAction = { if (it is RouteEditAction.MoveHandle) moves.add(it) }
                )
            }
        }

        for (isStart in listOf(true, false)) {
            moves.clear()
            val tag = if (isStart) OpenHikesTestTags.ROUTE_TRIM_START else OpenHikesTestTags.ROUTE_TRIM_END
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).performTouchInput {
                val outward = Offset(if (isStart) -60.dp.toPx() else 60.dp.toPx(), 0f)
                down(center)
                if (isStretch) moveBy(outward)
                // Cross the other grip, including on the very first move for the long route.
                moveTo(center - outward)
                moveTo(center)
                moveTo(center + outward)
                up()
            }
            composeRule.waitForIdle()
            assertThat(moves.size).isAtLeast(3)
            assertThat(moves.map { it.isStart }.toSet()).containsExactly(isStart)
            if (isStart) {
                assertThat(moves.last().meters).isLessThan(selection.startMeters)
            } else {
                assertThat(moves.last().meters).isGreaterThan(selection.endMeters)
            }
        }
    }

    @Test
    fun displaysDriveOfferAndDisabledSaveUntilChanged() {
        val actions = mutableListOf<RouteEditAction>()
        val profile = sampleProfile()
        val range = MutableStateFlow(
            RouteTrimRangeState(
                startMeters = 0.0,
                endMeters = profile.totalDistanceMeters,
                totalMeters = profile.totalDistanceMeters,
                displayedDistanceMeters = profile.totalDistanceMeters,
                removedMeters = 0.0,
                keptDurationSeconds = 1_150.0
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = RouteEditUiState(
                        hikeId = HikeId("h1"),
                        profile = profile,
                        trailingCarriedOfferMeters = 6_000.0,
                        hasChanges = false
                    ),
                    rangeStateFlow = range,
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = {},
                    onAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_SAVE).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_START).assertContentDescriptionEquals("Start of route")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END).assertContentDescriptionEquals("End of route")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_FIGURES).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_REMOVE_END).assertIsDisplayed().performClick()
        assertThat(actions).contains(RouteEditAction.RemoveCarriedEnd)
    }

    @Test
    fun stretchModeShowsVerbsAndUpdatesHandleDescriptions() {
        val actions = mutableListOf<RouteEditAction>()
        val profile = sampleProfile()
        val range = MutableStateFlow(
            RouteTrimRangeState(
                startMeters = profile.totalDistanceMeters / 3.0,
                endMeters = profile.totalDistanceMeters * 2.0 / 3.0,
                totalMeters = profile.totalDistanceMeters,
                displayedDistanceMeters = profile.totalDistanceMeters / 3.0,
                removedMeters = 0.0
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = RouteEditUiState(
                        hikeId = HikeId("h1"),
                        profile = profile,
                        isSelectingStretch = true,
                        canFollowTrails = true,
                        picksWholeLine = true
                    ),
                    rangeStateFlow = range,
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = {},
                    onAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_START).assertContentDescriptionEquals("Start of stretch")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END).assertContentDescriptionEquals("End of stretch")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN).performScrollToKey("steps")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_FOLLOW).assertIsEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_STRAIGHTEN).assertIsEnabled().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_REMOVE).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_CANCEL).assertIsEnabled().performClick()

        assertThat(actions).containsExactly(RouteEditAction.StraightenStretch, RouteEditAction.EndStretch).inOrder()
    }

    @Test
    fun stretchModeHidesFollowTrailsWhenMappedRoutingIsUnavailable() {
        val profile = sampleProfile()
        val range = MutableStateFlow(
            RouteTrimRangeState(
                startMeters = profile.totalDistanceMeters / 3.0,
                endMeters = profile.totalDistanceMeters * 2.0 / 3.0,
                totalMeters = profile.totalDistanceMeters,
                displayedDistanceMeters = profile.totalDistanceMeters / 3.0
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = RouteEditUiState(
                        hikeId = HikeId("h1"),
                        profile = profile,
                        isSelectingStretch = true,
                        canFollowTrails = false
                    ),
                    rangeStateFlow = range,
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = {},
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN).performScrollToKey("steps")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_FOLLOW).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_STRAIGHTEN).assertIsEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STRETCH_REMOVE).assertIsEnabled()
    }

    @Test
    fun namesStraightConnectorsUntilAStretchIsPicked() {
        val profile = sampleProfile()
        var uiState by mutableStateOf(
            RouteEditUiState(
                hikeId = HikeId("h1"),
                profile = profile,
                hasSteps = true,
                canUndo = true,
                hasChanges = true,
                unmappedLoopClosing = true,
                unmappedPullCount = 2
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = uiState,
                    rangeStateFlow = MutableStateFlow(RouteTrimRangeState(totalMeters = profile.totalDistanceMeters)),
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = {},
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithText("Not on Mapped Trails").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_UNMAPPED_CLOSE_LOOP)
            .assertIsDisplayed()
            .assert(
                hasText("The loop is closed with a straight line. No mapped trail was found between its ends.")
            )
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_UNMAPPED_PULL)
            .assertIsDisplayed()
            .assert(hasText("2 stretches you pulled are drawn straight where no mapped trail was found."))

        uiState = uiState.copy(unmappedLoopClosing = false, unmappedPullCount = 1)
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_UNMAPPED_CLOSE_LOOP).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_UNMAPPED_PULL)
            .assert(hasText("1 stretch you pulled is drawn straight where no mapped trail was found."))

        uiState = uiState.copy(isSelectingStretch = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_UNMAPPED_PULL).assertDoesNotExist()

        uiState = uiState.copy(isSelectingStretch = false, unmappedPullCount = 0)
        composeRule.onNodeWithText("Not on Mapped Trails").assertDoesNotExist()
    }

    @Test
    fun aHikeThatCouldNotBeOpenedSaysSoRatherThanThatItsRouteChanged() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditRefusalDialog(refusal = RouteEditRefusal.LIBRARY_UNAVAILABLE, onDismiss = {})
            }
        }

        composeRule
            .onNodeWithText("OpenHikes couldn’t open its saved hikes. Your saved hikes were left untouched.")
            .assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h300dp", fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun aRefusalIsNotCutOffInALowWindow() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditRefusalDialog(refusal = RouteEditRefusal.LIBRARY_UNAVAILABLE, onDismiss = {})
            }
        }

        val sentence = composeRule
            .onNodeWithText("OpenHikes couldn’t open its saved hikes. Your saved hikes were left untouched.")
            .assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        sentence.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertThat(layouts.single().hasVisualOverflow).isFalse()

        // Taller than the dialog leaves it, so it scrolls between the title and the button.
        val scrolls = sentence.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertThat(scrolls.maxValue()).isGreaterThan(0f)
        composeRule.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test
    fun dismissingARefusalLeavesOnlyWhenThereIsNoLineToEdit() {
        var state by mutableStateOf(RouteEditUiState(hikeId = HikeId("h1"), refusal = RouteEditRefusal.NOT_HERE_YET))
        var exits = 0
        val actions = mutableListOf<RouteEditAction>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = state,
                    onBack = { exits++ },
                    onSave = {},
                    onConfirmRevert = {},
                    onAction = actions::add
                )
            }
        }

        composeRule.onNodeWithText("OK").performClick()
        assertThat(exits).isEqualTo(1)
        assertThat(actions).isEmpty()

        state = state.copy(profile = sampleProfile(), refusal = RouteEditRefusal.NOT_SAVED)
        composeRule.onNodeWithText("OK").performClick()
        assertThat(exits).isEqualTo(1)
        assertThat(actions).containsExactly(RouteEditAction.DismissRefusal)
    }

    @Test
    fun refusalDialogAndRevertDialogEmitCallbacks() {
        val actions = mutableListOf<RouteEditAction>()
        var revertConfirmed = false
        val profile = sampleProfile()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = RouteEditUiState(
                        hikeId = HikeId("h1"),
                        profile = profile,
                        hasOriginal = true,
                        showRevertDialog = true,
                        refusal = RouteEditRefusal.NO_MAPPED_WAY
                    ),
                    rangeStateFlow = MutableStateFlow(RouteTrimRangeState(totalMeters = profile.totalDistanceMeters)),
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = { revertConfirmed = true },
                    onAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_REFUSAL_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_REVERT_CONFIRM).performClick()
        assertThat(revertConfirmed).isTrue()
    }
}
