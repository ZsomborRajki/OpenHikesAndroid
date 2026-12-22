package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HikePhotoStripTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var photos by mutableStateOf(emptyList<HikePhoto>())
    private val opened = mutableListOf<String>()

    @Test
    fun aStripAtItsStartShowsAnEarlierPhotoThatLandsLater() {
        setStrip()
        show(5, 6, 7, 8, 9)

        show(1, 5, 6, 7, 8, 9)
        tile(1).assertIsDisplayed()

        show(1, 2, 3, 5, 6, 7, 8, 9)
        tile(1).assertIsDisplayed()
        assertThat(tile(1).getBoundsInRoot().left).isEqualTo(0.dp)
    }

    @Test
    fun aScrolledStripStaysOnThePhotosItShows() {
        setStrip()
        show(5, 6, 7, 8, 9, 10, 11, 12)
        scrollTo(index = 3)
        val left = tile(9).getBoundsInRoot().left

        show(1, 2, 5, 6, 7, 8, 9, 10, 11, 12)
        assertThat(tile(9).getBoundsInRoot().left).isEqualTo(left)

        // 8 stood at the strip's start, and 2 goes with it.
        show(1, 5, 6, 7, 9, 10, 11, 12)
        assertThat(tile(9).getBoundsInRoot().left).isEqualTo(left)
        tile(9).performClick()
        assertThat(opened).containsExactly("9")
    }

    @Test
    fun aScreenReadersTileIsNotPushedOutOfAStripAtItsStart() {
        setStrip(assistiveServiceOn = true)
        show(5, 6, 7, 8, 9)
        val node = tile(7).fetchSemanticsNode().id

        show(1, 2, 3, 4, 5, 6, 7, 8, 9)

        tile(7).assertIsDisplayed()
        assertThat(tile(7).fetchSemanticsNode().id).isEqualTo(node)
    }

    private fun scrollTo(index: Int) {
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        composeRule.waitForIdle()
    }

    private fun show(vararg numbers: Int) {
        photos = numbers.map { number ->
            HikePhoto(id = "$number", hikeId = HikeId("hike"), capturedAtEpochMillis = number * 1_000L)
        }
        composeRule.waitForIdle()
    }

    private fun tile(number: Int) = composeRule.onNodeWithTag(OpenHikesTestTags.hikePhotoTile("$number"))

    private fun setStrip(assistiveServiceOn: Boolean = false) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePhotoStrip(
                    photos = photos,
                    loadThumbnailBytes = { null },
                    onPhotoClick = { opened += it.id },
                    modifier = Modifier.width(260.dp),
                    assistiveServiceOn = assistiveServiceOn
                )
            }
        }
    }
}
