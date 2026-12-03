package app.openhikes.feature.hikes

import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteAssembly
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteIndexRange
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeRouteCheckNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysUncheckedSectionsAndNotOnFootAndInvokesClick() {
        val edit = RouteEdit(
            assembly = RouteAssembly(
                pieces = listOf(RouteAssembly.Piece.Check(0)),
                checks = listOf(
                    RouteCheck(
                        id = 0,
                        kind = RouteCheck.Kind.SNAPPED,
                        savedChoice = RouteCheck.Choice.Matched,
                        savedRange = RouteIndexRange(0, 2),
                        rawRange = RouteIndexRange(0, 2),
                        trailName = "Thumsee Ridge Path"
                    )
                )
            ),
            notOnFoot = RouteEdit.NotOnFoot(trailingMeters = 1_500.0, isChecked = false)
        )
        var clicked = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRouteCheckNoticeCard(
                    routeEdit = edit,
                    distanceUnit = DistanceUnit.METRIC,
                    onClick = { clicked = true }
                )
            }
        }

        val node = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ROUTE_CHECK)
        node.assertIsDisplayed()
        node.assertContentDescriptionContains("Check Route", substring = true)
        node.assertContentDescriptionContains("1 section to check", substring = true)
        node.assertContentDescriptionContains("not on foot", substring = true)
        node.performClick()
        assertThat(clicked).isTrue()
    }

    @Test
    fun hidesNoticeOnceAllChecksAreLookedAt() {
        val lookedEdit = RouteEdit(
            assembly = RouteAssembly(
                pieces = listOf(RouteAssembly.Piece.Check(0)),
                checks = listOf(
                    RouteCheck(
                        id = 0,
                        kind = RouteCheck.Kind.SNAPPED,
                        savedChoice = RouteCheck.Choice.Matched,
                        savedRange = RouteIndexRange(0, 2),
                        rawRange = RouteIndexRange(0, 2),
                        isChecked = true
                    )
                )
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRouteCheckNoticeCard(
                    routeEdit = lookedEdit,
                    distanceUnit = DistanceUnit.METRIC,
                    onClick = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ROUTE_CHECK).assertDoesNotExist()
    }
}
