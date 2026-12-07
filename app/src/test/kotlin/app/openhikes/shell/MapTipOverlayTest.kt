package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class MapTipOverlayTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun communitySearchPillRemainsTappableWhenCreationTipIsDue() {
        var searchClicks = 0
        val tipsFlow = MutableStateFlow(freshEmptyLibraryTipsState())
        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tipsFlow,
                communityChrome = MapCommunityChromeState(
                    searchPill = MapCommunitySearchPillState(isVisible = true, isEnabled = true, isSearching = false),
                    onSearchThisArea = { searchClicks += 1 }
                )
            )
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA)
            .assertIsDisplayed()
            .performTouchInput { click(center) }
        assertThat(searchClicks).isEqualTo(1)
    }

    @Test
    fun searchThisAreaTipWaitsUntilPillIsEnabled() {
        val tipsFlow = MutableStateFlow(
            FirstRunTipsState(
                isEnabled = true,
                retiredTips = setOf(FirstRunTip.RECORD_HIKE, FirstRunTip.MAKE_TRAIL, FirstRunTip.COMMUNITY_TAB)
            )
        )
        var pillEnabled by mutableStateOf(false)

        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tipsFlow,
                communityChrome = MapCommunityChromeState(
                    searchPill = MapCommunitySearchPillState(
                        isVisible = true,
                        isEnabled = pillEnabled,
                        isSearching = false
                    )
                )
            )
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()

        pillEnabled = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
        composeRule.onNodeWithText("Search Somewhere Else", substring = true).assertIsDisplayed()
    }

    @Test
    fun recordTipPointsAtRecordButtonAndLiftsAttributionInsteadOfCoveringIt() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val weatherFlow = MutableStateFlow<WeatherBadgeState>(
            WeatherBadgeState.Reading(
                snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = 18.0),
                subject = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
            )
        )
        val tipsFlow = MutableStateFlow(freshEmptyLibraryTipsState())

        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tipsFlow,
                weatherChrome = MapWeatherChromeState(badgeStateFlow = weatherFlow, nowEpochMillisProvider = { now })
            )
        }
        composeRule.waitForIdle()

        val weatherBounds = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val tipBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val recordBounds = composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val attributionBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        // The card rests on the Record button's baseline with its pointer level with the
        // middle of the button, and stops short of the button itself.
        val recordCenterY = (recordBounds.top.value + recordBounds.bottom.value) / 2f
        assertThat(tipBounds.bottom.value).isWithin(1f).of(recordBounds.bottom.value)
        assertThat(tipBounds.bottom.value - RECORD_POINTER_CENTER_ABOVE_CARD_BOTTOM).isWithin(1f).of(recordCenterY)
        assertThat(tipBounds.right.value).isAtMost(recordBounds.left.value)

        // The tip pushes the attribution pill up and stays clear of the weather badge.
        assertThat(attributionBounds.bottom.value).isAtMost(tipBounds.top.value)
        assertThat(tipBounds.top.value).isAtLeast(weatherBounds.bottom.value)
    }

    @Test
    fun makeTrailTipPointsAtTheToolbarButtonOnceTheRecordTipIsRetired() {
        val tipsFlow = MutableStateFlow(
            freshEmptyLibraryTipsState().copy(retiredTips = setOf(FirstRunTip.RECORD_HIKE))
        )

        composeRule.setContent {
            TipControlsHost(width = 411.dp, height = 891.dp, tipsFlow = tipsFlow)
        }
        composeRule.waitForIdle()

        val tipBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val makeTrailBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val makeTrailCenterY = (makeTrailBounds.top.value + makeTrailBounds.bottom.value) / 2f

        assertThat(tipBounds.right.value).isAtMost(makeTrailBounds.left.value)
        assertThat(makeTrailCenterY).isAtLeast(tipBounds.top.value)
        assertThat(makeTrailCenterY).isAtMost(tipBounds.bottom.value)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w800dp-h400dp-land")
    fun narrowSidePanelAt200FontScaleDefersOverlayUntilSpaceFits() {
        val tipsFlow = MutableStateFlow(freshEmptyLibraryTipsState())
        var boxWidth: Dp by mutableStateOf(320.dp)
        var panelEdge: Dp by mutableStateOf(136.dp)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                TipControlsHost(
                    width = boxWidth,
                    height = 400.dp,
                    tipsFlow = tipsFlow,
                    shellLayout = ShellLayout.SIDE_PANEL,
                    sidePanelEdge = panelEdge
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()

        boxWidth = 800.dp
        panelEdge = 338.dp
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
        val titleBounds = composeRule.onNodeWithText("Record a Hike", substring = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertThat(titleBounds.right - titleBounds.left).isGreaterThan(80.dp)
    }

    private companion object {
        const val RECORD_POINTER_CENTER_ABOVE_CARD_BOTTOM = 28f
    }

    private fun freshEmptyLibraryTipsState() = FirstRunTipsState(
        isEnabled = true,
        audience = CreationTipsAudience(library = CreationTipsAudience.LibraryStatus.EMPTY)
    )

    @Composable
    private fun TipControlsHost(
        width: Dp,
        height: Dp,
        tipsFlow: StateFlow<FirstRunTipsState>,
        shellLayout: ShellLayout = ShellLayout.BOTTOM_SHEET,
        sidePanelEdge: Dp = 0.dp,
        communityChrome: MapCommunityChromeState = MapCommunityChromeState(),
        weatherChrome: MapWeatherChromeState = MapWeatherChromeState()
    ) {
        OpenHikesTheme(dynamicColor = false) {
            Box(modifier = Modifier.size(width = width, height = height)) {
                MapFloatingControls(
                    shellLayout = shellLayout,
                    sheetDetent = SheetDetent.HALF,
                    sheetTopOffsetProvider = { 440f },
                    sidePanelEdge = sidePanelEdge,
                    overlayState = MapOverlayState(),
                    showAttributionDialog = false,
                    showTrailMakerButton = true,
                    communityChrome = communityChrome,
                    weatherChrome = weatherChrome,
                    tipChrome = MapTipChromeState(tipsStateFlow = tipsFlow),
                    onOpenMapModes = {},
                    onOpenAttributionDialog = {},
                    onDismissAttributionDialog = {},
                    onOpenUrl = {}
                )
            }
        }
    }
}
