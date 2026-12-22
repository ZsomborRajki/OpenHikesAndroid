package app.openhikes.feature.community

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class CommunityPreviewPhotosSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val walk = (1..PHOTO_COUNT).map(::photo)
    private val spinner = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
    private var landed by mutableStateOf(emptyList<CommonsTrailPhoto>())
    private var isSearching by mutableStateOf(true)
    private val opened = mutableListOf<CommonsTrailPhoto>()

    @Test
    fun theFirstPhotoShowsThoughLaterOnesLandedBeforeIt() {
        setSection()

        land(4)
        land(1, 4)
        tile(1).assertIsDisplayed()

        land(1, 2, 3, 4)
        tile(1).assertIsDisplayed()
        assertThat(tile(1).getBoundsInRoot().left).isEqualTo(0.dp)
    }

    @Test
    fun aTileNamesItsPlaceAlongTheWalkAndOpensItsOwnPhotoWhileOthersAreMissing() {
        setSection()
        land(3)
        val node = tile(3).fetchSemanticsNode().id
        val left = tile(3).getBoundsInRoot().left

        land(1, 3)

        assertThat(tile(3).fetchSemanticsNode().id).isEqualTo(node)
        assertThat(tile(3).getBoundsInRoot().left).isEqualTo(left)
        tile(3).performClick()
        assertThat(opened).containsExactly(walk[2])
    }

    @Test
    fun aScrolledStripStaysWhereItIsWhilePhotosLandAndWhenFailedOnesLeave() {
        setSection()
        land(7, 8)
        scrollTo(index = 5)
        val left = tile(7).getBoundsInRoot().left
        val node = tile(7).fetchSemanticsNode().id

        land(1, 2, 7, 8, 9, 10, 11, 12)
        assertThat(tile(7).getBoundsInRoot().left).isEqualTo(left)

        // The tile at the strip's start, photo 6, goes now, with 3 to 5 before it: 7 becomes the third.
        finishSearch()
        assertThat(tile(3, total = 8).getBoundsInRoot().left).isEqualTo(left)
        assertThat(tile(3, total = 8).fetchSemanticsNode().id).isEqualTo(node)
        tile(3, total = 8).performClick()
        assertThat(opened).containsExactly(walk[6])
    }

    @Test
    fun aFailedDownloadLeavesNoPlaceholderOnceTheSearchIsOver() {
        setSection()
        land(2, 3)
        assertThat(composeRule.onAllNodes(spinner).fetchSemanticsNodes()).isNotEmpty()

        finishSearch()

        composeRule.onAllNodes(spinner).assertCountEquals(0)
        tile(1, total = 2).assertIsDisplayed()
        assertThat(tile(1, total = 2).getBoundsInRoot().left).isEqualTo(0.dp)
        tile(2, total = 2).assertIsDisplayed()
    }

    private fun scrollTo(index: Int) {
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        composeRule.waitForIdle()
    }

    private fun finishSearch() {
        isSearching = false
        composeRule.waitForIdle()
    }

    private fun land(vararg numbers: Int) {
        landed = numbers.map { walk[it - 1] }
        composeRule.waitForIdle()
    }

    private fun tile(number: Int, total: Int = PHOTO_COUNT) =
        composeRule.onNodeWithContentDescription("Photo $number of $total")

    private fun setSection() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CommunityPreviewPhotosSection(
                    photos = landed,
                    pickedPhotoIds = if (isSearching) walk.map { it.id } else emptyList(),
                    isSearching = isSearching,
                    onOpenPhoto = { opened += it },
                    modifier = Modifier.size(width = STRIP_WIDTH, height = 200.dp)
                )
            }
        }
    }

    private fun photo(number: Int) = CommonsTrailPhoto(
        id = "commons:$number",
        pageId = number,
        coordinate = GeoCoordinate(47.6740, 13.0190),
        capturedAtEpochMillis = 1_720_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/$number.jpg/960px-$number.jpg",
        localFilePath = "/photos/$number.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:$number.jpg"
            )
        ),
        distanceAlongRouteMeters = number * 100.0
    )

    private companion object {
        const val PHOTO_COUNT = 12
        val STRIP_WIDTH = 260.dp
    }
}
