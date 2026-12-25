package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TopSearchJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
        communitySessionStore.clearTitleSearch()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun searchPillFloatsOverTheMapWithSettingsAndStaysUsableAboveTheExpandedSheet() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val root = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot()
            val pill = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).getUnclippedBoundsInRoot()
            assertThat(visibleSearchHeight()).isEqualTo(48.dp)
            val settings = composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val mapModes = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).getUnclippedBoundsInRoot()
            val halfSheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()

            // The pill sits at the top of the map, outside the sheet, with Settings inside it and
            // the secondary toolbar beneath it.
            assertThat(pill.top.value).isLessThan(root.bottom.value * 0.15f)
            assertThat(pill.bottom.value).isLessThan(halfSheet.top.value)
            assertThat(settings.left.value).isAtLeast(pill.left.value)
            assertThat(settings.right.value).isAtMost(pill.right.value)
            assertThat(settings.bottom.value).isAtMost(pill.bottom.value)
            assertThat(mapModes.top.value).isAtLeast(pill.bottom.value)

            // Dragging the sheet all the way up stops beneath the pill instead of covering it.
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()
            val expandedSheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(expandedSheet.top.value).isLessThan(halfSheet.top.value)
            assertThat(expandedSheet.top.value).isAtLeast(pill.bottom.value)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), WAIT_MILLIS)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h880dp-port", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextGrowsTheSearchPillAndLeavesRoomForTheChipsAndSettings() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val pill = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).getUnclippedBoundsInRoot()
            val settings = composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val chip = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertThat(visibleSearchHeight()).isGreaterThan(48.dp)
            assertThat(settings.height).isAtLeast(48.dp)
            assertThat(chip.top).isAtLeast(pill.bottom)
            openSearchAndType("Königssee")
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertTextContains("Königssee")
        }
    }

    @Test
    fun backingOutDiscardsWhatWasTypedWhileAChosenPlaceOpensItsSheet() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)

            // Abandoning a search opened from an empty pill leaves the pill empty.
            openSearchAndType("Konig")
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()

            // Choosing a place closes search onto the place's own sheet.
            openSearchAndType("Konigssee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithText("Königssee").assertIsDisplayed()

            // Closing the place returns to an empty pill without opening search.
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertDoesNotExist()
        }
    }

    @Test
    fun pushedRoutesKeepTheWholeMapAndWideWindowsDockSearchInTheSidePanel() {
        ActivityScenario.launch<MainActivity>(searchIntent(importGpx = TestFixtures.THUMSEE_LOOP_FAST_NAME)).use { _ ->
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()

            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        }

        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
        ActivityScenario.launch<MainActivity>(searchIntent(importGpx = TestFixtures.THUMSEE_LOOP_FAST_NAME)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)
            val panel = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).getUnclippedBoundsInRoot()
            val search = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val settings = composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()

            assertThat(search.left.value).isAtLeast(panel.left.value)
            assertThat(search.right.value).isAtMost(panel.right.value)
            assertThat(settings.right.value).isAtMost(panel.right.value)

            // Results list in the panel beside the map; no full-screen search takes over.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Thumsee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_RESULTS), WAIT_MILLIS)
            val results = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_RESULTS).getUnclippedBoundsInRoot()
            assertThat(results.right.value).isAtMost(panel.right.value)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertDoesNotExist()
        }
    }

    @Test
    fun anOpenSearchMovesBetweenTheTopBarAndTheSidePanelWhenTheWindowChangesSize() {
        enterTouchMode()
        ActivityScenario.launch<MainActivity>(searchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            openSearchAndType("Konigssee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)

            // Widening into the side panel hands the search to the docked field, results and all.
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
                .assertTextContains("Konigssee")
                .assertIsFocused()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertDoesNotExist()

            // Narrowing again reopens it in the full-screen search over the map.
            RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertTextContains("Konigssee")

            // Backing out still ends the search and discards the query.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
        }
    }

    @Test
    fun typingAndReceivingSuggestionsLeaveTheCoveredHomeSheetAlone() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            openSearchAndType("K")
            composeRule.waitForIdle()

            ComposableRunWatch.open("app.openhikes.shell.").use { watch ->
                composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Konigssee")
                composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)
                composeRule.waitForIdle()
                assertThat(watch.runs.filter { ".HomeSheetHost (" in it }).isEmpty()
            }
        }
    }

    @Test
    fun widenedLiveTheSidePanelKeepsShowingTheResultsOfTheOpenSearch() {
        enterTouchMode()
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            openSearchAndType("Konigssee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)

            // Resized in place, as a desktop window or a split-screen divider does.
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
                .assertTextContains("Konigssee")
                .assertIsFocused()
        }
    }

    /**
     * Phones run in touch mode, where a window regaining focus does not hand it to the first text
     * field. Robolectric starts outside it, which would focus the docked field on its own.
     */
    private fun enterTouchMode() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    // Measure the visible pill. The untrimmed Material text field includes extra vertical padding.
    private fun visibleSearchHeight() = with(composeRule.density) {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).fetchSemanticsNode().boundsInRoot.height.toDp()
    }

    private fun openSearchAndType(text: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement(text)
    }

    private fun searchIntent(importGpx: String? = null): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_SEARCH, MapSearchLaunchScenarios.SEEDED)
            if (importGpx != null) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, importGpx)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
