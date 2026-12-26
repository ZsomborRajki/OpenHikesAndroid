package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The whole screen is one state, so what stays still when a small part of it changes is decided by
 * whether the callbacks its sections are handed stay equal. Tall, so every section named here is
 * on screen and could run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h2000dp")
class HikeDetailRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var uiState by mutableStateOf(walkedHikeState())
    private val walkActions = mutableListOf<HikeWalkAction>()

    @Test
    fun aCountryDownloadingRedrawsItsButtonAndNotTheHeaderOrTheWalk() {
        showScreen()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.FOLLOW_TRAIL_SWITCH).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RENAME_BUTTON).assertIsDisplayed()

        val runs = runsDuring {
            uiState = uiState.copy(offlineCoverage = downloading(writtenBytes = 40_000_000L))
        }

        assertThat(runs).contains("HikeOfflineCountryActionButton")
        assertThat(runs).containsNoneIn(UNCHANGED_SECTIONS)
    }

    @Test
    fun typingANewNameRedrawsTheEditorAndNotTheHeaderOrTheWalk() {
        uiState = uiState.copy(isRenaming = true, titleDraft = "Thumsee")
        showScreen()

        val runs = runsDuring {
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_TITLE_FIELD).performTextReplacement("Thumsee L")
        }

        assertThat(runs).contains("RenameTitleEditor")
        assertThat(runs).containsNoneIn(UNCHANGED_SECTIONS)
    }

    @Test
    fun sharePictureOpensAWalkThatArrivedWhileTheMenuWasOpen() {
        uiState = uiState.copy(walks = listOf(walk("morning", startedAt = 1_000L)))
        showScreen()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON).assertIsDisplayed()

        uiState = uiState.copy(walks = uiState.walks + walk("evening", startedAt = 2_000L))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON).performClick()

        assertThat(walkActions).containsExactly(HikeWalkAction.OpenWalkShare("evening"))
    }

    private fun showScreen() {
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
                    onTitleDraftChange = { uiState = uiState.copy(titleDraft = it) },
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onWalkAction = { walkActions += it }
                )
            }
        }
        composeRule.waitForIdle()
    }

    /** The functions that ran while [change] took effect, by name alone. */
    private fun runsDuring(change: () -> Unit): List<String> {
        val watch = ComposableRunWatch.open("app.openhikes.")
        watch.use {
            change()
            composeRule.waitForIdle()
        }
        return watch.runs.map { it.substringBefore(" (").substringAfterLast('.') }.distinct()
    }

    private companion object {
        /** The header with its chips, and the sections that only take a callback or the walk. */
        val UNCHANGED_SECTIONS = listOf(
            "SheetHeader",
            "SheetActionChip",
            "JunctionWarningsNotice",
            "HikeDetailSegmentRow",
            "HikeActiveWalkCard",
            "HikeFollowTrailCard",
            "HikeShareMenuButton",
            "HikeClosingActionsCard"
        )

        fun walkedHikeState(): HikeDetailUiState {
            val hike = Hike(
                id = HikeId("h1"),
                title = "Thumsee Loop",
                distanceMeters = 850.0,
                durationSeconds = 600.0,
                dateEpochMillis = 1_767_225_600_000L
            )
            return HikeDetailUiState(
                hikeId = hike.id,
                hike = hike,
                isLoaded = true,
                offlineCoverage = downloading(writtenBytes = 10_000_000L),
                walkSession = TrailWalkSessionState(
                    walkedHikeId = hike.id,
                    walkedHikeTitle = hike.title,
                    phase = TrailWalkPhase.PAUSED,
                    isJunctionWarningsOffered = true,
                    isJunctionWarningsEnabled = true
                )
            )
        }

        fun walk(id: String, startedAt: Long) = HikeWalk(
            id = id,
            hikeId = HikeId("h1"),
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = startedAt + 600L,
            distanceMeters = 850.0,
            durationSeconds = 600.0
        )

        fun downloading(writtenBytes: Long): HikeOfflineCoverageState {
            val austria = OfflineCountry(
                id = "AT",
                build = "20261126",
                schema = 4,
                bounds = OfflineBounds(9.0, 46.0, 17.0, 49.0),
                files = listOf(
                    OfflineCountryFile(
                        role = OfflineFileRole.BASEMAP,
                        path = "countries/AT-20261126.pmtiles",
                        byteCount = 100_000_000L,
                        sha256 = "abc",
                        minimumZoom = 0,
                        maximumZoom = 12
                    )
                )
            )
            return HikeOfflineCoverageState(
                crossed = listOf(austria),
                activeDownload = OfflineCountryDownload(
                    country = austria,
                    roles = listOf(OfflineFileRole.BASEMAP),
                    phase = OfflineDownloadPhase.DOWNLOADING,
                    writtenBytes = writtenBytes
                )
            )
        }
    }
}
