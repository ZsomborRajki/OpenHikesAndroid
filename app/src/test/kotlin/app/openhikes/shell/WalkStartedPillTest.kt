package app.openhikes.shell

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkStartNotice
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The notice that a walk started by itself can be closed, however long the trail's name is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: the name has to fill the pill.
class WalkStartedPillTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aLongTrailNameLeavesRoomForClose() {
        var dismissals = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkStartedPill(
                    notice = TrailWalkStartNotice(HikeId("h1"), LONG_NAME),
                    onOpenHike = {},
                    onDismiss = { dismissals += 1 }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_STARTED_PILL).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_STARTED_PILL_DISMISS)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertThat(dismissals).isEqualTo(1)
    }

    private companion object {
        const val LONG_NAME = "Königssee and the Eiskapelle from Schönau by the Malerwinkel"
    }
}
