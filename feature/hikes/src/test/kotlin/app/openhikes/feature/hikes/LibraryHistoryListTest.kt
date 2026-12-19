package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LibraryHistoryRowFigures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryHistoryListTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val ridge =
        HikeSummary(id = HikeId("ridge"), title = "Ridge", distanceMeters = 12_000.0, dateEpochMillis = 0L)
    private val crest =
        HikeSummary(id = HikeId("crest"), title = "Crest", distanceMeters = 8_200.0, dateEpochMillis = 0L)
    private val months = listOf(
        LibraryHistoryMonthSection(
            key = "month:2026-12",
            yearMonth = YearMonth.of(2026, 12),
            rows = listOf(
                LibraryHistoryRowState(
                    key = "walk:w-1",
                    hike = ridge,
                    walkId = "w-1",
                    figures = LibraryHistoryRowFigures(LocalDate.of(2026, 12, 12), 5_520.0, 7_800.0, 46)
                ),
                LibraryHistoryRowState(
                    key = "hike:crest",
                    hike = crest,
                    walkId = null,
                    figures = LibraryHistoryRowFigures(LocalDate.of(2026, 12, 3), 8_200.0, 9_000.0, null)
                )
            )
        ),
        LibraryHistoryMonthSection(
            key = "month:2026-11",
            yearMonth = YearMonth.of(2026, 11),
            rows = listOf(
                LibraryHistoryRowState(
                    key = "walk:w-0",
                    hike = ridge,
                    walkId = "w-0",
                    figures = LibraryHistoryRowFigures(LocalDate.of(2026, 11, 28), 12_000.0, 14_400.0, 100)
                )
            )
        )
    )

    @Test
    fun aWalksRowOpensItsSummaryAndAHikesOwnRowOpensTheHike() {
        val openedWalks = mutableListOf<Pair<HikeId, String>>()
        val openedHikes = mutableListOf<HikeId>()
        setList(
            LibraryHistoryContent.Read(months),
            onOpenHike = { openedHikes.add(it) },
            onOpenWalk = { hikeId, walkId -> openedWalks.add(hikeId to walkId) }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryMonth("month:2026-12"))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("December 2026").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow("walk:w-1")).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow("hike:crest")).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow("walk:w-0")).performClick()

        assertThat(openedWalks).containsExactly(ridge.id to "w-1", ridge.id to "w-0").inOrder()
        assertThat(openedHikes).containsExactly(crest.id)
    }

    @Test
    fun aRowReadsAsItsTrailAndTheOutingInWordsAndOffersNoDelete() {
        setList(LibraryHistoryContent.Read(months))

        val row = composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow("walk:w-1")).fetchSemanticsNode()
        val spoken = row.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertThat(spoken).containsExactly(
            "Ridge",
            "Saturday, December 12, 2026, 5.5 kilometers, 2 hours 10 minutes, 46% hiked"
        ).inOrder()
        // The drawn shorthand gives way to the words, the ring's number is not read twice, and a
        // walk's row deletes nothing.
        composeRule.onNodeWithText("Sat, Dec 12 · 5.5 km · 2h 10m", useUnmergedTree = true).assertDoesNotExist()
        assertThat(row.config.getOrNull(SemanticsActions.CustomActions)).isNull()
        assertThat(row.config.getOrNull(SemanticsActions.OnLongClick)).isNull()
    }

    @Test
    fun aFailedReadOffersTryAgainAndAnEmptyLibrarySaysWhatCounts() {
        var content by mutableStateOf<LibraryHistoryContent>(LibraryHistoryContent.Failed)
        var retried = false
        setList(contentProvider = { content }, onRetry = { retried = true })

        composeRule.onNodeWithText("Couldn’t Load Your History").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_RETRY).performClick()
        assertThat(retried).isTrue()

        content = LibraryHistoryContent.Loading
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()

        content = LibraryHistoryContent.Read(emptyList())
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_EMPTY).assertIsDisplayed()
        composeRule.onNodeWithText("No hikes yet", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theHikeUnderWayIsPinnedAboveTheMonths() {
        val recording = HikeSummary(
            id = HikeId("live"),
            title = "Live Recording",
            distanceMeters = 1_000.0,
            dateEpochMillis = 0L,
            isRecording = true
        )
        val opened = mutableListOf<HikeId>()
        setList(
            LibraryHistoryContent.Read(months),
            pinned = LibraryHistoryPinnedHike(hike = recording, isRecording = true, walkPhase = null),
            onOpenHike = { opened.add(it) }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(recording.id.value)).assertIsDisplayed().performClick()
        assertThat(opened).containsExactly(recording.id)
    }

    private fun setList(
        content: LibraryHistoryContent,
        pinned: LibraryHistoryPinnedHike? = null,
        onOpenHike: (HikeId) -> Unit = {},
        onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
        onRetry: () -> Unit = {}
    ) = setList({ content }, pinned, onOpenHike, onOpenWalk, onRetry)

    private fun setList(
        contentProvider: () -> LibraryHistoryContent,
        pinned: LibraryHistoryPinnedHike? = null,
        onOpenHike: (HikeId) -> Unit = {},
        onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
        onRetry: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryHistoryList(
                    content = contentProvider(),
                    distanceUnit = DistanceUnit.METRIC,
                    pinned = pinned,
                    onOpenHike = onOpenHike,
                    onOpenWalk = onOpenWalk,
                    onRetry = onRetry
                )
            }
        }
    }
}
