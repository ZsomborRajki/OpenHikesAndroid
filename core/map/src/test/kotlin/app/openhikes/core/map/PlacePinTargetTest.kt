package app.openhikes.core.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlacePinTargetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val candidate = MapPlacePin(
        id = "viewpoint",
        coordinate = GeoCoordinate(47.7210, 12.8190),
        symbol = TrailPlaceSymbol.VIEWPOINT,
        name = "Viewpoint",
        isCandidate = true
    )
    private val savedPlace = MapPlacePin(
        id = "boathouse",
        coordinate = GeoCoordinate(47.7200, 12.8200),
        symbol = TrailPlaceSymbol.SHELTER,
        name = "Boathouse"
    )

    @Test
    fun pinWhollyInsideUsableMapIsAButtonReadByName() {
        setMapContent(candidateAt = { DpOffset(120.dp, 120.dp) })

        candidateNode().assertIsUsableButton("Viewpoint")
    }

    @Test
    fun pinCutByMapEdgeOrCoveringChromeLeavesAccessibilityButStillTakesATouch() {
        var taps = 0
        var position by mutableStateOf(DpOffset((-20).dp, 120.dp))
        setMapContent(candidateAt = { position }, onCandidateClick = { taps += 1 })

        // Hanging past the map's edge, the way Places Around shows candidates beside a framed trail.
        candidateNode().assertIsDecorativeOnly()
        candidateNode().performTouchInput { click(percentOffset(0.75f, 0.5f)) }
        composeRule.waitForIdle()
        assertThat(taps).isEqualTo(1)

        // Panned onto the map, but its lower edge slips under the sheet.
        position = DpOffset(120.dp, 210.dp)
        candidateNode().assertIsDecorativeOnly()

        // Panned clear of the sheet, it is a button again.
        position = DpOffset(120.dp, 180.dp)
        candidateNode().assertIsUsableButton("Viewpoint")
    }

    @Test
    fun raisingTheSheetOverAStillPinTakesItOutOfReachAndLoweringItBringsItBack() {
        var usablePadding by mutableStateOf(SheetPeekPadding)
        setMapContent(candidateAt = { DpOffset(120.dp, 180.dp) }, usablePadding = { usablePadding })
        candidateNode().assertIsUsableButton("Viewpoint")

        usablePadding = PaddingValues(bottom = 150.dp)
        candidateNode().assertIsDecorativeOnly()

        usablePadding = SheetPeekPadding
        candidateNode().assertIsUsableButton("Viewpoint")
    }

    @Test
    fun anExpandedSheetCoversAPinTheHalfHeightInsetsLeaveClear() {
        var sheetTop by mutableStateOf<Dp?>(null)
        // The camera insets stop at half height (bottom 60 dp), which leaves this pin (180-228 dp) clear.
        setMapContent(
            candidateAt = { DpOffset(120.dp, 180.dp) },
            usablePadding = { PaddingValues(bottom = 60.dp) },
            sheetTop = { sheetTop }
        )
        candidateNode().assertIsUsableButton("Viewpoint")

        // Expanded, the sheet's edge reaches above the pin although the insets have not moved.
        sheetTop = 200.dp
        candidateNode().assertIsDecorativeOnly()

        sheetTop = 260.dp
        candidateNode().assertIsUsableButton("Viewpoint")
    }

    @Test
    fun sidePanelOnTheStartEdgeCoversTheRightSideInRightToLeftLayouts() {
        var position by mutableStateOf(DpOffset(40.dp, 120.dp))
        setMapContent(
            candidateAt = { position },
            usablePadding = { PaddingValues(start = 120.dp) },
            layoutDirection = LayoutDirection.Rtl
        )
        candidateNode().assertIsUsableButton("Viewpoint")

        position = DpOffset(150.dp, 120.dp)
        candidateNode().assertIsDecorativeOnly()
    }

    @Test
    fun pinDrawnOverAnotherKeepsTheButtonUntilItMovesOffOrLeaves() {
        var candidatePosition by mutableStateOf(DpOffset(120.dp, 120.dp))
        var savedPosition by mutableStateOf<DpOffset?>(DpOffset(150.dp, 130.dp))
        setMapContent(candidateAt = { candidatePosition }, savedAt = { savedPosition })

        // The saved place draws over the candidate it overlaps, so only it is a button.
        savedNode().assertIsUsableButton("Boathouse")
        candidateNode().assertIsDecorativeOnly()

        // Zoomed in until the two no longer touch, both are buttons.
        savedPosition = DpOffset(168.dp, 130.dp)
        savedNode().assertIsUsableButton("Boathouse")
        candidateNode().assertIsUsableButton("Viewpoint")

        // A pin on top that the map's edge cuts short is no button, so it hides nothing beneath it.
        candidatePosition = DpOffset(10.dp, 120.dp)
        savedPosition = DpOffset((-20).dp, 130.dp)
        savedNode().assertIsDecorativeOnly()
        candidateNode().assertIsUsableButton("Viewpoint")

        // Overlapped again, then the saved place goes away, so the candidate is a button once more.
        savedPosition = DpOffset(30.dp, 130.dp)
        candidateNode().assertIsDecorativeOnly()
        savedPosition = null
        candidateNode().assertIsUsableButton("Viewpoint")
    }

    @Test
    fun aPinWithNothingToOpenIsReadByNameButIsNoButton() {
        setMapContent(
            candidateAt = { DpOffset(20.dp, 20.dp) },
            savedAt = { DpOffset(120.dp, 120.dp) },
            onSavedClick = null
        )

        savedNode().assertContentDescriptionEquals("Boathouse")
        savedNode().assertHasNoClickAction()
        savedNode().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
        savedNode().assert(
            SemanticsMatcher("is one stop for TalkBack") { it.config.isMergingSemanticsOfDescendants }
        )
    }

    private fun setMapContent(
        candidateAt: () -> DpOffset,
        savedAt: () -> DpOffset? = { null },
        usablePadding: () -> PaddingValues = { SheetPeekPadding },
        sheetTop: () -> Dp? = { null },
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        onCandidateClick: () -> Unit = {},
        onSavedClick: (() -> Unit)? = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                    val targets = remember { MapMarkerTargets() }
                    val density = LocalDensity.current
                    TrackSheetTop(targets) {
                        sheetTop()?.let { with(density) { it.toPx() } } ?: Float.POSITIVE_INFINITY
                    }
                    // Stands in for the map overlay, which places each pin as a direct child at its
                    // screen position whatever the layout direction.
                    Box(contentAlignment = AbsoluteAlignment.TopLeft, modifier = Modifier.size(MapSize)) {
                        PlacePinTarget(
                            pin = candidate,
                            alpha = 1f,
                            testTag = OpenHikesTestTags.HIKE_PLACE_CANDIDATE_PIN,
                            targets = targets,
                            stackIndex = 0,
                            usablePadding = usablePadding(),
                            onClick = onCandidateClick,
                            modifier = Modifier.absoluteOffset(x = candidateAt().x, y = candidateAt().y)
                        )
                        savedAt()?.let { position ->
                            PlacePinTarget(
                                pin = savedPlace,
                                alpha = 1f,
                                testTag = OpenHikesTestTags.HIKE_PLACE_PIN,
                                targets = targets,
                                stackIndex = 1,
                                usablePadding = usablePadding(),
                                onClick = onSavedClick,
                                modifier = Modifier.absoluteOffset(x = position.x, y = position.y)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun candidateNode(): SemanticsNodeInteraction =
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_CANDIDATE_PIN, useUnmergedTree = true)

    private fun savedNode(): SemanticsNodeInteraction =
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_PIN, useUnmergedTree = true)

    private fun SemanticsNodeInteraction.assertIsUsableButton(label: String) {
        assertHasClickAction()
        assertContentDescriptionEquals(label)
        assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    private fun SemanticsNodeInteraction.assertIsDecorativeOnly() {
        assertHasNoClickAction()
        assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
    }

    private companion object {
        val MapSize = 300.dp
        val SheetPeekPadding = PaddingValues(bottom = 64.dp)
    }
}
