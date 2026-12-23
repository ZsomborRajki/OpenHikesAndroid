package app.openhikes.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.ElevationChartShade
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteShade
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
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
    fun graphInTheMapsColorsSaysWhatTheColorUnderTheTrackerStandsFor() {
        val profile = sampleProfile()
        val half = profile.totalDistanceMeters / 2.0
        val shades = listOf(ElevationChartShade(meters = 0.0..half, shade = RouteShade.EASY))
        var coloring by mutableStateOf(RouteColoring.ELEVATION)
        var scrubDistance by mutableDoubleStateOf(0.0)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                ElevationProfileChart(
                    profile = profile,
                    distanceUnit = DistanceUnit.METRIC,
                    tintHex = HIKE_TINT,
                    scrubDistanceProvider = { scrubDistance },
                    onScrubDistance = {},
                    shading = ElevationChartShading(coloring, shades)
                )
            }
        }
        fun spoken() = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

        assertThat(spoken()).endsWith("along the trail, Grade from 10 to 15%")

        composeRule.runOnIdle { coloring = RouteColoring.DIFFICULTY }
        composeRule.waitForIdle()
        assertThat(spoken()).endsWith("along the trail, Mountain Hiking")

        // Nothing was measured there, and the graph is in the hike's own color.
        composeRule.runOnIdle { scrubDistance = half * 1.5 }
        composeRule.waitForIdle()
        assertThat(spoken()).endsWith("along the trail")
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

    @Test
    fun aLongTrailWithLittleClimbFillsThePlotAndIsLabeledWithTheHeightsItReaches() {
        // Some thirty kilometers for a third of a kilometer of height.
        val profile = profileOf(532.0, 700.0, 867.0, 640.0, stepDegrees = 0.09)
        assertThat(profile.totalDistanceMeters).isGreaterThan(29_000.0)

        val domain = elevationDomain(profile)
        assertThat(domain.start).isWithin(HEIGHT_TOLERANCE).of(498.5)
        assertThat(domain.endInclusive).isWithin(HEIGHT_TOLERANCE).of(900.5)

        setChart(profile)
        composeRule.onNodeWithText("532 m – 867 m").assertIsDisplayed()
    }

    @Test
    fun aLevelTrailStaysLevelOnAnAxisOfAHundredMetersAroundIt() {
        val profile = profileOf(500.0, 520.0, 505.0)

        val domain = elevationDomain(profile)
        assertThat(domain.start).isWithin(HEIGHT_TOLERANCE).of(450.0)
        assertThat(domain.endInclusive).isWithin(HEIGHT_TOLERANCE).of(570.0)

        setChart(profile)
        composeRule.onNodeWithText("500 m – 520 m").assertIsDisplayed()
    }

    @Test
    fun aSteepTrailFillsThePlotOnTheSameScaleHoweverLongItIs() {
        val steep = profileOf(600.0, 1_400.0, 900.0, stepDegrees = 0.01)
        val long = profileOf(600.0, 1_400.0, 900.0, stepDegrees = 0.2)

        val domain = elevationDomain(steep)
        assertThat(domain.start).isWithin(HEIGHT_TOLERANCE).of(520.0)
        assertThat(domain.endInclusive).isWithin(HEIGHT_TOLERANCE).of(1_480.0)
        assertThat(elevationDomain(long)).isEqualTo(domain)

        setChart(steep)
        composeRule.onNodeWithText("600 m – 1,400 m").assertIsDisplayed()
    }

    @Test
    fun aLevelPathJustBelowSeaLevelIsAtZeroWithNoMinusSign() {
        val profile = profileOf(-0.4, -0.4, -0.4)
        val domain = elevationDomain(profile)
        assertThat((domain.start + domain.endInclusive) / 2.0).isWithin(HEIGHT_TOLERANCE).of(-0.4)

        setChart(profile)

        composeRule.onNodeWithText("0 m – 0 m").assertIsDisplayed()
        composeRule.onNodeWithText("0 m · 0 m").assertIsDisplayed()
        val spoken = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertThat(spoken).startsWith("0 meters at ")
    }

    @Test
    fun theRangeIsTheStatisticsOwnWhereThePlotLeavesTheHighestPointOut() {
        // Two heights at the spot the walk resumed at: the plot keeps the later one.
        val profile = RouteProfile.from(
            listOf(
                RouteCoordinate(latitude = 47.70, longitude = 12.80, elevationMeters = 600.0),
                RouteCoordinate(latitude = 47.71, longitude = 12.80, elevationMeters = 800.0),
                RouteCoordinate(
                    latitude = 47.72,
                    longitude = 12.80,
                    elevationMeters = 812.0,
                    boundary = RouteBoundary.PAUSED
                ),
                RouteCoordinate(latitude = 47.72, longitude = 12.80, elevationMeters = 805.0),
                RouteCoordinate(latitude = 47.73, longitude = 12.80, elevationMeters = 700.0)
            )
        )
        assertThat(profile.elevationRange).isEqualTo(600.0..805.0)

        setChart(profile)

        composeRule.onNodeWithText("600 m – 812 m").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun atTheLargestTextTheReadoutLeavesTheMarkerOnTheSummitWhole() {
        // Level at the top, so the line beside the marker is at the marker's own height.
        val profile = profileOf(600.0, 800.0, 800.0, 800.0, 600.0)
        setChart(profile, scrubDistance = profile.totalDistanceMeters / 2.0, fontScale = 2f)

        val readoutBottom = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_READOUT).fetchSemanticsNode()
            .let { it.positionInRoot.y + it.size.height }
        assertThat(readoutBottom).isGreaterThan(28f) // The room it has at normal text.
        val picture = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).captureToImage().toPixelMap()
        val middle = picture.width / 2
        val halo = (0 until picture.height).filter { picture[middle, it] == Color.White }
        val line = (0 until picture.height).filter { picture[middle - 40, it] == Color(0xFF1B7F3B) }

        assertThat(halo.first().toFloat()).isAtLeast(readoutBottom)
        // Eight dp either side of the middle, and the profile runs through the middle.
        assertThat(halo.last() - halo.first()).isIn(14..16)
        assertThat(line.average()).isWithin(1.0).of((halo.first() + halo.last()) / 2.0)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun drawsTheProfileInTheMapsColorsAndTheHikesOwnWhereNothingWasMeasured() {
        // Level, so the line is at one height all the way and each band can be read off it.
        val profile = profileOf(*DoubleArray(11) { 500.0 }, stepDegrees = 0.001)
        val meters = profile.totalDistanceMeters
        setChart(
            profile = profile,
            shading = ElevationChartShading(
                coloring = RouteColoring.ELEVATION,
                shades = listOf(
                    ElevationChartShade(meters = 0.0..meters * 0.3, shade = RouteShade.EASIEST),
                    ElevationChartShade(meters = meters * 0.3..meters * 0.6, shade = RouteShade.HARD)
                )
            )
        )

        val picture = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).captureToImage().toPixelMap()

        fun isDrawnAt(share: Float, hex: String): Boolean {
            val column = (picture.width * share).toInt()
            return (0 until picture.height).any { picture[column, it] == parseHexColorOrDefault(hex, Color.Black) }
        }
        assertThat(isDrawnAt(0.2f, RouteShade.EASIEST.hexColor)).isTrue()
        assertThat(isDrawnAt(0.45f, RouteShade.HARD.hexColor)).isTrue()
        assertThat(isDrawnAt(0.45f, HIKE_TINT)).isFalse()
        assertThat(isDrawnAt(0.8f, HIKE_TINT)).isTrue()
    }

    private fun setChart(
        profile: RouteProfile,
        scrubDistance: Double = 0.0,
        fontScale: Float = 1f,
        shading: ElevationChartShading? = null
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(360.dp).background(Color.Black)) {
                        ElevationProfileChart(
                            profile = profile,
                            distanceUnit = DistanceUnit.METRIC,
                            tintHex = HIKE_TINT,
                            scrubDistanceProvider = { scrubDistance },
                            onScrubDistance = {},
                            shading = shading
                        )
                    }
                }
            }
        }
    }

    /** A walk due north through [heights], [stepDegrees] of latitude between one and the next. */
    private fun profileOf(vararg heights: Double, stepDegrees: Double = 0.01): RouteProfile = RouteProfile.from(
        heights.mapIndexed { index, height ->
            RouteCoordinate(
                latitude = 47.70 + index * stepDegrees,
                longitude = 12.80,
                elevationMeters = height
            )
        }
    )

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

    private companion object {
        const val HEIGHT_TOLERANCE = 0.001
        const val HIKE_TINT = "#1B7F3B"
    }
}
