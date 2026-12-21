package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A row of My Hikes that only changes its place in the list is moved, not composed again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class HikeLibraryRowRunsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var uiState by mutableStateOf(HikeLibraryUiState(hikes = listOf(Gotzenalm, Hochkalter, Almbachklamm)))
    private var watch: ComposableRunWatch? = null

    @After
    fun tearDown() {
        watch?.close()
    }

    @Test
    fun aHikeLandingAboveTheOthersComposesItsOwnRowAlone() {
        showLibrary()

        val runs = rowRunsWhile { uiState = uiState.copy(hikes = listOf(Landed) + uiState.hikes) }

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(Landed.id.value)).assertIsDisplayed()
        assertThat(rowTop(Landed)).isLessThan(rowTop(Gotzenalm))
        assertThat(runs).hasSize(1)
    }

    @Test
    fun aNewSortMovesTheRowsWithoutComposingThem() {
        showLibrary()

        val runs = rowRunsWhile {
            uiState = uiState.copy(
                hikes = listOf(Almbachklamm, Gotzenalm, Hochkalter),
                sort = HikeListSort.ALPHABETICAL
            )
        }

        assertThat(rowTop(Almbachklamm)).isLessThan(rowTop(Gotzenalm))
        assertThat(rowTop(Gotzenalm)).isLessThan(rowTop(Hochkalter))
        assertThat(runs).isEmpty()
    }

    /** The rows' own bodies that run because of [change]. */
    private fun rowRunsWhile(change: () -> Unit): List<String> {
        val opened = ComposableRunWatch.open(APP_PACKAGE).also { watch = it }
        composeRule.runOnIdle(change)
        composeRule.waitForIdle()
        opened.close()
        // The list itself did run, so rows that did not are rows it left alone.
        assertThat(opened.runs.filter { it.startsWith(LIST) }).isNotEmpty()
        return opened.runs.filter { it.startsWith(ROW) }
    }

    private fun rowTop(hike: HikeSummary): Dp =
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value)).getUnclippedBoundsInRoot().top

    private fun showLibrary() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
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
                    onCancelDelete = {}
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes."
        const val LIST = "app.openhikes.feature.hikes.HikeLibraryRowsList ("
        const val ROW = "app.openhikes.core.ui.components.HikeRow ("

        val Landed = hike(id = "landed", title = "Watzmannhaus", dateEpochMillis = 4_000L)
        val Gotzenalm = hike(id = "gotzenalm", title = "Gotzenalm", dateEpochMillis = 3_000L)
        val Hochkalter = hike(id = "hochkalter", title = "Hochkalter", dateEpochMillis = 2_000L)
        val Almbachklamm = hike(id = "almbachklamm", title = "Almbachklamm", dateEpochMillis = 1_000L)

        fun hike(id: String, title: String, dateEpochMillis: Long) = HikeSummary(
            id = HikeId(id),
            title = title,
            distanceMeters = 5_000.0,
            dateEpochMillis = dateEpochMillis
        )
    }
}
