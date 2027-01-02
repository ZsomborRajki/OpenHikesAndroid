package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.TrailBreakdown
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeDetailScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysChartActionsStyleRowRenameFlowAndDeleteDialog() {
        var uiState by mutableStateOf(sampleDetailUiState())
        val hike = checkNotNull(uiState.hike)
        var scrubDistance by mutableDoubleStateOf(0.0)
        var zoomed = false
        val shareActions = mutableListOf<HikeShareAction>()
        var openedStyle = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { scrubDistance },
                    onScrubDistance = { scrubDistance = it },
                    onBack = {},
                    onZoomToRoute = { zoomed = true },
                    onShareAction = { shareActions += it },
                    onOpenRouteStyle = { openedStyle = true },
                    onStartRename = { uiState = uiState.copy(isRenaming = true, titleDraft = hike.displayTitle) },
                    onTitleDraftChange = { uiState = uiState.copy(titleDraft = it) },
                    onCommitRename = {
                        uiState = uiState.copy(isRenaming = false, hike = hike.copy(customName = uiState.titleDraft))
                    },
                    onCancelRename = { uiState = uiState.copy(isRenaming = false) },
                    onRequestDelete = { uiState = uiState.copy(showDeleteDialog = true) },
                    onConfirmDelete = {},
                    onCancelDelete = { uiState = uiState.copy(showDeleteDialog = false) },
                    zoneId = ZoneId.of("UTC")
                )
            }
        }

        val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val toggle = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).getUnclippedBoundsInRoot()
        val line = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SUBTITLE).assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertThat(chart.top).isAtLeast(toggle.bottom)
        assertThat(line.top).isAtLeast(chart.bottom)
        // The kind of line it is, then the day and hours of the line's own clock.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SUBTITLE)
            .assertTextContains("Point to point · Jan 1, 1970", substring = true)
        list.performScrollToKey("actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ZOOM_BUTTON).performClick()
        assertThat(zoomed).isTrue()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EXPORT_GPX_BUTTON).performClick()
        assertThat(shareActions).containsExactly(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))

        list.performScrollToKey("on_map")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STYLE_ROW).performScrollTo().performClick()
        assertThat(openedStyle).isTrue()

        list.performScrollToKey("closing_actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RENAME_BUTTON).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_TITLE_FIELD))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_TITLE_FIELD).performTextReplacement("Evening Ridge")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RENAME_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertThat(uiState.hike?.customName).isEqualTo("Evening Ridge")

        list.performScrollToKey("closing_actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_DIALOG).assertIsDisplayed()
    }

    @Test
    fun displaysActiveWalkAcrossDetailsAndHistoryTabsAndOpensWalkSummary() {
        var uiState by mutableStateOf(
            samplePausedWalkUiState().copy(hikeGeneration = 42L, distanceUnit = DistanceUnit.IMPERIAL)
        )
        val progressFlow = MutableStateFlow(sampleWalkProgress())
        var openedWalkId: String? = null
        var toggledWalk = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    walkProgressFlow = progressFlow,
                    activeSecondsProvider = { 900.0 },
                    onWalkAction = { action ->
                        when (action) {
                            uiState.walkToggle -> toggledWalk = true
                            HikeWalkAction.RequestEndWalk -> uiState = uiState.copy(showEndWalkDialog = true)
                            is HikeWalkAction.SelectTab -> uiState = uiState.copy(selectedTab = action.tab)
                            is HikeWalkAction.OpenWalkSummary -> openedWalkId = action.walkId
                            else -> Unit
                        }
                    }
                )
            }
        }

        composeRule.onNodeWithText("Resume Hike").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
        assertThat(toggledWalk).isTrue()
        val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_CONTROLS).assertIsDisplayed()

        list.performScrollToKey("segment_tabs")
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SEGMENT_HISTORY).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_CONTROLS).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("w1")
        composeRule.onNodeWithTag(OpenHikesTestTags.walkRow("w1")).assertIsDisplayed().performClick()
        assertThat(openedWalkId).isEqualTo("w1")

        list.performScrollToKey("active_walk")
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_CONTROLS).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_END_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Hikes shorter than 328 ft", substring = true).assertIsDisplayed()
    }

    @Test
    fun refusedStartDialogExplainsTheHikeHasNotStartedAndOkDismissesIt() {
        var uiState by mutableStateOf(sampleDetailUiState().copy(showStartWalkRefusedDialog = true))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onWalkAction = { action ->
                        if (action == HikeWalkAction.DismissStartRefused) {
                            uiState = uiState.copy(showStartWalkRefusedDialog = false)
                        }
                    }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t start hike").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG).assertDoesNotExist()
    }

    @Test
    fun displaysSurfaceAndDifficultySectionsWithSpokenSummaryAndCoverageFootnotes() {
        val surface = TrailBreakdown.fromMeters(
            mapOf(TrailSurface.GRAVEL to 750.0, TrailSurface.PAVED to 250.0)
        )
        val difficulty = TrailBreakdown.fromMeters(
            mapOf(TrailDifficulty.HIKING to 600.0, TrailDifficulty.UNKNOWN to 400.0)
        )
        val uiState = sampleDetailUiState().copy(
            surfaceBreakdown = surface,
            difficultyBreakdown = difficulty
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        list.performScrollToKey("surface")
        composeRule.onNodeWithTag(OpenHikesTestTags.SURFACE_BAR)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher("surface state description") { node ->
                    val state = node.config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
                    state?.contains("Gravel") == true && state.contains("Paved")
                }
            )
        composeRule.onNodeWithText("Surfaces from OpenStreetMap.").assertIsDisplayed()

        list.performScrollToKey("difficulty")
        composeRule.onNodeWithTag(OpenHikesTestTags.DIFFICULTY_BAR)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher("difficulty state description") { node ->
                    val state = node.config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
                    state?.contains("Hiking") == true && state.contains("Unknown")
                }
            )
        composeRule.onNodeWithText(
            "Difficulty grades from OpenStreetMap (SAC scale), which describes 60% of this route."
        ).assertIsDisplayed()
    }

    @Test
    fun offlineDialogDisplaysQuotedMissingByteCountOverSwitchFallback() {
        val basemap = app.openhikes.core.model.OfflineCountryFile(
            role = app.openhikes.core.model.OfflineFileRole.BASEMAP,
            path = "countries/AT-20261126.pmtiles",
            byteCount = 10_000_000L,
            sha256 = "0".repeat(64),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val elevation = app.openhikes.core.model.OfflineCountryFile(
            role = app.openhikes.core.model.OfflineFileRole.ELEVATION,
            path = "countries/AT-elevation-20261126.pmtiles",
            byteCount = 5_000_000L,
            sha256 = "1".repeat(64),
            minimumZoom = 12,
            maximumZoom = 12
        )
        val austria = app.openhikes.core.model.OfflineCountry(
            id = "AT",
            build = "20261126",
            schema = 4,
            bounds = app.openhikes.core.model.OfflineBounds(9.0, 46.0, 17.0, 49.0),
            files = listOf(basemap, elevation)
        )
        val uiState = sampleDetailUiState().copy(
            offlineCoverage = HikeOfflineCoverageState(
                crossed = listOf(austria),
                missing = listOf(austria),
                missingByteCounts = mapOf("AT" to 15_000_000L),
                includesDetail = false,
                includesElevation = false,
                showDialog = true
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        val expectedSize = "15.0 MB"
        composeRule.onNodeWithText("Download ${austria.fullName()} · $expectedSize").assertIsDisplayed()
    }

    @Test
    fun offlineDialogExplainsPausedDownloadAndOffersCancelWithoutTryAgain() {
        val basemap = app.openhikes.core.model.OfflineCountryFile(
            role = app.openhikes.core.model.OfflineFileRole.BASEMAP,
            path = "countries/AT-20261126.pmtiles",
            byteCount = 10_000_000L,
            sha256 = "0".repeat(64),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val austria = app.openhikes.core.model.OfflineCountry(
            id = "AT",
            build = "20261126",
            schema = 4,
            bounds = app.openhikes.core.model.OfflineBounds(9.0, 46.0, 17.0, 49.0),
            files = listOf(basemap)
        )
        val uiState = sampleDetailUiState().copy(
            offlineCoverage = HikeOfflineCoverageState(
                crossed = listOf(austria),
                activeDownload = app.openhikes.core.model.OfflineCountryDownload(
                    country = austria,
                    roles = listOf(app.openhikes.core.model.OfflineFileRole.BASEMAP),
                    phase = app.openhikes.core.model.OfflineDownloadPhase.PAUSED_CONSERVING,
                    writtenBytes = 4_000_000L
                ),
                showDialog = true
            )
        )
        val actions = mutableListOf<HikeOfflineAction>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onOfflineAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithText(
            "40% · The download is paused until Battery Saver is off and the device is cool, " +
                "then it continues on its own."
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Try Again").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel Download").assertIsDisplayed().performClick()
        assertThat(actions).contains(HikeOfflineAction.Cancel("AT"))
    }

    @Test
    fun offersTheArchiveOnlyForAHikeWithPhotographsNotJustPlaceMarkers() {
        val marker = HikePhoto(id = "marker", hikeId = HikeId("hike"), capturedAtEpochMillis = 0L, isPlaceOnly = true)
        var uiState by mutableStateOf(sampleDetailUiState().copy(orderedPhotos = listOf(marker)))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        list.performScrollToKey("actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON).performClick()

        uiState = uiState.copy(orderedPhotos = listOf(marker, marker.copy(id = "photo", isPlaceOnly = false)))
        list.performScrollToKey("actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON).assertIsDisplayed()
    }

    @Test
    fun offersToFetchTheCommunityPhotosASaveMissedAndHoldsTheButtonWhileRetrying() {
        var uiState by mutableStateOf(sampleDetailUiState().copy(missingCommunityPhotoCount = 2))
        val actions = mutableListOf<HikePhotoAction>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onPhotoAction = { action -> actions += action }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
        composeRule.onNodeWithText("2 photos couldn’t be saved to this hike.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RETRY_COMMUNITY_PHOTOS_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertThat(actions).containsExactly(HikePhotoAction.RetryMissingCommunityPhotos)

        uiState = uiState.copy(isRetryingCommunityPhotos = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RETRY_COMMUNITY_PHOTOS_BUTTON).assertIsNotEnabled()

        uiState = uiState.copy(
            isRetryingCommunityPhotos = false,
            actionError = HikeDetailError.COMMUNITY_PHOTOS_RETRY_FAILED
        )
        composeRule.onNodeWithText("Some photos couldn’t be added. Try adding them again.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RETRY_COMMUNITY_PHOTOS_BUTTON).assertIsEnabled()

        uiState = uiState.copy(missingCommunityPhotoCount = 0, actionError = null)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RETRY_COMMUNITY_PHOTOS_BUTTON).assertDoesNotExist()
    }

    private fun samplePausedWalkUiState(): HikeDetailUiState {
        val walk = HikeWalk(
            id = "w1",
            hikeId = HikeId("h1"),
            startedAtEpochMillis = 1_767_225_600_000L,
            endedAtEpochMillis = 1_767_227_400_000L,
            distanceMeters = 425.0,
            durationSeconds = 1_800.0,
            coveredIntervals = listOf(0.0, 425.0),
            furthestDistanceMeters = 425.0,
            routeDistanceMeters = 850.0,
            endReason = TrailWalkEndReason.ENDED
        )
        return sampleDetailUiState().copy(
            walks = listOf(walk),
            walkSession = TrailWalkSessionState(
                walkedHikeId = HikeId("h1"),
                walkedHikeTitle = "Thumsee Loop",
                phase = TrailWalkPhase.PAUSED
            )
        )
    }

    @Test
    fun saysWhileCommonsIsAskedAndCreditsLicensedPhotosOnceTheyLand() {
        val searching = sampleDetailUiState().copy(isSearchingCommonsPhotos = true)
        var uiState by mutableStateOf(searching)

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        list.performScrollToKey("photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_COMMONS_SEARCHING).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Looking for photos along the trail…").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_COMMONS_ATTRIBUTION).assertDoesNotExist()

        val landed = HikePhoto(
            id = "commons",
            hikeId = HikeId("h1"),
            capturedAtEpochMillis = 0L,
            importedAuthorName = "Clara Berg",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Gorge.jpg"
            )
        )
        uiState = searching.copy(isSearchingCommonsPhotos = false, orderedPhotos = listOf(landed))

        list.performScrollToKey("photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_COMMONS_SEARCHING).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_COMMONS_ATTRIBUTION).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun displaysAndDismissesActionableErrorWhenArchiveIsTooLarge() {
        var uiState by mutableStateOf(sampleDetailUiState().copy(actionError = HikeDetailError.ARCHIVE_TOO_LARGE))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onDismissMessages = { uiState = uiState.copy(actionError = null) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Export the GPX file or share photos separately instead.", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertDoesNotExist()
    }

    @Test
    fun followSwitchShowsTheValueBeingSavedSoASecondTapAsksForTheOpposite() {
        val requested = mutableListOf<HikeWalkAction>()
        val uiState = sampleDetailUiState().copy(
            hikeGeneration = 42L,
            shownControlValues = mapOf(HikeControl.FOLLOW_TRAIL to false)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onWalkAction = { requested += it }
                )
            }
        }

        // Stored on, being turned off: the switch already shows off.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("follow_trail")
        composeRule.onNodeWithTag(OpenHikesTestTags.FOLLOW_TRAIL_SWITCH).assertIsOff().performClick()
        assertThat(requested).containsExactly(HikeWalkAction.SetAutoFollow(true, 42L))
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun writesTheTrackPointsInTheLanguagesNumberFormat() {
        val sample = sampleDetailUiState()
        val uiState = sample.copy(statistics = sample.statistics?.copy(pointCount = 14_400))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("statistics")
        composeRule.onNodeWithText("14.400", useUnmergedTree = true).assertExists()
    }

    private fun sampleWalkProgress(): TrailWalkProgressState = TrailWalkProgressState(
        hikeId = HikeId("h1"),
        coveredFraction = 0.5,
        metersLeft = 425.0,
        secondsLeft = 600.0
    )

    private fun sampleDetailUiState(): HikeDetailUiState {
        val route = listOf(
            RouteCoordinate(47.718, 12.830, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.722, 12.835, elevationMeters = 580.0, timestampEpochMillis = 600_000L)
        )
        val hike = Hike(
            id = HikeId("h1"),
            title = "Thumsee Loop",
            distanceMeters = 850.0,
            durationSeconds = 600.0,
            dateEpochMillis = 1_767_225_600_000L,
            trackDescription = "Lakeside path",
            route = route
        )
        return HikeDetailUiState(
            hikeId = hike.id,
            hike = hike,
            profile = RouteProfile.from(route),
            shape = RouteShape.of(route),
            statistics = HikeRouteStatistics.from(hike.distanceMeters, route),
            isLoaded = true
        )
    }
}
