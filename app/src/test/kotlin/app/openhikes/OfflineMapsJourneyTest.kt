package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class OfflineMapsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var offlineCountryRepository: OfflineCountryRepository

    @Inject
    lateinit var launchConfigHolder: LaunchConfigHolder

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun onlyChoosingOfflineMapsLowersExpandedMapModesOverAnExistingPicker() {
        ActivityScenario.launch<MainActivity>(seededIntent()).use {
            openOfflineMapsFromToolbar()
            val picker = hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_BACK)
            composeRule.waitUntilExactlyOneExists(picker, JOURNEY_WAIT_MILLIS)
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET)
            val halfTop = sheet.getUnclippedBoundsInRoot().top

            fun expandMapModes() {
                composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).assertIsDisplayed().performClick()
                composeRule.waitUntilExactlyOneExists(
                    hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN),
                    JOURNEY_WAIT_MILLIS
                )
                composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
                assertThat(sheet.getUnclippedBoundsInRoot().top).isLessThan(halfTop)
            }

            expandMapModes()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_OFFLINE_MAPS).performClick()
            composeRule.waitUntilExactlyOneExists(picker, JOURNEY_WAIT_MILLIS)
            assertThat(sheet.getUnclippedBoundsInRoot().top).isEqualTo(halfTop)

            expandMapModes()
            val expandedTop = sheet.getUnclippedBoundsInRoot().top
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(picker, JOURNEY_WAIT_MILLIS)
            assertThat(sheet.getUnclippedBoundsInRoot().top).isEqualTo(expandedTop)
        }
    }

    @Test
    fun reopeningOfflineMapsFromMapModesKeepsTheSearchAndClosesOnceToHome() {
        ActivityScenario.launch<MainActivity>(seededIntent()).use {
            openOfflineMapsFromToolbar()
            val search = hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH)
            composeRule.waitUntilExactlyOneExists(search, JOURNEY_WAIT_MILLIS)
            composeRule.onNode(search).performTextReplacement("Austria")

            openOfflineMapsFromToolbar()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_BACK), JOURNEY_WAIT_MILLIS)
            composeRule.onNode(search).assertTextEquals("Austria")
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_BACK).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), JOURNEY_WAIT_MILLIS)
        }
    }

    @Test
    fun seededOfflineMapsListsByNameTogglesDetailFramesSelectionAndExpandsUsGroup() {
        ActivityScenario.launch<MainActivity>(seededIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openOfflineMapsFromToolbar()

            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            assertThat(renderer.lastOverlayState.value?.countryOutlines).hasSize(10)

            // Extra Detail and Elevation Data both start ON; toggling Extra Detail OFF halves Austria's size.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).assertIsOn()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ELEVATION_DATA).assertIsOn()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-AT")
            composeRule.onNodeWithText("1.47 GB").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("head")
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-AT")
            composeRule.waitUntilAtLeastOneExists(hasText("735 MB"), timeoutMillis = JOURNEY_WAIT_MILLIS)

            // Selecting Austria highlights its row and frames the map camera.
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("AT")).performClick()
            // The list is rebuilt off the main thread, so the selection lands a frame after the click.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.offlineCountry("AT")) and isSelected(),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("AT")).assertIsSelected()
            composeRule.waitUntilMainLooperShows {
                renderer.handledCommands.value.any { it is MapCameraCommand.FitBounds }
            }

            // Expand US split-country group (3 regions) -> Colorado & Wyoming.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("group-US")
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryGroup("US")).assertIsDisplayed().performClick()
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.offlineCountryGroup("US")) and hasStateDescription("Expanded"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("group-US-US-CO")
            composeRule.onNodeWithText("Colorado").assertIsDisplayed()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun offlineSearchMatchesTheMapSearchHeight() {
        assertSearchHeightsMatch()
    }

    @Test
    @Config(fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun offlineSearchMatchesTheMapSearchHeightWithLargeText() {
        assertSearchHeightsMatch()
    }

    private fun assertSearchHeightsMatch() {
        ActivityScenario.launch<MainActivity>(seededIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), JOURNEY_WAIT_MILLIS)
            val mapSearch = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
            // Compare the visible pills, excluding the padding inside Material's text fields.
            val mapHeight = mapSearch.fetchSemanticsNode().boundsInRoot.height

            openOfflineMapsFromToolbar()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            val offlineSearch = composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH)
            assertThat(offlineSearch.fetchSemanticsNode().boundsInRoot.height).isEqualTo(mapHeight)
            offlineSearch.performTextReplacement("Austria")
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_CLEAR_SEARCH).assertIsDisplayed()
            assertThat(offlineSearch.fetchSemanticsNode().boundsInRoot.height).isEqualTo(mapHeight)
        }
    }

    @Test
    fun seededOfflineMapsSearchesRanksSortsLargestAndSelectsOnMapTap() {
        ActivityScenario.launch<MainActivity>(seededIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openOfflineMapsFromToolbar()
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // Search "wa" puts Washington, United States above Norway and hides sort button.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH).performTextReplacement("wa")
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.offlineCountry("US-WA")),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ORDER_BUTTON).assertDoesNotExist()
            val waBounds = composeRule
                .onNodeWithTag(OpenHikesTestTags.offlineCountry("US-WA"))
                .getUnclippedBoundsInRoot()
            val noBounds = composeRule
                .onNodeWithTag(OpenHikesTestTags.offlineCountry("NO"))
                .getUnclippedBoundsInRoot()
            assertThat(waBounds.top).isLessThan(noBounds.top)

            // Search "united" matches Colorado, United States; "Atlantis" shows empty state.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH).performTextReplacement("united")
            composeRule.waitUntilAtLeastOneExists(
                hasText("Colorado, United States"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH).performTextReplacement("Atlantis")
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_EMPTY_SEARCH),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // Clear search and sort by Largest -> France appears above Germany.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_CLEAR_SEARCH).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_ORDER_BUTTON),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ORDER_BUTTON).performClick()
            composeRule.onNodeWithText("Largest").performClick()
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_ORDER_BUTTON) and hasStateDescription("Largest"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("section-all-countries")
            val frBounds = composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("FR")).getUnclippedBoundsInRoot()
            val deBounds = composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("DE")).getUnclippedBoundsInRoot()
            assertThat(frBounds.top).isLessThan(deBounds.top)

            // Map tap inside Germany selects DE directly.
            renderer.simulateMapTap(GeoCoordinate(latitude = 50.0, longitude = 10.5))
            composeRule.waitUntilMainLooperShows {
                renderer.lastOverlayState.value?.countryOutlines?.any { it.countryId == "DE" && it.isSelected } == true
            }
        }
    }

    @Test
    fun opensNearestHikerLocationAndShowsSameCountriesFromSettings() {
        val intent = seededIntent().apply {
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.718420,12.831774")
        }

        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            openOfflineMapsFromToolbar()
            composeRule.waitUntilAtLeastOneExists(hasText("Nearby"), timeoutMillis = JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("section-nearby")
            val deBounds = composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("DE")).getUnclippedBoundsInRoot()
            val atBounds = composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("AT")).getUnclippedBoundsInRoot()
            assertThat(deBounds.top).isLessThan(atBounds.top)

            // Close to home. Settings → Storage → Offline Maps shows the same countries.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_BACK).assertContentDescriptionEquals("Close")
                .performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_OFFLINE_MAPS).performScrollTo().performClick()
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-AT")
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("AT")).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_BACK).assertContentDescriptionEquals("Back")
                .performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
        }
    }

    @Test
    fun hikeDetailOffersOnlyTheCountryItsTrailCrosses() {
        val intent = seededIntent().apply {
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }

        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            composeRule.waitUntilAtLeastOneExists(
                hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("actions")
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG))
            composeRule.onNodeWithText("Download Germany", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Download Austria", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun downloadedScenarioChangesOnlyAtOfferTapWithoutAlert() {
        ActivityScenario.launch<MainActivity>(seededIntent(scenario = "downloaded")).use { _ ->
            openOfflineMapsFromToolbar()
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("SI")).assertIsDisplayed()
            composeRule.onNodeWithText("Downloaded without elevation · 396 MB").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAddOffer("SI")).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryRemoveOffer("SI")).assertDoesNotExist()

            // Flip Extra Detail OFF: Slovenia stays 396 MB and offers Remove Extra Detail.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("head")
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.offlineCountryRemoveOffer("SI")),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithText("Downloaded without elevation · 396 MB").assertIsDisplayed()
            composeRule.onNodeWithText("Remove Extra Detail · 199 MB").assertIsDisplayed()

            // Tap Remove: deletes zoom 15 immediately with no dialog and shrinks size to 198 MB.
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryRemoveOffer("SI")).performClick()
            composeRule.waitUntilAtLeastOneExists(
                hasText("Downloaded without elevation · 198 MB"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryRemoveOffer("SI")).assertDoesNotExist()

            // Flip Extra Detail back ON: offers Add Extra Detail without starting a download.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("head")
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
            composeRule.waitUntilAtLeastOneExists(
                hasTestTag(OpenHikesTestTags.offlineCountryAddOffer("SI")),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithText("Add Extra Detail · 199 MB").assertIsDisplayed()
            composeRule.onNodeWithText("Downloaded without elevation · 198 MB").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryCancel("SI")).assertDoesNotExist()
        }
    }

    @Test
    fun refusedCatalogShowsCouldnLoadAndTryAgain() {
        val intent = seededIntent(scenario = "refused")

        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            openOfflineMapsFromToolbar()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_LOAD_ERROR),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithText("Couldn’t Load Countries").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsDisplayed()
        }
    }

    @Test
    fun downloadedCountryWithRefusedRefreshShowsRetryAndRecoversWhenRestored() {
        ActivityScenario.launch<MainActivity>(seededIntent(scenario = "downloaded")).use { _ ->
            composeRule.waitUntilMainLooperShows {
                "SI" in offlineCountryRepository.state.value.installed
            }

            // Simulate the manifest host becoming unreachable before opening Offline Maps.
            launchConfigHolder.mergeWith { it.copy(offlineCountriesScenarioName = "refused") }
            openOfflineMapsFromToolbar()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_LOAD_ERROR).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsDisplayed()

            // Installed Slovenia remains visible and selectable while catalog refresh is failed.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("SI")).assertIsDisplayed().performClick()
            // The list is rebuilt off the main thread, so the selection lands a frame after the click.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.offlineCountry("SI")) and isSelected(),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("SI")).assertIsSelected()

            // The notice sits above the list, so its Retry stays on screen however the list scrolls.
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsDisplayed()

            // Restore connectivity and retry directly from the open Offline Maps screen.
            launchConfigHolder.mergeWith { it.copy(offlineCountriesScenarioName = "seeded") }
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).performClick()

            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            assertThat(offlineCountryRepository.state.value.listPhase).isEqualTo(OfflineListPhase.LOADED)
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-AT")
            composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("AT")).assertIsDisplayed()
        }
    }

    private fun openOfflineMapsFromToolbar() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_OFFLINE_MAPS).performClick()
    }

    private fun seededIntent(scenario: String = "seeded"): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE_COUNTRIES, scenario)
        }
    }
}
