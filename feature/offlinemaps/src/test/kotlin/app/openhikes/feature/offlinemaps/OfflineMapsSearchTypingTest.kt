package app.openhikes.feature.offlinemaps

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The page answers a key press only once its whole list is built, and typing is faster than that. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OfflineMapsSearchTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** Builds the page's list, and only when a test lets it. */
    private val listBuilder = StandardTestDispatcher()
    private val mapClaimCoordinator = MapClaimCoordinator()
    private val viewModelStore = ViewModelStore()

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    @Test
    fun aCountryTypedFasterThanThePageAnswersKeepsEveryLetter() {
        val viewModel = showPage()

        "liechtenstein".forEach { letter -> searchField().performTextInput(letter.toString()) }

        assertThat(viewModel.uiState.value.searchQuery).isEmpty()
        assertSearchShows("liechtenstein")
        assertThat(viewModel.searchQuery.value).isEqualTo("liechtenstein")
        buildList()
        assertSearchShows("liechtenstein")
        assertThat(viewModel.uiState.value.searchQuery).isEqualTo("liechtenstein")
    }

    @Test
    fun aTapOnTheMapClearsASearchThePageHasNotAnsweredYet() {
        val viewModel = showPage()
        searchField().performTextInput("Austria")

        composeRule.runOnIdle { mapClaimCoordinator.dispatchMapTap(COLORADO) }
        composeRule.waitForIdle()

        assertThat(viewModel.uiState.value.searchQuery).isEmpty()
        assertSearchShows("")
        searchField().performTextInput("United")
        buildList()
        assertSearchShows("United")
    }

    @Test
    fun theClearButtonEmptiesTheSearchAtOnceAndGivesUpFocus() {
        val viewModel = showPage()
        searchField().performClick()
        searchField().performTextInput("Austria")
        searchField().assertIsFocused()

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_CLEAR_SEARCH).performClick()

        assertSearchShows("")
        searchField().assertIsNotFocused()
        assertThat(viewModel.searchQuery.value).isEmpty()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_CLEAR_SEARCH).assertDoesNotExist()
        buildList()
        assertSearchShows("")
    }

    private fun showPage(): OfflineMapsViewModel {
        val viewModel = OfflineMapsViewModel(
            overMap = true,
            offlineCountryRepository = FakeOfflineCountryRepository(
                OfflineCountriesState(
                    isPrepared = true,
                    listPhase = OfflineListPhase.LOADED,
                    offered = OfflineCountryManifestParser
                        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
                        .readableCountries
                )
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = mapClaimCoordinator,
            locationFeed = FakeLocationFeed(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            defaultDispatcher = listBuilder,
            applicationScope = TestScope()
        )
        viewModelStore.put("offline", viewModel)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsRoute(overMap = true, onBack = {}, viewModel = viewModel)
            }
        }
        buildList()
        return viewModel
    }

    /** Lets the page catch up, over the hops between the list's dispatcher and the main thread. */
    private fun buildList() = repeat(3) {
        composeRule.waitForIdle()
        listBuilder.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()
    }

    private fun searchField() = composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH)

    private fun assertSearchShows(text: String) {
        searchField().assert(
            SemanticsMatcher("holds \"$text\"") { node ->
                node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
            }
        )
    }

    private companion object {
        val COLORADO = GeoCoordinate(latitude = 39.0, longitude = -105.5)
    }
}
