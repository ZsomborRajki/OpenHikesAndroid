package app.openhikes.feature.hikes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.assertLibraryNoticeScrollsToItsEnd
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the screens of the saved hikes say on a launch that could not open them, and what they do not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryUnavailableScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hikeDetailsDoNotCallTheHikeGone() {
        show { HikeDetails() }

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
        show { Totals() }

        assertSaysUnavailable()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN).assertDoesNotExist()
    }

    @Test
    fun aSharedHikeIsShownButNotOfferedToALibraryThatCannotTakeIt() {
        show { SharedHike(library = LibraryStorageState.TEMPORARY) }

        assertSaysUnavailable()
        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).assertIsNotEnabled()
        composeRule.onNodeWithText("Nothing is saved", substring = true).assertDoesNotExist()
    }

    /** Neither that it can be added, nor that it cannot, nor that it is not saved yet. */
    @Test
    fun aSharedHikeIsShownAloneUntilTheLibraryWasTried() {
        var library by mutableStateOf<LibraryStorageState?>(null)
        show { SharedHike(library = library) }

        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).assertDoesNotExist()
        composeRule.onNodeWithText("Nothing is saved", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()

        library = LibraryStorageState.DURABLE
        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).assertIsEnabled()
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [36], qualifiers = LOW_WINDOW, fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun hikeDetailsSayItToTheEndInALowWindow() {
        show { HikeDetails() }

        composeRule.assertLibraryNoticeScrollsToItsEnd()
    }

    @Test
    @Config(sdk = [36], qualifiers = UNDER_DOCKED_SEARCH, fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun myHikesSayItToTheEndInALowWindow() {
        show { MyHikes(HikeLibraryUiState(isLibraryUnavailable = true), showSearchHeader = false) }

        composeRule.assertLibraryNoticeScrollsToItsEnd()
    }

    @Test
    @Config(sdk = [36], qualifiers = UNDER_DOCKED_SEARCH, fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun theHistorySaysItToTheEndInALowWindow() {
        show {
            MyHikes(
                uiState = HikeLibraryUiState(isLibraryUnavailable = true),
                history = LibraryHistoryUiState(isShown = true, content = LibraryHistoryContent.Unavailable),
                showSearchHeader = false
            )
        }

        composeRule.assertLibraryNoticeScrollsToItsEnd()
    }

    @Test
    @Config(sdk = [36], qualifiers = LOW_WINDOW, fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun totalsSayItToTheEndInALowWindow() {
        show { Totals() }

        composeRule.assertLibraryNoticeScrollsToItsEnd()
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
    private fun HikeDetails() {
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

    @Composable
    private fun Totals() {
        LibraryTotalsScreen(
            uiState = LibraryTotalsUiState(loadState = LibraryTotalsLoadState.Unavailable),
            onBack = {},
            onRetry = {},
            onOpenHike = {}
        )
    }

    @Composable
    private fun SharedHike(library: LibraryStorageState?) {
        val summary = SharedHikeSummary(
            title = "Thumsee Loop",
            day = LocalDate.of(2026, 6, 12),
            distanceMeters = 5_257.0,
            ascentMeters = 202.0,
            sharedBy = null,
            notes = null
        )
        SharedHikeScreen(
            uiState = SharedHikeUiState(phase = SharedHikePhase.Loaded(summary), library = library),
            onClose = {},
            onTryAgain = {},
            onAddOrOpen = {}
        )
    }

    @Composable
    private fun MyHikes(
        uiState: HikeLibraryUiState,
        history: LibraryHistoryUiState = LibraryHistoryUiState(),
        showSearchHeader: Boolean = true
    ) {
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
            showSearchHeader = showSearchHeader,
            history = history
        )
    }

    private companion object {
        const val LOW_WINDOW = "w360dp-h240dp"

        /** What the docked search and chips leave My Hikes of a landscape phone's side panel. */
        const val UNDER_DOCKED_SEARCH = "w353dp-h188dp"
    }
}
