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
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.location.TrailWalkStartNotice
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class MapTipOverlayTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w411dp-h891dp-port", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun offlineSearchLeavesTheWalkAndDownloadedMapOfferInReach() {
        var used = false
        val notices = MutableStateFlow<MapBasemapNotice?>(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OPENFREEMAP))
        val tips = MutableStateFlow(FirstRunTipsState())
        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tips,
                sheetDetent = SheetDetent.PEEK,
                communityChrome = MapCommunityChromeState(
                    searchPill = {
                        MapCommunitySearchPillState(
                            isVisible = true,
                            isEnabled = true,
                            isSearching = false,
                            notice = CuratedTrailNotice.Offline
                        )
                    }
                ),
                walkChrome = walkJustStarted(),
                basemapChrome = MapBasemapChromeState(
                    noticeFlow = notices,
                    onUseDownloadedMap = { used = true }
                )
            )
        }
        val search = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE).assertIsDisplayed()
        val walk = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_STARTED_PILL).assertIsDisplayed()
        val offer = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).assertIsDisplayed()
        assertThat(walk.getUnclippedBoundsInRoot().top).isGreaterThan(search.getUnclippedBoundsInRoot().bottom)
        assertThat(offer.getUnclippedBoundsInRoot().top).isGreaterThan(walk.getUnclippedBoundsInRoot().bottom)
        offer.performTouchInput { click(center) }
        composeRule.runOnIdle { assertThat(used).isTrue() }
    }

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
                    searchPill = { MapCommunitySearchPillState(isVisible = true) },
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
                    searchPill = {
                        MapCommunitySearchPillState(
                            isVisible = true,
                            isEnabled = pillEnabled,
                            isSearching = false
                        )
                    }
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
        val tipsFlow = MutableStateFlow(freshEmptyLibraryTipsState())

        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tipsFlow,
                walkChrome = walkJustStarted()
            )
        }
        composeRule.waitForIdle()

        val noticeBounds = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_STARTED_PILL)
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

        // The tip pushes the attribution pill up and stays clear of the walk notice.
        assertThat(attributionBounds.bottom.value).isAtMost(tipBounds.top.value)
        assertThat(tipBounds.top.value).isAtLeast(noticeBounds.bottom.value)
    }

    @Test
    fun makeTrailTipSitsDirectlyUnderTheHomeChipsOnceTheRecordTipIsRetired() {
        val tipsFlow = MutableStateFlow(
            freshEmptyLibraryTipsState().copy(retiredTips = setOf(FirstRunTip.RECORD_HIKE))
        )

        composeRule.setContent {
            TipControlsHost(width = 411.dp, height = 891.dp, tipsFlow = tipsFlow)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Make a Trail", substring = true).assertIsDisplayed()
        val tipBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val toolbarBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        // Just beneath the chrome the shell draws above the controls, and beside the toolbar.
        assertThat(tipBounds.top).isAtLeast(TOP_CHROME_INSET)
        assertThat(tipBounds.top).isLessThan(TOP_CHROME_INSET + 24.dp)
        assertThat(tipBounds.right.value).isAtMost(toolbarBounds.left.value)
    }

    @Test
    fun chipTipDropsBelowAWalkNoticeInsteadOfCoveringIt() {
        val tipsFlow = MutableStateFlow(
            freshEmptyLibraryTipsState().copy(retiredTips = setOf(FirstRunTip.RECORD_HIKE))
        )

        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tipsFlow,
                walkChrome = walkJustStarted()
            )
        }
        composeRule.waitForIdle()

        val noticeBounds = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_STARTED_PILL)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val tipBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertThat(tipBounds.top.value).isAtLeast(noticeBounds.bottom.value)
    }

    @Test
    fun chipTipClearsLeadingChromeEvenBeforeItIsFirstMeasured() {
        assertThat(leadingChromeClearance(hasWalkNotice = false, measuredHeight = 0.dp)).isEqualTo(0.dp)
        // Any notice there counts once it is measured, with the gap a tip keeps to other chrome.
        assertThat(leadingChromeClearance(hasWalkNotice = false, measuredHeight = 52.dp)).isGreaterThan(52.dp)
        // The walk notice has just appeared and has no measured height yet.
        assertThat(leadingChromeClearance(hasWalkNotice = true, measuredHeight = 0.dp)).isGreaterThan(48.dp)
    }

    @Test
    fun communityTipIsShownUnderTheChipsOnlyWhileItsChipIsOffered() {
        val tipsFlow = MutableStateFlow(
            FirstRunTipsState(
                isEnabled = true,
                retiredTips = setOf(FirstRunTip.RECORD_HIKE, FirstRunTip.MAKE_TRAIL)
            )
        )
        var showsCommunityChip by mutableStateOf(false)

        composeRule.setContent {
            TipControlsHost(
                width = 411.dp,
                height = 891.dp,
                tipsFlow = tipsFlow,
                showsCommunityChip = showsCommunityChip
            )
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()

        showsCommunityChip = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
        composeRule.onNodeWithText("Find Trails", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w800dp-h400dp-land")
    fun chipTipsStayOffTheMapWhenTheChipsAreDockedInTheSidePanel() {
        val tipsFlow = MutableStateFlow(
            freshEmptyLibraryTipsState().copy(retiredTips = setOf(FirstRunTip.RECORD_HIKE))
        )

        composeRule.setContent {
            TipControlsHost(
                width = 800.dp,
                height = 400.dp,
                tipsFlow = tipsFlow,
                shellLayout = ShellLayout.SIDE_PANEL,
                sidePanelEdge = 338.dp
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w800dp-h400dp-land")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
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
        const val RECORD_POINTER_CENTER_ABOVE_CARD_BOTTOM = 24f

        /** Height of the search bar and home chips the shell draws above the controls. */
        val TOP_CHROME_INSET = MapTopSearchBarDefaultExtent + HomeChipRowDefaultExtent
    }

    private fun freshEmptyLibraryTipsState() = FirstRunTipsState(
        isEnabled = true,
        audience = CreationTipsAudience(library = CreationTipsAudience.LibraryStatus.EMPTY)
    )

    private fun walkJustStarted() = MapWalkChromeState(
        session = TrailWalkSessionState(startNotice = TrailWalkStartNotice(HikeId("h-1"), "Thumsee Loop"))
    )

    @Composable
    private fun TipControlsHost(
        width: Dp,
        height: Dp,
        tipsFlow: StateFlow<FirstRunTipsState>,
        shellLayout: ShellLayout = ShellLayout.BOTTOM_SHEET,
        sheetDetent: SheetDetent = SheetDetent.HALF,
        sidePanelEdge: Dp = 0.dp,
        communityChrome: MapCommunityChromeState = MapCommunityChromeState(),
        walkChrome: MapWalkChromeState = MapWalkChromeState(),
        basemapChrome: MapBasemapChromeState = MapBasemapChromeState(),
        showsCommunityChip: Boolean = false
    ) {
        OpenHikesTheme(dynamicColor = false) {
            Box(modifier = Modifier.size(width = width, height = height)) {
                MapFloatingControls(
                    shellLayout = shellLayout,
                    sheetDetent = sheetDetent,
                    sheetTopOffsetProvider = { if (sheetDetent == SheetDetent.PEEK) 800f else 440f },
                    sidePanelEdge = sidePanelEdge,
                    overlayState = MapOverlayState(),
                    showAttributionDialog = false,
                    isOnHome = true,
                    showsCommunityChip = showsCommunityChip,
                    topChromeInset = if (shellLayout == ShellLayout.BOTTOM_SHEET) TOP_CHROME_INSET else 0.dp,
                    communityChrome = communityChrome,
                    walkChrome = walkChrome,
                    basemapChrome = basemapChrome,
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
