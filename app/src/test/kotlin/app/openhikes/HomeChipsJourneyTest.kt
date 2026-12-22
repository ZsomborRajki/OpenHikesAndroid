package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class HomeChipsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Inject
    lateinit var communityOverlayState: CommunityOverlayState

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
    }

    @Test
    fun chipsFloatUnderTheSearchPillAndStayUsableAboveTheExpandedSheet() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON), WAIT_MILLIS)
            val search = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).getUnclippedBoundsInRoot()
            val community = chipBounds(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY)
            val makeTrail = chipBounds(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val importGpx = chipBounds(OpenHikesTestTags.IMPORT_GPX_BUTTON)
            val offlineMaps = composeRule.onNodeWithTag(OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP)
                .getUnclippedBoundsInRoot()
            val mapModes = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).getUnclippedBoundsInRoot()

            // One row beneath the search pill, with the secondary toolbar pushed below it.
            listOf(community, makeTrail, importGpx, offlineMaps).forEach { chip ->
                assertThat(chip.top.value).isAtLeast(search.bottom.value)
                assertThat((chip.bottom - chip.top).value).isAtLeast(MIN_TOUCH_TARGET_DP)
                assertThat(mapModes.top.value).isAtLeast(chip.bottom.value)
            }
            assertThat(makeTrail.left.value).isAtLeast(community.right.value)
            assertThat(importGpx.left.value).isAtLeast(makeTrail.right.value)
            assertThat(offlineMaps.left.value).isAtLeast(importGpx.right.value)

            // The fully expanded sheet stops beneath the chips, since one of them picks its list.
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()
            val expandedSheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(expandedSheet.top.value).isAtLeast(community.bottom.value)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsDisplayed()
        }
    }

    @Test
    fun communityChipSwitchesTheSheetAndTheMapBetweenMyHikesAndCommunityTrails() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            val loopId = CommunityIdentity.curated(4_811_001L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsNotSelected()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE).assertDoesNotExist()
            composeRule.waitUntilMainLooperShows { renderer.lastCommunityOverlay.value != null }

            // Turning the chip off returns to the hiker's own library and clears the map.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsNotSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).assertDoesNotExist()
            composeRule.waitUntilMainLooperShows { renderer.lastCommunityOverlay.value == null }
        }
    }

    /** The map's handler comes with the overlay, which is built after the search has begun. */
    @Test
    fun turningTheCommunityChipOffEndsBrowsingBeforeTheMapHasItsHandler() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilMainLooperShows { communityOverlayState.interactionHandler != null }
            composeRule.runOnIdle { communityOverlayState.clear() }

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE), WAIT_MILLIS)

            assertThat(communitySessionStore.snapshot.value.isBrowsing).isFalse()
        }
    }

    @Test
    fun communityChoiceSurvivesOpeningAndClosingAnotherScreen() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            val loopId = CommunityIdentity.curated(4_811_001L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN), WAIT_MILLIS)
            // A pushed route keeps the whole map: the chips leave with the search pill.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsSelected()
        }
    }

    @Test
    fun makeATrailChipOpensTheTrailMakerFromAPeekingSheet() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON), WAIT_MILLIS)
            val peekingSheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), WAIT_MILLIS)
            composeRule.waitForIdle()

            // The sheet rises so the new screen is usable, as it did from the old toolbar button.
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(sheet.top.value).isLessThan(peekingSheet.top.value)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).assertDoesNotExist()
        }
    }

    @Test
    fun offlineMapsChipLowersAFullyExpandedSheetSoCountriesCanBeTapped() {
        assertShortcutOpensAtHalfSheetFromExpanded(
            chipTag = OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP,
            screenTag = OpenHikesTestTags.OFFLINE_MAPS_SCREEN
        )
    }

    @Test
    fun makeATrailChipLowersAFullyExpandedSheetSoRoutePointsCanBePlaced() {
        assertShortcutOpensAtHalfSheetFromExpanded(
            chipTag = OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON,
            screenTag = OpenHikesTestTags.TRAIL_MAKER_SCREEN
        )
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun onWideWindowsTheChipsDockInTheSidePanelUnderTheSearchField() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON), WAIT_MILLIS)
            val panel = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).getUnclippedBoundsInRoot()
            val search = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).getUnclippedBoundsInRoot()
            val community = chipBounds(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY)
            val makeTrail = chipBounds(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)

            listOf(community, makeTrail).forEach { chip ->
                assertThat(chip.top.value).isAtLeast(search.bottom.value)
                assertThat(chip.left.value).isAtLeast(panel.left.value)
                assertThat(chip.right.value).isAtMost(panel.right.value)
                assertThat((chip.bottom - chip.top).value).isAtLeast(MIN_TOUCH_TARGET_DP)
            }

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityHikeRow(CommunityIdentity.curated(4_811_001L))),
                WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsSelected()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun importFromCommunityReturnsToMyHikesAndOpensThePicker() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick().assertIsSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performScrollTo().assertIsDisplayed()
                .performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE), WAIT_MILLIS)
            scenario.onActivity { activity ->
                val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
                assertThat(request.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
                assertThat(request.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)).isTrue()
            }
        }
    }

    private fun assertShortcutOpensAtHalfSheetFromExpanded(chipTag: String, screenTag: String) {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(chipTag), WAIT_MILLIS)
            composeRule.waitForIdle()
            val halfSheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()

            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()
            val expandedSheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(expandedSheet.top.value).isLessThan(halfSheet.top.value)

            // Both screens are used by tapping the map, so they must not open over a covered map.
            composeRule.onNodeWithTag(chipTag).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(screenTag), WAIT_MILLIS)
            composeRule.waitForIdle()
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(sheet.top.value).isWithin(1f).of(halfSheet.top.value)
        }
    }

    private fun chipBounds(tag: String) = composeRule.onNodeWithTag(tag)
        .assertIsDisplayed()
        .getUnclippedBoundsInRoot()

    private fun baseIntent(expandedSheet: Boolean): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, expandedSheet)
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, true)
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, true)
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, true)
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.7215,12.8250")
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.CURATED)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val MIN_TOUCH_TARGET_DP = 48f
    }
}
