package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertValueEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.RouteStyleTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class RouteStyleScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectsColorBorderPatternAndShowsErrorBanner() {
        var uiState by mutableStateOf(
            RouteStyleUiState(
                hikeId = HikeId("h1"),
                title = "Thumsee",
                isLoaded = true
            )
        )
        var backClicked = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteStyleScreen(
                    uiState = uiState,
                    onBack = { backClicked = true },
                    onTintSelected = { uiState = uiState.copy(tintHex = it) },
                    onBorderSelected = { uiState = uiState.copy(borderHex = it) },
                    onWidthChanged = { uiState = uiState.copy(widthDp = it) },
                    onPatternSelected = { uiState = uiState.copy(linePattern = it) },
                    onRouteColoringSelected = { uiState = uiState.copy(routeColoring = it) },
                    onDismissError = { uiState = uiState.copy(hasSaveError = false) }
                )
            }
        }

        val colors = listOf("Green", "Orange", "Blue", "Red", "Amber", "Purple", "Teal", "Indigo")
        RouteTint.palette.forEachIndexed { index, hex ->
            composeRule.onNodeWithTag(OpenHikesTestTags.routeColorSwatch(hex))
                .assertContentDescriptionEquals("Select route color ${colors[index]}")
        }
        val secondColor = RouteTint.palette[1]
        composeRule.onNodeWithTag(OpenHikesTestTags.routeColorSwatch(secondColor)).performClick()
        assertThat(uiState.tintHex).isEqualTo(secondColor)

        composeRule.onNodeWithTag(OpenHikesTestTags.routeBorderSwatch(RouteBorder.WHITE_HEX)).performClick()
        assertThat(uiState.borderHex).isEqualTo(RouteBorder.WHITE_HEX)
        composeRule.onNodeWithTag(RouteStyleTestTags.ROUTE_BORDER_CAPTION).assertTextEquals("White border")

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STYLE_SCREEN).performScrollToKey("line")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_WIDTH_SLIDER).performScrollTo().assertIsDisplayed()
            .assertContentDescriptionEquals("Line Width")
            .assertValueEquals("3 dp")
        composeRule.onNodeWithTag(OpenHikesTestTags.routePattern(RouteLinePattern.DASHED.id))
            .performScrollTo()
            .performClick()
        assertThat(uiState.linePattern).isEqualTo(RouteLinePattern.DASHED)
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_PATTERN_CAPTION).assertTextEquals("Dashed")

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STYLE_SCREEN).performScrollToKey("all_hikes")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_SHADE_KEY)
            .performScrollTo()
            .assertContentDescriptionEquals("Steepness colors")
        composeRule.onNodeWithTag(OpenHikesTestTags.routeColoringOption(RouteColoring.DIFFICULTY.rawValue))
            .performScrollTo()
            .performClick()
        assertThat(uiState.routeColoring).isEqualTo(RouteColoring.DIFFICULTY)
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_SHADE_KEY)
            .assertContentDescriptionEquals("Difficulty colors")

        uiState = uiState.copy(hasSaveError = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STYLE_BACK).performClick()
        assertThat(backClicked).isTrue()
    }

    @Test
    fun givesAPickedBorderBlackIncludedBackToTheMap() {
        var uiState by mutableStateOf(
            RouteStyleUiState(
                hikeId = HikeId("h1"),
                title = "Thumsee",
                borderHex = RouteBorder.BLACK_HEX,
                isLoaded = true
            )
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteStyleScreen(
                    uiState = uiState,
                    onBack = {},
                    onTintSelected = {},
                    onBorderSelected = { uiState = uiState.copy(borderHex = it) },
                    onWidthChanged = {},
                    onPatternSelected = {},
                    onRouteColoringSelected = {},
                    onDismissError = {}
                )
            }
        }
        val mapDefaultSwatch = composeRule.onNodeWithTag(OpenHikesTestTags.routeBorderSwatch(RouteBorder.NONE_HEX))

        composeRule.onNodeWithTag(RouteStyleTestTags.ROUTE_BORDER_CAPTION).assertTextEquals("Black border")
        mapDefaultSwatch.assertContentDescriptionEquals("Map default border").assertIsNotSelected()

        mapDefaultSwatch.performClick()

        assertThat(uiState.borderHex).isEqualTo(RouteBorder.NONE_HEX)
        mapDefaultSwatch.assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.routeBorderSwatch(RouteBorder.BLACK_HEX)).assertIsNotSelected()
        composeRule.onNodeWithTag(RouteStyleTestTags.ROUTE_BORDER_CAPTION).assertTextEquals("Map default border")
    }

    @Test
    fun namesABorderStoredAnotherWayByTheSwatchItLooksLikeAndACustomOneAsCustom() {
        // A library backup restores any valid hex: white without its alpha is the white swatch.
        var uiState by mutableStateOf(
            RouteStyleUiState(hikeId = HikeId("h1"), title = "Thumsee", borderHex = "#FFFFFF", isLoaded = true)
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteStyleScreen(
                    uiState = uiState,
                    onBack = {},
                    onTintSelected = {},
                    onBorderSelected = { uiState = uiState.copy(borderHex = it) },
                    onWidthChanged = {},
                    onPatternSelected = {}
                )
            }
        }
        val caption = composeRule.onNodeWithTag(RouteStyleTestTags.ROUTE_BORDER_CAPTION)

        caption.assertTextEquals("White border")
        composeRule.onNodeWithTag(OpenHikesTestTags.routeBorderSwatch(RouteBorder.WHITE_HEX)).assertIsSelected()
        // Beside its label while the two fit on one line.
        val label = composeRule.onNodeWithText("Border").getUnclippedBoundsInRoot()
        assertThat(caption.getUnclippedBoundsInRoot().left).isGreaterThan(label.right)

        // A color no swatch draws, as the iOS color well can pick: named, and left as it was saved.
        uiState = uiState.copy(borderHex = "#3366CCFF")
        caption.assertTextEquals("Custom border")
        RouteBorder.borderSwatches.forEach { swatch ->
            composeRule.onNodeWithTag(OpenHikesTestTags.routeBorderSwatch(swatch)).assertIsNotSelected()
        }
        assertThat(uiState.borderHex).isEqualTo("#3366CCFF")

        // Six digits are opaque whatever they end in: a restored black is the black swatch, not
        // No border, and a restored yellow is a custom border.
        uiState = uiState.copy(borderHex = "#000000")
        caption.assertTextEquals("Black border")
        composeRule.onNodeWithTag(OpenHikesTestTags.routeBorderSwatch(RouteBorder.BLACK_HEX)).assertIsSelected()
        uiState = uiState.copy(borderHex = "#FFFF00")
        caption.assertTextEquals("Custom border")
        val noBorderSwatch = OpenHikesTestTags.routeBorderSwatch(RouteBorder.TRANSPARENT_HEX)
        composeRule.onNodeWithTag(noBorderSwatch).assertIsNotSelected()
    }

    @Test
    @Config(qualifiers = "de")
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text measured with real glyphs, as a phone lays it out.
    fun theBorderCaptionStandsUnderItsLabelWhereTheyCannotShareALine() {
        // German at 200% in a 242 dp side panel: beside the label the caption had a word's width.
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(242.dp)) {
                        RouteStyleScreen(
                            uiState = RouteStyleUiState(
                                hikeId = HikeId("h1"),
                                title = "Thumsee",
                                borderHex = RouteBorder.NONE_HEX,
                                isLoaded = true
                            ),
                            onBack = {},
                            onTintSelected = {},
                            onBorderSelected = {},
                            onWidthChanged = {},
                            onPatternSelected = {}
                        )
                    }
                }
            }
        }
        val caption = composeRule.onNodeWithTag(RouteStyleTestTags.ROUTE_BORDER_CAPTION)
            .performScrollTo()
            .assertTextEquals("Standardumrandung der Karte")
        val label = composeRule.onNodeWithText("Umrandung").getUnclippedBoundsInRoot()
        val captionBounds = caption.getUnclippedBoundsInRoot()

        assertWithMessage("caption $captionBounds label $label").that(captionBounds.top).isAtLeast(label.bottom)
        assertThat(captionBounds.left).isEqualTo(label.left)
    }
}
