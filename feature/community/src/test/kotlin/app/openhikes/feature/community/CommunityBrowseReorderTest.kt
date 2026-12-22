package app.openhikes.feature.community

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommunityHandOrder
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Community list put in the hiker's own order: how reorder mode is reached and left, what a
 * row offers while it is on (to a finger and to TalkBack), and that the walk under way stays put.
 * The order itself is applied the way the view model applies it, through [CommunityHandOrder].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityBrowseReorderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var found: List<CommunityListing> = trails("Gorge", "Ridge", "Lake")

    private var order by mutableStateOf(CommunityHandOrder.None)
    private var isReordering by mutableStateOf(false)
    private var query by mutableStateOf("")
    private val opened = mutableListOf<String>()

    private fun showList(activeHike: ActiveCommunityHikeBanner? = null, height: Dp? = null) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface(modifier = if (height == null) Modifier else Modifier.height(height)) {
                    CommunityBrowseScreen(
                        uiState = CommunityBrowseUiState(
                            phase = CommunityBrowsePhase.LOADED,
                            listings = order.arranged(found),
                            matchingListings = found.take(1),
                            areaName = "Berchtesgaden",
                            distanceUnit = DistanceUnit.METRIC,
                            activeHike = activeHike,
                            isReordering = isReordering
                        ),
                        searchQuery = query,
                        onSelectListing = { opened += it.id },
                        onOpenActiveHike = {},
                        onRetry = {},
                        onEnterReorderMode = { isReordering = true },
                        onExitReorderMode = { isReordering = false },
                        onMoveListing = { id, offset -> order = order.moving(order.arranged(found), id, offset) }
                    )
                }
            }
        }
    }

    @Test
    fun theHeaderActionShowsMoveControlsThatReorderTheListAndDonePutsThemAway() {
        showList()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Reorder List")
            .performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[0].id)).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveDown(found[2].id)).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[2].id)).performClick()
        composeRule.waitForIdle()
        assertThat(rowsTopToBottom()).containsExactly(found[0].id, found[2].id, found[1].id).inOrder()

        // A tap on a row moves nothing and opens nothing while the controls are out.
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(found[1].id)).assertHasNoClickAction()

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[2].id)).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(found[1].id)).performClick()
        assertThat(opened).containsExactly(found[1].id)
        assertThat(rowsTopToBottom()).containsExactly(found[0].id, found[2].id, found[1].id).inOrder()
    }

    @Test
    fun aLongPressOffersReorderingAndBackLeavesItWithTheOrderKept() {
        showList()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(found[1].id)).performTouchInput { longClick() }
        composeRule.onNodeWithText("Reorder List").performClick()
        assertThat(isReordering).isTrue()
        assertThat(opened).isEmpty()

        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveDown(found[0].id)).performClick()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        assertThat(isReordering).isFalse()
        assertThat(rowsTopToBottom()).containsExactly(found[1].id, found[0].id, found[2].id).inOrder()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON).assertIsDisplayed()
    }

    @Test
    fun talkBackMovesARowThroughItsOwnActionsInTheOrderTheListShows() {
        isReordering = true
        showList()

        assertThat(actionLabels(found[0].id)).containsExactly("Move Gorge Trail down")
        assertThat(actionLabels(found[1].id)).containsExactly("Move Ridge Trail up", "Move Ridge Trail down").inOrder()
        assertThat(actionLabels(found[2].id)).containsExactly("Move Lake Trail up")

        composeRule.runOnIdle { performAction(found[2].id, "Move Lake Trail up") }
        composeRule.runOnIdle { performAction(found[2].id, "Move Lake Trail up") }
        composeRule.waitForIdle()

        assertThat(rowsTopToBottom()).containsExactly(found[2].id, found[0].id, found[1].id).inOrder()
        // TalkBack reads rows by where they sit, so the row now first offers only a way down.
        assertThat(actionLabels(found[2].id)).containsExactly("Move Lake Trail down")
    }

    @Test
    fun aTitleSearchPutsTheControlsAwayAndOffersNoReordering() {
        isReordering = true
        showList()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[1].id)).assertExists()

        query = "Gorge"
        composeRule.waitForIdle()

        assertThat(isReordering).isFalse()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[0].id)).assertDoesNotExist()
    }

    @Test
    fun theWalkUnderWayStaysPinnedAboveTheRowsAndCannotBeMoved() {
        isReordering = true
        showList(
            activeHike = ActiveCommunityHikeBanner(
                hikeId = HikeId("walk-1"),
                title = "Morning Loop",
                distanceMeters = 3_000.0,
                tintHex = "#2E7D32",
                isRecording = false
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[2].id)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[2].id)).performClick()
        composeRule.waitForIdle()

        val activeTop = composeRule.onNodeWithText("Morning Loop", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.top
        val firstRowTop = composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(found[2].id))
            .fetchSemanticsNode().boundsInRoot.top
        assertThat(activeTop).isLessThan(firstRowTop)
        // Under the title, which stays in sight with its weather at the sheet's lowest height.
        val headerTop = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON)
            .fetchSemanticsNode().boundsInRoot.top
        assertThat(headerTop).isLessThan(activeTop)
        val activeActions = composeRule.onNodeWithText("Morning Loop")
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
        assertThat(activeActions).isNull()
    }

    @Test
    fun eachRowTellsTalkBackWhereItStandsAndAMoveUpdatesIt() {
        showList()
        assertThat(stateOf(found[2].id)).isNull()

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON).performClick()
        assertThat(found.map { stateOf(it.id) }).containsExactly("1 of 3", "2 of 3", "3 of 3").inOrder()

        composeRule.runOnIdle { performAction(found[2].id, "Move Lake Trail up") }
        composeRule.waitForIdle()

        assertThat(stateOf(found[2].id)).isEqualTo("2 of 3")
        assertThat(stateOf(found[1].id)).isEqualTo("3 of 3")
    }

    @Test
    fun aRowMovedPastTheTopOfTheViewportIsScrolledBackIntoSight() {
        found = trails(*Array(12) { "Path $it" })
        isReordering = true
        showList(height = 360.dp)
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey(found[5].id)
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(found[5].id)).assertIsDisplayed()

        // Moving the second row shown above the first: the list would keep the first where it was.
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[6].id)).performClick()
        composeRule.waitForIdle()

        assertThat(isFullyShown(found[6].id)).isTrue()
        assertThat(rowTop(found[6].id)).isLessThan(rowTop(found[5].id))
    }

    @Test
    fun aRowMovedPastTheBottomOfTheViewportIsScrolledIntoSight() {
        found = trails(*Array(12) { "Path $it" })
        isReordering = true
        showList(height = 360.dp)
        val lastShown = found.last { isFullyShown(it.id) }

        repeat(2) {
            composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveDown(lastShown.id)).performClick()
            composeRule.waitForIdle()
            assertThat(isFullyShown(lastShown.id)).isTrue()
        }
    }

    /** Whether the row is laid out wholly inside the list's viewport. */
    private fun isFullyShown(listingId: String): Boolean {
        val row = composeRule.onAllNodesWithTag(OpenHikesTestTags.communityHikeRow(listingId))
            .fetchSemanticsNodes().singleOrNull() ?: return false
        val viewport = composeRule.onNode(hasScrollToKeyAction()).fetchSemanticsNode().boundsInRoot
        return row.boundsInRoot.top >= viewport.top && row.boundsInRoot.bottom <= viewport.bottom
    }

    private fun rowTop(listingId: String): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(listingId)).fetchSemanticsNode().boundsInRoot.top

    private fun stateOf(listingId: String): String? =
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(listingId))
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun trails(vararg titles: String): List<CommunityListing> = titles.mapIndexed { index, title ->
        CommunityTestFixtures.almbachklammTrail()
            .copy(relationId = 7_700L + index, title = "$title Trail")
            .toListing()
    }

    private fun rowsTopToBottom(): List<String> = found.map { it.id }
        .sortedBy { id ->
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(id)).fetchSemanticsNode().boundsInRoot.top
        }

    private fun actionLabels(listingId: String): List<String> =
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(listingId))
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    private fun performAction(listingId: String, label: String) {
        val action = composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(listingId))
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
            .single { it.label == label }
        action.action()
    }
}
