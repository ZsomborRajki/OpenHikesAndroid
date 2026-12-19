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
 * was away. A History left at its very top stays there, showing a hike that came under way above
 * it, whether it came while the list was away or while it was showing.
 */
@RunWith(RobolectricTestRunner::class)
class LibraryHistoryListPositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val restoration = StateRestorationTester(composeRule)
    private val list get() = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST)

    /** What the restored screen is given: the read as it answers, after a first frame without it. */
    private var restoredContent by mutableStateOf<LibraryHistoryContent>(LibraryHistoryContent.Loading)

    /** The hike under way pinned above the months, before the restore and after it. */
    private var pinned by mutableStateOf<LibraryHistoryPinnedHike?>(null)
    private var restoredPinned by mutableStateOf<LibraryHistoryPinnedHike?>(null)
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

    @Test
    fun theRowsAreFirstDrawnOnTheRowTheHistoryWasLeftOn() {
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 3, row = 2))
        restoreScreen()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()

        // Frame by frame after the read answers, up to the first frame its rows are drawn in.
        composeRule.mainClock.autoAdvance = false
        restoredContent = LibraryHistoryContent.Read(history())
        var firstTopRow: String? = null
        var frames = 0
        while (firstTopRow == null && frames < MAX_FRAMES_FOR_THE_READ) {
            composeRule.mainClock.advanceTimeByFrame()
            frames++
            firstTopRow = topRowKey()
        }

        assertWithMessage("the row at the top of the first frame with rows").that(firstTopRow).isEqualTo(left.key)
        composeRule.mainClock.autoAdvance = true
        assertListIsOn(left)
    }

    @Test
    fun aHistoryLeftAtItsTopComesBackShowingTheHikeThatCameUnderWayWhileItWasAway() {
        // A recording started from a screen opened over the History, or a walk along a hike opened
        // from it, and then Back: the hike under way is pinned above the row the list was left on.
        showHistory(LibraryHistoryContent.Read(history()))
        restoredContent = LibraryHistoryContent.Read(history())
        restoredPinned = underWay

        restoreScreen()

        assertPinnedAtTheTop()
    }

    @Test
    fun aScrolledHistoryWithAHikeUnderWayComesBackOnTheSameRow() {
        pinned = underWay
        restoredPinned = underWay
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 3, row = 2))

        restoreScreen()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()
        restoredContent = LibraryHistoryContent.Read(history())

        assertListIsOn(left)
    }

    @Test
    fun aHistoryLeftOnTheHikeUnderWayComesBackShowingItThoughItArrivesAfterTheRows() {
        pinned = underWay
        showHistory(LibraryHistoryContent.Read(history()))
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, PART_OF_A_ROW_PX) }
        composeRule.waitForIdle()

        // After the system ends the app, the hikes and the History are read apart: here the rows first.
        restoreScreen()
        restoredContent = LibraryHistoryContent.Read(history())
        composeRule.waitForIdle()
        restoredPinned = underWay

        assertPinnedAtTheTop()
    }

    @Test
    fun aHikeComingUnderWayWhileTheHistoryShowsItsTopIsShownAboveTheMonths() {
        showHistory(LibraryHistoryContent.Read(history()))
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(rowKey(month = 0, row = 0))).assertIsDisplayed()

        pinned = underWay

        assertPinnedAtTheTop()
    }

    @Test
    fun aHikeComingUnderWayLeavesAScrolledHistoryOnItsRow() {
        showHistory(LibraryHistoryContent.Read(history()))
        val left = leaveListOn(rowKey(month = 3, row = 2))

        pinned = underWay

        assertListIsOn(left)
    }

    @Test
    fun aHikeComingUnderWayLeavesAHistoryScrolledAFewPixelsWhereItIs() {
        // Its first month still on top, but no longer at the list's very top.
        showHistory(LibraryHistoryContent.Read(history()))
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, A_FEW_PX) }
        composeRule.waitForIdle()
        val first = rowKey(month = 0, row = 0)
        val before = rowOffsetInList(first)

        pinned = underWay
        composeRule.waitForIdle()

        assertWithMessage("where %s's row stands once a hike came under way", first)
            .that(rowOffsetInList(first))
            .isWithin(1f)
            .of(before)
    }

    private fun showHistory(content: LibraryHistoryContent) {
        restoration.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryHistoryList(
                    content = if (isRestored) restoredContent else content,
                    distanceUnit = DistanceUnit.METRIC,
                    pinned = if (isRestored) restoredPinned else pinned,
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

    private fun assertPinnedAtTheTop() {
        val row = composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(underWay.hike.id.value))
        row.assertIsDisplayed()
        val listTop = list.fetchSemanticsNode().positionInRoot.y
        assertWithMessage("how far the hike under way is below the list's top")
            .that(row.fetchSemanticsNode().positionInRoot.y - listTop)
            .isWithin(1f)
            .of(0f)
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

    private val underWay = LibraryHistoryPinnedHike(
        hike = HikeSummary(
            id = HikeId("live"),
            title = "Live Recording",
            distanceMeters = 1_000.0,
            dateEpochMillis = 0L,
            isRecording = true
        ),
        isRecording = true,
        walkPhase = null
    )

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
        const val A_FEW_PX = 3f
        const val MAX_FRAMES_FOR_THE_READ = 5
    }
}
