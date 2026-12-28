package app.openhikes.feature.offlinemaps

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertValueEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDirectoryBuilder
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryOffer
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class OfflineMapsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries

    @Test
    fun rendersBannerSwitchesUnfinishedAndDownloadedActions() {
        val germany = seededCountries.first { it.id == "DE" }
        val france = seededCountries.first { it.id == "FR" }
        val uiState = buildPopulatedUiState(germany = germany, france = france)
        val clickedActions = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = uiState,
                    onBack = { clickedActions.add("back") },
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = { clickedActions.add("detail:$it") },
                    onSetIncludesElevation = { clickedActions.add("elevation:$it") },
                    onUseOpenHikesMap = { clickedActions.add("use-openhikes") },
                    onDownload = {},
                    onRetry = { clickedActions.add("retry:$it") },
                    onRepair = {},
                    onCancel = {},
                    onDelete = { clickedActions.add("delete:$it") },
                    onExtend = { clickedActions.add("extend:$it") },
                    onTrim = { clickedActions.add("trim:$it") },
                    onRefresh = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_USE_OPENHIKES_MAP).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).assertIsOn().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ELEVATION_DATA).assertIsOn().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("unfinished-${france.id}")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction(france.id)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-${germany.id}")
        composeRule.onNodeWithText("Downloaded without elevation", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryDelete(germany.id)).performClick()

        assertThat(clickedActions).containsAtLeast(
            "use-openhikes",
            "detail:false",
            "elevation:false",
            "retry:FR",
            "delete:DE"
        )
    }

    @Test
    fun rendersDownloadedElevationBadgeAndPerCountryAddRemoveOffers() {
        val uiState = buildOffersUiState()
        val clicks = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = uiState,
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = {},
                    onExtend = { clicks.add("extend:$it") },
                    onTrim = { clicks.add("trim:$it") },
                    onRefresh = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-DE")
        composeRule.onNodeWithText("Downloaded with elevation", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
        composeRule.onNodeWithText("Downloaded without elevation", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Add Elevation Data", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Remove Extra Detail", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAddOffer("SI")).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryRemoveOffer("SI")).performClick()

        assertThat(clicks).containsExactly("extend:SI", "trim:SI").inOrder()
    }

    private fun buildOffersUiState(): OfflineMapsUiState {
        val slovenia = withElevation(seededCountries.first { it.id == "SI" }, bytes = 40_000_000L)
        val germany = withElevation(seededCountries.first { it.id == "DE" }, bytes = 120_000_000L)
        val repoState = OfflineCountriesState(
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            offered = listOf(slovenia, germany),
            installed = mapOf(
                "SI" to InstalledCountryRecord(slovenia, 1_000L, hasDetail = true, hasElevation = false),
                "DE" to InstalledCountryRecord(germany, 1_000L, hasDetail = false, hasElevation = true)
            ),
            includesDetail = false,
            includesElevation = true
        )
        val directory = OfflineCountryDirectoryBuilder.build(repoState, OfflineCountrySort.NAME, locale = Locale.US)
        return OfflineMapsUiState(
            isAvailable = true,
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            includesDetail = false,
            includesElevation = true,
            downloaded = directory.downloaded,
            sections = directory.sections,
            installed = repoState.installed,
            additions = mapOf("SI" to requireNotNull(repoState.addition("SI"))),
            removals = mapOf("SI" to requireNotNull(repoState.removal("SI")))
        )
    }

    @Test
    fun offerTitlesMatchAllSixWholeSentenceCombinations() {
        val sampleFile = OfflineCountryFile(
            role = OfflineFileRole.DETAIL,
            path = "countries/SI-detail-20261117.pmtiles",
            byteCount = 2_000_000L,
            sha256 = "0".repeat(64),
            minimumZoom = 15,
            maximumZoom = 15
        )
        val size = "2.0 MB"
        val resolved = mutableMapOf<String, String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                resolved["addDetail"] = additionOfferTitle(
                    OfflineCountryOffer(setOf(OfflineCountryExtra.DETAIL), listOf(sampleFile))
                )
                resolved["addElevation"] = additionOfferTitle(
                    OfflineCountryOffer(setOf(OfflineCountryExtra.ELEVATION), listOf(sampleFile))
                )
                resolved["addBoth"] = additionOfferTitle(
                    OfflineCountryOffer(
                        setOf(OfflineCountryExtra.DETAIL, OfflineCountryExtra.ELEVATION),
                        listOf(sampleFile)
                    )
                )
                resolved["removeDetail"] = removalOfferTitle(
                    OfflineCountryOffer(setOf(OfflineCountryExtra.DETAIL), listOf(sampleFile))
                )
                resolved["removeElevation"] = removalOfferTitle(
                    OfflineCountryOffer(setOf(OfflineCountryExtra.ELEVATION), listOf(sampleFile))
                )
                resolved["removeBoth"] = removalOfferTitle(
                    OfflineCountryOffer(
                        setOf(OfflineCountryExtra.DETAIL, OfflineCountryExtra.ELEVATION),
                        listOf(sampleFile)
                    )
                )
            }
        }

        assertThat(resolved["addDetail"]).isEqualTo("Add Extra Detail · $size")
        assertThat(resolved["addElevation"]).isEqualTo("Add Elevation Data · $size")
        assertThat(resolved["addBoth"]).isEqualTo("Add Extra Detail and Elevation Data · $size")
        assertThat(resolved["removeDetail"]).isEqualTo("Remove Extra Detail · $size")
        assertThat(resolved["removeElevation"]).isEqualTo("Remove Elevation Data · $size")
        assertThat(resolved["removeBoth"]).isEqualTo("Remove Extra Detail and Elevation Data · $size")
    }

    @Test
    fun rendersCatalogCountriesAndExpandedSplitCountryGroup() {
        val austria = seededCountries.first { it.id == "AT" }
        val germany = seededCountries.first { it.id == "DE" }
        val france = seededCountries.first { it.id == "FR" }
        val uiState = buildPopulatedUiState(germany = germany, france = france)
        val clickedActions = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = uiState,
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = { clickedActions.add("group:$it") },
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = { clickedActions.add("download:$it") },
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = {},
                    onExtend = {},
                    onTrim = {},
                    onRefresh = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-${austria.id}")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction(austria.id)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("group-US")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryGroup("US")).assertIsDisplayed()
        composeRule.onNodeWithText("3 regions").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("group-US-US-CO")
        composeRule.onNodeWithText("Colorado").assertIsDisplayed()

        assertThat(clickedActions).contains("download:AT")
    }

    private fun buildPopulatedUiState(germany: OfflineCountry, france: OfflineCountry): OfflineMapsUiState {
        val repoState = OfflineCountriesState(
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            offered = seededCountries,
            installed = mapOf(
                "DE" to InstalledCountryRecord(germany, installedAtEpochMillis = 1_000L, hasDetail = true)
            ),
            downloads = mapOf(
                "FR" to OfflineCountryDownload(
                    country = france,
                    roles = listOf(OfflineFileRole.BASEMAP),
                    phase = OfflineDownloadPhase.FAILED,
                    failure = OfflineDownloadFailure.CONNECTION
                )
            )
        )
        val directory = OfflineCountryDirectoryBuilder.build(
            state = repoState,
            sort = OfflineCountrySort.NAME,
            locale = Locale.US
        )
        return OfflineMapsUiState(
            isAvailable = true,
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            sort = OfflineCountrySort.NAME,
            availableSorts = listOf(OfflineCountrySort.NAME, OfflineCountrySort.LARGEST),
            includesDetail = true,
            includesElevation = true,
            showUseOpenHikesBanner = true,
            activeMapStyleId = MapStyleId.OPENFREEMAP,
            expandedGroups = setOf("US"),
            unfinished = directory.unfinished,
            downloaded = directory.downloaded,
            sections = directory.sections,
            installed = repoState.installed,
            downloads = repoState.downloads
        )
    }

    @Test
    fun pausedDownloadRowExplainsTheWaitAndOffersCancelInsteadOfTryAgain() {
        val uiState = buildHalfwayPausedUiState(france = seededCountries.first { it.id == "FR" })
        val clickedActions = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = uiState,
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = { clickedActions.add("retry:$it") },
                    onRepair = {},
                    onCancel = { clickedActions.add("cancel:$it") },
                    onDelete = {},
                    onExtend = {},
                    onTrim = {},
                    onRefresh = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("unfinished-FR")
        composeRule.onNodeWithText(
            "Paused until Battery Saver is off and the device is cool",
            substring = true,
            useUnmergedTree = true
        )
            .assertIsDisplayed()
        composeRule.onNodeWithText("Turn off Battery Saver", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryCancel("FR")).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction("FR"))
            .assertContentDescriptionEquals("Cancel Download")
            .assertValueEquals("50% · Paused until Battery Saver is off and the device is cool")
            .performClick()

        assertThat(clickedActions).containsExactly("cancel:FR")
    }

    private fun buildHalfwayPausedUiState(france: OfflineCountry): OfflineMapsUiState {
        val basemap = france.files.first { it.role == OfflineFileRole.BASEMAP }
        val repoState = OfflineCountriesState(
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            offered = seededCountries,
            downloads = mapOf(
                "FR" to OfflineCountryDownload(
                    country = france,
                    roles = listOf(OfflineFileRole.BASEMAP),
                    phase = OfflineDownloadPhase.PAUSED_CONSERVING,
                    writtenBytes = basemap.byteCount / 2
                )
            )
        )
        val directory = OfflineCountryDirectoryBuilder.build(
            state = repoState,
            sort = OfflineCountrySort.NAME,
            locale = Locale.US
        )
        return OfflineMapsUiState(
            isAvailable = true,
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            unfinished = directory.unfinished,
            downloaded = directory.downloaded,
            sections = directory.sections,
            installed = repoState.installed,
            downloads = repoState.downloads
        )
    }

    @Test
    fun rendersLoadFailureTryAgainAndUnavailableStates() {
        var retried = false
        var refreshing by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = OfflineMapsUiState(
                        isAvailable = true,
                        isPrepared = true,
                        listPhase = OfflineListPhase.FAILED,
                        isRetryingCatalogRefresh = refreshing
                    ),
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = {},
                    onExtend = {},
                    onTrim = {},
                    onRefresh = { retried = true }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_LOAD_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t Load Countries").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).performClick()
        assertThat(retried).isTrue()
        refreshing = true
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsNotEnabled()
    }

    @Test
    fun rendersEmptySearchCardAndHidesSwitchesWhileSearching() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = OfflineMapsUiState(
                        isAvailable = true,
                        isPrepared = true,
                        listPhase = OfflineListPhase.LOADED,
                        searchQuery = "Atlantis",
                        includesDetail = false,
                        includesElevation = false,
                        searchResults = emptyList()
                    ),
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = {},
                    onExtend = {},
                    onTrim = {},
                    onRefresh = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EMPTY_SEARCH).assertIsDisplayed()
        composeRule.onNodeWithText("No Results for “Atlantis”").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ORDER_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ELEVATION_DATA).assertDoesNotExist()
    }

    @Test
    fun extraDetailAndElevationSwitchesReflectOffState() {
        val state = OfflineCountriesState(
            isPrepared = true,
            offered = seededCountries,
            includesDetail = false,
            includesElevation = false
        )
        val directory = OfflineCountryDirectoryBuilder.build(state, OfflineCountrySort.NAME, locale = Locale.US)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = OfflineMapsUiState(
                        isAvailable = true,
                        isPrepared = true,
                        listPhase = OfflineListPhase.LOADED,
                        includesDetail = false,
                        includesElevation = false,
                        sections = directory.sections
                    ),
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = {},
                    onExtend = {},
                    onTrim = {},
                    onRefresh = {}
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).assertIsOff()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ELEVATION_DATA).assertIsOff()
    }

    @Test
    fun rendersCatalogRefreshFailureAlongsideInstalledAndCachedRowsAndRecoversAfterRetry() {
        val slovenia = seededCountries.first { it.id == "SI" }
        val sloveniaUpdated = slovenia.copy(build = "20261201")
        val austria = seededCountries.first { it.id == "AT" }
        val germany = seededCountries.first { it.id == "DE" }
        val installed = mapOf("SI" to InstalledCountryRecord(slovenia, installedAtEpochMillis = 1_000L))
        var uiState by mutableStateOf(
            buildCatalogState(OfflineListPhase.FAILED, offered = listOf(slovenia, austria), installed = installed)
        )
        val recoveredUiState = buildCatalogState(
            OfflineListPhase.LOADED,
            offered = listOf(sloveniaUpdated, austria, germany),
            installed = installed
        )
        val clickedActions = mutableListOf<String>()

        setOfflineMapsContent(
            uiStateProvider = { uiState },
            onSelectCountry = { clickedActions.add("select:$it") },
            onDelete = { clickedActions.add("delete:$it") },
            onRefresh = {
                clickedActions.add("refresh")
                uiState = recoveredUiState
            }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_LOAD_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t Refresh Countries").assertIsDisplayed()
        composeRule.onNodeWithText(
            "New countries and updates may be missing. Check your connection and try again."
        ).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Try again to refresh countries")

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("SI")).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryDelete("SI")).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-AT")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("AT")).assertIsDisplayed()

        // Scrolled well past the head, the notice and its Retry are still on screen.
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsDisplayed().performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-SI")
        composeRule.onNodeWithText("Update available", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-DE")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("DE")).assertIsDisplayed()

        assertThat(clickedActions).containsExactly("select:SI", "delete:SI", "refresh").inOrder()
    }

    @Test
    fun rendersCatalogRefreshFailureWhileSearchingCachedCountries() {
        val slovenia = seededCountries.first { it.id == "SI" }
        val baseState = buildCatalogState(
            listPhase = OfflineListPhase.FAILED,
            offered = emptyList(),
            installed = mapOf("SI" to InstalledCountryRecord(slovenia, installedAtEpochMillis = 1_000L))
        ).copy(searchQuery = "Atlantis", searchResults = emptyList())
        var retried = false

        setOfflineMapsContent(uiStateProvider = { baseState }, onRefresh = { retried = true })

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EMPTY_SEARCH).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).performClick()
        assertThat(retried).isTrue()
    }

    @Test
    fun keepsRefreshBannerVisibleAndDisablesRetryButtonWhileRetrying() {
        val slovenia = seededCountries.first { it.id == "SI" }
        val retryingState = buildCatalogState(
            listPhase = OfflineListPhase.LOADING,
            offered = emptyList(),
            installed = mapOf("SI" to InstalledCountryRecord(slovenia, installedAtEpochMillis = 1_000L))
        ).copy(isRetryingCatalogRefresh = true)

        setOfflineMapsContent(uiStateProvider = { retryingState })

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN)
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Refreshing countries")
        composeRule.onNodeWithText("Refreshing…").assertIsDisplayed()
    }

    @Test
    fun restoringTheListDoesNotRepeatAnOldSortOrMapSelection() {
        val state = buildCatalogState(OfflineListPhase.LOADED, seededCountries, emptyMap())
            .copy(scrollRevealCountryId = "AT", scrollRevealTick = 1L)
        val restoration = StateRestorationTester(composeRule)
        setOfflineMapsContent(uiStateProvider = { state }, restoration = restoration)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("country-SI")
        val slovenia = composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction("SI"))
        slovenia.assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        slovenia.assertIsDisplayed()
    }

    private fun setOfflineMapsContent(
        uiStateProvider: () -> OfflineMapsUiState,
        onSelectCountry: (String) -> Unit = {},
        onDelete: (String) -> Unit = {},
        onRefresh: () -> Unit = {},
        restoration: StateRestorationTester = StateRestorationTester(composeRule)
    ) {
        restoration.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = uiStateProvider(),
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = onSelectCountry,
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = onDelete,
                    onExtend = {},
                    onTrim = {},
                    onRefresh = onRefresh
                )
            }
        }
    }

    private fun withElevation(country: OfflineCountry, bytes: Long): OfflineCountry = country.copy(
        files = country.files + OfflineCountryFile(
            role = OfflineFileRole.ELEVATION,
            path = "countries/${country.id}-elevation-${country.build}.pmtiles",
            byteCount = bytes,
            sha256 = "0".repeat(64),
            minimumZoom = 12,
            maximumZoom = 12
        )
    )
}

private fun buildCatalogState(
    listPhase: OfflineListPhase,
    offered: List<OfflineCountry>,
    installed: Map<String, InstalledCountryRecord>
): OfflineMapsUiState {
    val repoState = OfflineCountriesState(
        isPrepared = true,
        listPhase = listPhase,
        offered = offered,
        installed = installed
    )
    val directory = OfflineCountryDirectoryBuilder.build(
        state = repoState,
        sort = OfflineCountrySort.NAME,
        locale = Locale.US
    )
    return OfflineMapsUiState(
        isAvailable = true,
        isPrepared = true,
        listPhase = listPhase,
        sort = OfflineCountrySort.NAME,
        availableSorts = listOf(OfflineCountrySort.NAME, OfflineCountrySort.LARGEST),
        unfinished = directory.unfinished,
        downloaded = directory.downloaded,
        sections = directory.sections,
        installed = repoState.installed
    )
}
