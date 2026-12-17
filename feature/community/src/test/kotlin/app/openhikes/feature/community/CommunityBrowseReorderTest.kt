package app.openhikes.feature.community

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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

    private val found: List<CommunityListing> = listOf("Gorge", "Ridge", "Lake").mapIndexed { index, title ->
        CommunityTestFixtures.almbachklammTrail()
            .copy(relationId = 7_700L + index, title = "$title Trail")
            .toListing()
    }

    private var order by mutableStateOf(CommunityHandOrder.None)
    private var isReordering by mutableStateOf(false)
    private var query by mutableStateOf("")
    private val opened = mutableListOf<String>()

    private fun showList(activeHike: ActiveCommunityHikeBanner? = null) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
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
        val activeActions = composeRule.onNodeWithText("Morning Loop")
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
        assertThat(activeActions).isNull()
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
