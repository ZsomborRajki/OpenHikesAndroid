package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class ElevationProfileChartTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tapDragAndAccessibilityActionsUpdateAndRetainScrubPosition() {
        val profile = sampleProfile()
        var latestDistance = 0.0

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                var scrubDistance by remember { mutableDoubleStateOf(0.0) }
                Box(modifier = Modifier.width(360.dp)) {
                    ElevationProfileChart(
                        profile = profile,
                        distanceUnit = DistanceUnit.METRIC,
                        tintHex = "#1B7F3B",
                        scrubDistanceProvider = { scrubDistance },
                        onScrubDistance = {
                            scrubDistance = it
                            latestDistance = it
                        }
                    )
                }
            }
        }

        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
        chart.assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_READOUT).assertIsDisplayed()

        // Tap at 50% width updates scrub position.
        chart.performTouchInput { click(Offset(width * 0.5f, centerY)) }
        composeRule.waitForIdle()
        assertThat(latestDistance).isWithin(profile.totalDistanceMeters * 0.1)
            .of(profile.totalDistanceMeters * 0.5)

        // Drag to 80% and release: scrub position must remain retained after up().
        chart.performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.8f, centerY))
            up()
        }
        composeRule.waitForIdle()
        assertThat(latestDistance).isWithin(profile.totalDistanceMeters * 0.1)
            .of(profile.totalDistanceMeters * 0.8)

        // Accessibility forward/backward actions step cleanly along the profile.
        val beforeStep = latestDistance
        val node = chart.fetchSemanticsNode()
        val actions = node.config[SemanticsActions.CustomActions]
        assertThat(actions.map { it.label }).containsAtLeast(
            "Step forward along trail",
            "Step backward along trail"
        )
        assertThat(node.config[SemanticsProperties.StateDescription]).contains("along the trail")

        actions.first { it.label == "Step backward along trail" }.action()
        composeRule.waitForIdle()
        assertThat(latestDistance).isLessThan(beforeStep)
    }

    @Test
    fun verticalSwipeOverChartScrollsParentLazyColumnWhileHorizontalDragScrubs() {
        val profile = sampleProfile()
        var latestDistance = 0.0
        lateinit var listState: LazyListState

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                var scrubDistance by remember { mutableDoubleStateOf(0.0) }
                listState = rememberLazyListState()
                LazyColumn(state = listState, modifier = Modifier.width(360.dp).height(280.dp)) {
                    item(key = "chart") {
                        ElevationProfileChart(
                            profile = profile,
                            distanceUnit = DistanceUnit.METRIC,
                            tintHex = "#1B7F3B",
                            scrubDistanceProvider = { scrubDistance },
                            onScrubDistance = {
                                scrubDistance = it
                                latestDistance = it
                            }
                        )
                    }
                    items(5) { idx ->
                        Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                            Text("Detail section $idx")
                        }
                    }
                }
            }
        }

        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
        chart.assertIsDisplayed()
        chart.performTouchInput { swipeUp(startY = bottom - 12f, endY = top + 12f) }
        composeRule.waitForIdle()
        assertThat(listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0).isTrue()
        assertThat(latestDistance).isEqualTo(0.0)

        composeRule.runOnUiThread { listState.requestScrollToItem(0) }
        composeRule.waitForIdle()

        chart.performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.8f, centerY))
            up()
        }
        composeRule.waitForIdle()
        assertThat(latestDistance).isWithin(profile.totalDistanceMeters * 0.1)
            .of(profile.totalDistanceMeters * 0.8)
        assertThat(listState.firstVisibleItemIndex).isEqualTo(0)
        assertThat(listState.firstVisibleItemScrollOffset).isEqualTo(0)
    }

    @Test
    fun walkCoverageEndsTheSpokenPositionWithWhetherThePointWasHiked() {
        val profile = sampleProfile()
        val half = profile.totalDistanceMeters / 2.0
        var scrubDistance by mutableDoubleStateOf(profile.totalDistanceMeters * 0.25)

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(360.dp)) {
                    ElevationProfileChart(
                        profile = profile,
                        distanceUnit = DistanceUnit.METRIC,
                        tintHex = "#1B7F3B",
                        scrubDistanceProvider = { scrubDistance },
                        onScrubDistance = { scrubDistance = it },
                        coverage = ElevationChartCoverage(listOf(0.0..half))
                    )
                }
            }
        }

        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
        assertThat(chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).endsWith(", Hiked")

        chart.performTouchInput { click(Offset(width * 0.8f, centerY)) }
        composeRule.waitForIdle()
        assertThat(scrubDistance).isGreaterThan(half)
        assertThat(chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).endsWith(", Not hiked")
    }

    @Test
    fun graphWithoutCoverageSaysNothingAboutHiking() {
        val profile = sampleProfile()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(360.dp)) {
                    ElevationProfileChart(
                        profile = profile,
                        distanceUnit = DistanceUnit.METRIC,
                        tintHex = "#1B7F3B",
                        scrubDistanceProvider = { 0.0 },
                        onScrubDistance = {}
                    )
                }
            }
        }

        val spoken = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertThat(spoken).endsWith("along the trail")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real layers, so a redraw of the plot can be counted.
    fun scrubbingRedrawsOnlyTheCursorAndReadoutNeverTheStaticPlot() {
        val profile = longSyntheticProfile()
        val scrubDistance = mutableDoubleStateOf(0.0)
        var plotDraws = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(360.dp)) {
                    ElevationProfileChart(
                        profile = profile,
                        distanceUnit = DistanceUnit.METRIC,
                        tintHex = "#1B7F3B",
                        scrubDistanceProvider = { scrubDistance.doubleValue },
                        onScrubDistance = { scrubDistance.doubleValue = it },
                        // Drawn in the same layer as the plot: it runs whenever the plot is drawn again.
                        modifier = Modifier.drawWithContent {
                            plotDraws += 1
                            drawContent()
                        }
                    )
                }
            }
        }
        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertIsDisplayed()
        composeRule.waitForIdle()
        val drawsBefore = plotDraws
        assertThat(drawsBefore).isGreaterThan(0)

        // Far apart, so the readout changes width as well as place ("1.1 km", "10.1 km").
        chart.performTouchInput { down(Offset(width * 0.5f, centerY)) }
        val distances = listOf(0.9f, 0.1f, 0.6f, 0.95f).map { fraction ->
            chart.performTouchInput { moveTo(Offset(width * fraction, centerY)) }
            composeRule.waitForIdle()
            scrubDistance.doubleValue
        }
        chart.performTouchInput { up() }
        composeRule.waitForIdle()

        assertThat(distances).containsNoDuplicates()
        assertThat(plotDraws).isEqualTo(drawsBefore)
    }

    private fun sampleProfile(): RouteProfile = RouteProfile.from(
        (0..10).map { idx ->
            RouteCoordinate(
                latitude = 47.70 + idx * 0.001,
                longitude = 12.80,
                elevationMeters = 500.0 + idx * 10.0
            )
        }
    )

    private fun longSyntheticProfile(): RouteProfile = RouteProfile.from(
        (0..100).map { idx ->
            RouteCoordinate(
                latitude = 47.70 + idx * 0.00101,
                longitude = 12.80,
                elevationMeters = 150.0 + idx * 4.0
            )
        }
    )
}
