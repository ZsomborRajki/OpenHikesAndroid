package app.openhikes.feature.hikes

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the screens of the saved hikes say on a launch that could not open them, and what they do not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryUnavailableScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hikeDetailsDoNotCallTheHikeGone() {
        show {
            HikeDetailScreen(
                uiState = HikeDetailUiState(hikeId = HikeId("h1"), isLoaded = true, isLibraryUnavailable = true),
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

        assertSaysUnavailable()
        composeRule.onNodeWithText("This hike is no longer in your library.").assertDoesNotExist()
    }

    @Test
    fun myHikesDoNotWelcomeANewHikerNorCountNone() {
        show { MyHikes(HikeLibraryUiState(isLibraryUnavailable = true)) }

        assertSaysUnavailable()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithText("0 saved hikes").assertDoesNotExist()
    }

    @Test
    fun myHikesSayNothingUntilTheLibraryIsRead() {
        show { MyHikes(HikeLibraryUiState(isLoaded = false)) }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()
        composeRule.onNodeWithText("0 saved hikes").assertDoesNotExist()
    }

    @Test
    fun theHistoryDoesNotSayThatNothingWasHiked() {
        show {
            MyHikes(
                uiState = HikeLibraryUiState(isLibraryUnavailable = true),
                history = LibraryHistoryUiState(isShown = true, content = LibraryHistoryContent.Unavailable)
            )
        }

        assertSaysUnavailable()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_EMPTY).assertDoesNotExist()
    }

    @Test
    fun totalsDoNotAddUpToNothing() {
        show {
            LibraryTotalsScreen(
                uiState = LibraryTotalsUiState(loadState = LibraryTotalsLoadState.Unavailable),
                onBack = {},
                onRetry = {},
                onOpenHike = {}
            )
        }

        assertSaysUnavailable()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN).assertDoesNotExist()
    }

    @Test
    fun aSharedHikeIsShownButNotOfferedToALibraryThatCannotTakeIt() {
        show {
            SharedHikeScreen(
                uiState = SharedHikeUiState(
                    phase = SharedHikePhase.Loaded(
                        SharedHikeSummary(
                            title = "Thumsee Loop",
                            day = LocalDate.of(2026, 6, 12),
                            distanceMeters = 5_257.0,
                            ascentMeters = 202.0,
                            sharedBy = null,
                            notes = null
                        )
                    ),
                    isLibraryUnavailable = true
                ),
                onClose = {},
                onTryAgain = {},
                onAddOrOpen = {}
            )
        }

        assertSaysUnavailable()
        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).assertIsNotEnabled()
        composeRule.onNodeWithText("Nothing is saved", substring = true).assertDoesNotExist()
    }

    private fun assertSaysUnavailable() {
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
        composeRule
            .onNodeWithText("OpenHikes couldn’t open its saved hikes. Your saved hikes were left untouched.")
            .assertIsDisplayed()
    }

    private fun show(content: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesTheme(dynamicColor = false) { content() } }
    }

    @Composable
    private fun MyHikes(uiState: HikeLibraryUiState, history: LibraryHistoryUiState = LibraryHistoryUiState()) {
        HikeLibraryScreen(
            uiState = uiState,
            searchQuery = "",
            onSearchQueryChange = {},
            onClearSearch = {},
            onSearchFocusChanged = {},
            onOpenSettings = {},
            onOpenHike = {},
            onRequestDelete = {},
            onConfirmDelete = {},
            onCancelDelete = {},
            history = history
        )
    }
}
