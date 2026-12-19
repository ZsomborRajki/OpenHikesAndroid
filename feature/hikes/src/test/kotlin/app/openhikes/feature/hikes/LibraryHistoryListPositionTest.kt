package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LibraryHistoryRowFigures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.YearMonth
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The History keeps the row the hiker left it on through a restore of the screen's state: after
 * the system ends the app in the background, when the read answers only after the list has drawn
 * its loading placeholder, as the library's sweep does, and when the History changed while the list
 * was away.
 */
@RunWith(RobolectricTestRunner::class)
class LibraryHistoryListPositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val restoration = StateRestorationTester(composeRule)
    private val list get() = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST)

    /** What the restored screen is given: the read as it answers, after a first frame without it. */
    private var restoredContent by mutableStateOf<LibraryHistoryContent>(LibraryHistoryContent.Loading)
    private var isRestored = false

    @Test
    fun theSystemEndingTheAppComesBackOnTheSameRowThoughItsRowsArriveAfterTheLoadingPlaceholder() {
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 3, row = 2))

        restoreScreen()
        // The read is a sweep of the whole library, so the restored list draws this first.
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()
        restoredContent = LibraryHistoryContent.Read(history())

        assertListIsOn(left)
    }

    @Test
    fun aRestoreThatFindsItsRowsAlreadyReadComesBackOnTheSameRow() {
        // A rotation, a window turning the sheet into the side panel, or Back from a walk's summary:
        // the History's view model outlives the screen, so the rows are there from the first frame.
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 2, row = 1))
        restoredContent = LibraryHistoryContent.Read(history())

        restoreScreen()

        assertListIsOn(left)
    }

    @Test
    fun anOutingAddedAboveWhileTheAppWasGoneLeavesTheListOnTheRowItWasLeftOn() {
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 3, row = 2))

        restoreScreen()
        // Saved with the app closed, as a hike the watch handed over is: a month of its own above.
        restoredContent = LibraryHistoryContent.Read(listOf(month(index = -1, rowCount = 1)) + history())

        assertListIsOn(left)
    }

    @Test
    fun aRowGoneWhileTheListWasAwayLeavesTheListOnTheRowThatTookItsPlace() {
        val leftOn = rowKey(month = 3, row = 2)
        showHistory(LibraryHistoryContent.Read(history()))
        leaveListOn(leftOn)

        // Its hike deleted from the hike's own screen, which the row opened.
        restoreScreen()
        restoredContent = LibraryHistoryContent.Read(history().withoutRow(leftOn))

        val next = rowKey(month = 3, row = 3)
        assertWithMessage("the row at the top of the restored list").that(topRowKey()).isEqualTo(next)
        assertWithMessage("how far %s's row is scrolled past the list's top", next)
            .that(rowOffsetInList(next))
            .isWithin(1f)
            .of(0f)
    }

    @Test
    fun aHistoryThatShrankPastWhereItWasLeftComesBackAtItsEnd() {
        showHistory(LibraryHistoryContent.Read(history()))
        leaveListOn(rowKey(month = 6, row = 1))

        restoreScreen()
        val shorter = history().take(3)
        restoredContent = LibraryHistoryContent.Read(shorter)

        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertWithMessage("how far the restored list is scrolled, out of %s", range.maxValue())
            .that(range.value())
            .isAtLeast(range.maxValue())
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(shorter.last().rows.last().key))
            .assertIsDisplayed()
    }

    @Test
    fun aSecondRestoreBeforeTheRowsArriveStillComesBackOnTheSameRow() {
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 4, row = 0))

        // The system ends the app again while the restored History is still being read.
        restoreScreen()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()
        restoreScreen()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()
        restoredContent = LibraryHistoryContent.Read(history())

        assertListIsOn(left)
    }

    private fun showHistory(content: LibraryHistoryContent) {
        restoration.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryHistoryList(
                    content = if (isRestored) restoredContent else content,
                    distanceUnit = DistanceUnit.METRIC,
                    pinned = null,
                    onOpenHike = {},
                    onOpenWalk = { _, _ -> },
                    onRetry = {}
                )
            }
        }
    }

    /** Scrolls [key]'s row to the top of the list and a little past it, as a hiker's thumb leaves it. */
    private fun leaveListOn(key: String): LeftOn {
        list.performScrollToKey(key)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, PART_OF_A_ROW_PX) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(key)).assertIsDisplayed()
        val offset = rowOffsetInList(key)
        assertThat(offset).isWithin(1f).of(-PART_OF_A_ROW_PX)
        return LeftOn(key, offset)
    }

    /** Saves the screen's state, ends the screen and builds it again from what was saved. */
    private fun restoreScreen() {
        isRestored = true
        restoration.emulateSavedInstanceStateRestore()
    }

    private fun assertListIsOn(left: LeftOn) {
        assertWithMessage("the row at the top of the restored list").that(topRowKey()).isEqualTo(left.key)
        assertWithMessage("how far %s's row is scrolled past the list's top", left.key)
            .that(rowOffsetInList(left.key))
            .isWithin(1f)
            .of(left.offsetInList)
    }

    /** The row at the top of the list, the one partly scrolled away included. */
    private fun topRowKey(): String? {
        val tagOf = { node: SemanticsNode -> node.config.getOrNull(SemanticsProperties.TestTag).orEmpty() }
        val rowTag = OpenHikesTestTags.libraryHistoryRow("")
        val walkRow = SemanticsMatcher("a History walk's row") { node -> tagOf(node).startsWith("${rowTag}walk:") }
        return composeRule.onAllNodes(walkRow)
            .fetchSemanticsNodes()
            .filter { node -> node.boundsInRoot.height > 0f }
            .minByOrNull { node -> node.positionInRoot.y }
            ?.let { node -> tagOf(node).removePrefix(rowTag) }
    }

    private fun rowOffsetInList(key: String): Float {
        val listTop = list.fetchSemanticsNode().positionInRoot.y
        val rowTop = composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(key))
            .fetchSemanticsNode().positionInRoot.y
        return rowTop - listTop
    }

    private data class LeftOn(val key: String, val offsetInList: Float)

    private val trail =
        HikeSummary(id = HikeId("ridge"), title = "Ridge", distanceMeters = 12_000.0, dateEpochMillis = 0L)

    /** Eight months of four walks each, newest first: far longer than the list shows. */
    private fun history(): List<LibraryHistoryMonthSection> = (0 until MONTH_COUNT).map { index ->
        month(index = index, rowCount = ROWS_PER_MONTH)
    }

    /** The month [index] months before December 2026, with [rowCount] walks along the trail. */
    private fun month(index: Int, rowCount: Int): LibraryHistoryMonthSection {
        val yearMonth = YearMonth.of(2026, 12).minusMonths(index.toLong())
        return LibraryHistoryMonthSection(
            key = "month:$yearMonth",
            yearMonth = yearMonth,
            rows = (0 until rowCount).map { row ->
                LibraryHistoryRowState(
                    key = rowKey(index, row),
                    hike = trail,
                    walkId = "w-$index-$row",
                    figures = LibraryHistoryRowFigures(
                        day = yearMonth.atDay(DAYS_IN_SHORTEST_MONTH - row),
                        distanceMeters = 5_000.0 + row * 1_000.0,
                        seconds = 7_200.0,
                        coveredPercent = 50
                    )
                )
            }
        )
    }

    private fun List<LibraryHistoryMonthSection>.withoutRow(key: String) =
        map { month -> month.copy(rows = month.rows.filterNot { it.key == key }) }

    private fun rowKey(month: Int, row: Int): String = "walk:w-$month-$row"

    private companion object {
        const val MONTH_COUNT = 8
        const val ROWS_PER_MONTH = 4
        const val DAYS_IN_SHORTEST_MONTH = 28
        const val PART_OF_A_ROW_PX = 30f
    }
}
