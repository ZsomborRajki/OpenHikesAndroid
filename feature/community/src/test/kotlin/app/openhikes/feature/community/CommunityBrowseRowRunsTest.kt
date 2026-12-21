package app.openhikes.feature.community

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommunityHandOrder
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A community row runs when what it shows changes, not whenever the list around it does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class CommunityBrowseRowRunsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val found: List<CommunityListing> = listOf("Gorge", "Ridge", "Lake", "Summit")
        .mapIndexed { index, title ->
            CommunityTestFixtures.almbachklammTrail()
                .copy(relationId = 7_700L + index, title = "$title Trail")
                .toListing()
        }
    private var order = CommunityHandOrder.None
    private var uiState by mutableStateOf(
        CommunityBrowseUiState(phase = CommunityBrowsePhase.LOADED, listings = found)
    )
    private var watch: ComposableRunWatch? = null

    @After
    fun tearDown() {
        watch?.close()
    }

    @Test
    fun aMoveRunsTheTwoRowsThatChangePlacesAlone() {
        uiState = uiState.copy(isReordering = true)
        showList()

        val runs = rowRunsWhile {
            composeRule.onNodeWithTag(OpenHikesTestTags.communityRowMoveUp(found[2].id)).performClick()
        }

        assertThat(rowTop(found[2])).isLessThan(rowTop(found[1]))
        assertThat(runs).hasSize(2)
    }

    @Test
    fun theAreasNameLandingRunsNoRow() {
        showList()

        val runs = rowRunsWhile { uiState = uiState.copy(areaName = "Berchtesgaden") }

        composeRule.onNodeWithText("Near Berchtesgaden").assertIsDisplayed()
        assertThat(runs).isEmpty()
    }

    /** The rows' own bodies that run because of [change]. */
    private fun rowRunsWhile(change: () -> Unit): List<String> {
        val opened = ComposableRunWatch.open(APP_PACKAGE).also { watch = it }
        change()
        composeRule.waitForIdle()
        opened.close()
        // The list itself did run, so rows that did not are rows it left alone.
        assertThat(opened.runs.filter { it.startsWith(LIST) }).isNotEmpty()
        return opened.runs.filter { it.startsWith(ROW) }
    }

    private fun rowTop(listing: CommunityListing): Dp =
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(listing.id)).getUnclippedBoundsInRoot().top

    private fun showList() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CommunityBrowseScreen(
                    uiState = uiState,
                    searchQuery = "",
                    onSelectListing = {},
                    onOpenActiveHike = {},
                    onRetry = {},
                    onMoveListing = { id, offset ->
                        order = order.moving(order.arranged(found), id, offset)
                        uiState = uiState.copy(listings = order.arranged(found))
                    }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes."
        const val LIST = "app.openhikes.feature.community.CommunityBrowseScreen ("
        const val ROW = "app.openhikes.feature.community.CommunityHikeRow ("
    }
}
