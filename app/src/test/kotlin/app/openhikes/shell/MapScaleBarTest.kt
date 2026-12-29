package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapScaleBar
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.MapScaleReading
import app.openhikes.core.model.MapScaleUnit
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class MapScaleBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun barStaysHiddenUntilTheHikerZoomsThenFadesOnceTheZoomSettles() {
        val readings = MutableStateFlow(readingAt(zoom = 12.0))
        showSlot(readings)

        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR).assertDoesNotExist()

        readings.value = readingAt(zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Map scale: 500 m")

        // A second zoom inside the linger keeps it up and restarts the wait.
        readings.value = readingAt(zoom = 12.0)
        composeRule.mainClock.advanceTimeBy(MAP_SCALE_BAR_LINGER_MILLIS - SETTLE_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Map scale: 1 km")

        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS + FADE_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR).assertDoesNotExist()
    }

    @Test
    fun panningAtTheSameZoomDoesNotBringTheBarUp() {
        val readings = MutableStateFlow(readingAt(zoom = 12.0))
        showSlot(readings)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        readings.value = readingAt(zoom = 12.0, latitude = 47.9)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        readings.value = readingAt(zoom = 12.0004, latitude = 48.1)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR).assertDoesNotExist()
    }

    @Test
    fun panningRunsNothingWhileTheBarIsHidden() {
        val readings = MutableStateFlow(readingAt(zoom = 12.0))
        showSlot(readings)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        val whilePanning = ComposableRunWatch.open(SCALE_BAR_PREFIX).use { watch ->
            listOf(47.8, 47.9, 48.0).forEach { latitude ->
                readings.value = readingAt(zoom = 12.0, latitude = latitude)
                composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
            }
            watch.runs
        }
        val whileZooming = ComposableRunWatch.open(SCALE_BAR_PREFIX).use { watch ->
            readings.value = readingAt(zoom = 13.0)
            composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
            watch.runs
        }

        assertThat(whilePanning).isEmpty()
        assertThat(whileZooming).isNotEmpty()
    }

    @Test
    fun imperialMapsLabelTheBarInFeetAndMiles() {
        val readings = MutableStateFlow(readingAt(zoom = 12.0))
        showSlot(readings, unit = DistanceUnit.IMPERIAL)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        readings.value = readingAt(zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertContentDescriptionEquals("Map scale: 2,000 ft")

        readings.value = readingAt(zoom = 10.0)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertContentDescriptionEquals("Map scale: 2 mi")
    }

    @Test
    fun onANarrowMapTheBarPicksADistanceThatFitsTheRoomItIsGiven() {
        // 2.2 m/dp: the usual 96dp bar would stand for 200 m, but this slot leaves 76dp of line.
        val readings = MutableStateFlow(MapScaleReading(zoom = 12.0, metersPerDp = 2.2))
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(NARROW_SLOT_WIDTH_DP.dp)) {
                    MapScaleBarSlot(state = rememberMapScaleBarState(readings), distanceUnit = DistanceUnit.METRIC)
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        readings.value = MapScaleReading(zoom = 12.5, metersPerDp = 2.2)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        val bounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Map scale: 100 m")
            .getUnclippedBoundsInRoot()
        // A 100 m line at 2.2 m/dp, plus 8dp of padding on each side, drawn uncut.
        assertThat(bounds.width.value).isWithin(0.5f).of(100f / 2.2f + 16f)
        assertThat(bounds.width.value).isAtMost(NARROW_SLOT_WIDTH_DP)
    }

    @Test
    fun indicatorDrawsItsLineAsWideAsTheDistanceIsOnTheMap() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapScaleBarIndicator(bar = MapScaleBar(value = 200, unit = MapScaleUnit.METERS, widthDp = 80.0))
            }
        }

        val bounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Map scale: 200 m")
            .getUnclippedBoundsInRoot()
        // The 80dp line plus 8dp of padding on each side.
        assertThat(bounds.width.value).isWithin(0.5f).of(96f)
    }

    @Test
    fun barFloatsAboveTheAttributionPillWithoutMovingOrSqueezingIt() {
        val readings = MutableStateFlow(readingAt(zoom = 12.0))
        showPortraitControls(readings)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        val attributionAtRest = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        readings.value = readingAt(zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        val bar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val attribution = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).getUnclippedBoundsInRoot()
        val record = composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).getUnclippedBoundsInRoot()

        // The credits keep their place and their full width; the bar sits clear above them.
        assertThat(attribution).isEqualTo(attributionAtRest)
        assertThat(bar.bottom).isAtMost(attribution.top)
        assertThat(bar.left).isEqualTo(attribution.left)
        assertThat(bar.right).isLessThan(record.left)
    }

    @Test
    fun collapsingTheSheetAfterTheFadeDoesNotBringTheBarBack() {
        val readings = MutableStateFlow(readingAt(zoom = 12.0))
        val detent = MutableStateFlow(SheetDetent.HALF)
        showPortraitControls(readings, detent)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        readings.value = readingAt(zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        val bar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
        bar.assertIsDisplayed()

        detent.value = SheetDetent.EXPANDED
        composeRule.mainClock.advanceTimeByFrame()
        bar.assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(MAP_SCALE_BAR_LINGER_MILLIS + FADE_MILLIS)

        detent.value = SheetDetent.HALF
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertIsDisplayed()
        bar.assertDoesNotExist()
    }

    private fun showPortraitControls(
        readings: StateFlow<MapScaleReading>,
        detent: StateFlow<SheetDetent> = MutableStateFlow(SheetDetent.HALF)
    ) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(width = 411.dp, height = 891.dp)) {
                    MapFloatingControls(
                        shellLayout = ShellLayout.BOTTOM_SHEET,
                        sheetDetent = detent.collectAsState().value,
                        sheetTopOffsetProvider = { 440f },
                        sidePanelEdge = 0.dp,
                        overlayState = MapOverlayState(),
                        showAttributionDialog = false,
                        cameraChrome = MapCameraChromeState(scaleFlow = readings),
                        onOpenMapModes = {},
                        onOpenAttributionDialog = {},
                        onDismissAttributionDialog = {},
                        onOpenUrl = {},
                        isOnHome = true
                    )
                }
            }
        }
    }

    private fun showSlot(readings: MutableStateFlow<MapScaleReading>, unit: DistanceUnit = DistanceUnit.METRIC) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapScaleBarSlot(state = rememberMapScaleBarState(readings), distanceUnit = unit)
            }
        }
    }

    private fun readingAt(zoom: Double, latitude: Double = 47.7215): MapScaleReading =
        MapScaleBarPolicy.reading(latitude = latitude, zoom = zoom)

    private companion object {
        const val SCALE_BAR_PREFIX = "app.openhikes.shell.MapScaleBar"
        const val SETTLE_MILLIS = 500L
        const val FADE_MILLIS = 1_000L
        const val NARROW_SLOT_WIDTH_DP = 92f
    }
}
