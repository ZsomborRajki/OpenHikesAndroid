package app.openhikes.feature.trailmaker

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Trail Maker's travel mode selector offers Hiking and Walking alone, and TalkBack hears it as one
 * row of two: each segment by its word, its place in the row, and whether it is chosen.
 */
@RunWith(RobolectricTestRunner::class)
class TrailTravelModeBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var hostView: View
    private var selected by mutableStateOf(TrailTravelMode.HIKING)
    private val picked = mutableListOf<TrailTravelMode>()

    private fun show() {
        composeRule.setContent {
            hostView = LocalView.current
            OpenHikesTheme(dynamicColor = false) {
                TrailTravelModeBar(
                    selectedMode = selected,
                    enabled = true,
                    onSelectMode = { mode ->
                        picked += mode
                        selected = mode
                    }
                )
            }
        }
    }

    private fun segment(mode: TrailTravelMode) = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(mode.id))

    @Test
    fun offersHikingAndWalkingOnlyEachSpokenByItsWord() {
        show()

        segment(TrailTravelMode.HIKING)
            .assertContentDescriptionEquals("Hiking")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertHeightIsAtLeast(48.dp)
            .assertIsSelected()
        segment(TrailTravelMode.WALKING)
            .assertContentDescriptionEquals("Walking")
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotSelected()
        segment(TrailTravelMode.CYCLING).assertDoesNotExist()
        segment(TrailTravelMode.DRIVING).assertDoesNotExist()

        segment(TrailTravelMode.WALKING).performClick()

        assertThat(picked).containsExactly(TrailTravelMode.WALKING)
        segment(TrailTravelMode.WALKING).assertIsSelected()
        segment(TrailTravelMode.HIKING).assertIsNotSelected()
    }

    @Test
    fun talkBackHearsTheRowAsOneOfTwo() {
        show()

        val row = accessibilityNodeInfo(OpenHikesTestTags.TRAIL_DRAFT_MODE)
        val hiking = accessibilityNodeInfo(OpenHikesTestTags.trailDraftMode(TrailTravelMode.HIKING.id))
        val walking = accessibilityNodeInfo(OpenHikesTestTags.trailDraftMode(TrailTravelMode.WALKING.id))

        val collection = requireNotNull(row.collectionInfo) { "The mode row is not a collection" }
        assertThat(collection.rowCount).isEqualTo(1)
        assertThat(collection.columnCount).isEqualTo(2)
        assertThat(requireNotNull(hiking.collectionItemInfo).columnIndex).isEqualTo(0)
        assertThat(requireNotNull(walking.collectionItemInfo).columnIndex).isEqualTo(1)
        // A radio button in a group: TalkBack says "checked", not "selected".
        assertThat(hiking.checked).isEqualTo(AccessibilityNodeInfo.CHECKED_STATE_TRUE)
        assertThat(walking.checked).isEqualTo(AccessibilityNodeInfo.CHECKED_STATE_FALSE)
    }

    /** What the platform hands TalkBack for the node tagged [tag]. */
    private fun accessibilityNodeInfo(tag: String): AccessibilityNodeInfo {
        val id = composeRule.onNodeWithTag(tag).fetchSemanticsNode().id
        return composeRule.runOnIdle {
            requireNotNull(hostView.accessibilityNodeProvider?.createAccessibilityNodeInfo(id)) {
                "No accessibility node for $tag"
            }
        }
    }
}
