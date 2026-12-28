package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailMapScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val map = WatchTrailMap(watchTrail())
    private val camera = TrailMapCamera(map)
    private val position = mutableStateOf<WatchFollowPosition?>(null)
    private val heading = mutableStateOf<Double?>(null)
    private val held = mutableStateOf(emptySet<TileAddress>())
    private val following = mutableStateOf<TrailFollowState?>(null)
    private val ambientModeManager = FakeAmbientModeManager()
    private val loads = mutableListOf<TileAddress>()
    private var unit by mutableStateOf(DistanceUnit.METRIC)

    /** On the clock the screen's waits run on. */
    private fun elapsedRealtimeMillis(): Long = STARTED + composeRule.mainClock.currentTime

    private fun reading(isOnTrail: Boolean?, hasReachedEnd: Boolean = false) = TrailFollowState(
        hikeId = "hike-1",
        title = "Ridge",
        reading = WatchFollowReading(
            isOnTrail = isOnTrail,
            coveredFraction = 0.25,
            metersLeft = 1_500.0,
            nextJunction = null,
            hasReachedEnd = hasReachedEnd
        )
    )

    private fun hikerAt(latitude: Double, longitude: Double = 8.0, offTrailMeters: Double = 0.0) = WatchFollowPosition(
        coordinate = GeoCoordinate(latitude, longitude),
        courseDegrees = null,
        fixEpochMillis = 0L,
        takenAtMillis = elapsedRealtimeMillis(),
        nearestOnTrail = GeoCoordinate(latitude, 8.0),
        offTrailMeters = offTrailMeters
    )

    private fun ground(): ImageBitmap = ImageBitmap(8, 8).also {
        Canvas(it).drawRect(0f, 0f, 8f, 8f, Paint().apply { color = GROUND })
    }

    private fun show(fontScale: Float = 1f, onDismissCue: (Int) -> Unit = {}) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalAmbientModeManager provides ambientModeManager,
                LocalDensity provides Density(LocalDensity.current.density, fontScale)
            ) {
                OpenHikesWatchTheme(useDynamicColor = false) {
                    AppScaffold(timeText = {}) {
                        TrailMapScreen(
                            title = "Ridge",
                            distanceUnit = unit,
                            map = map,
                            pictures = TrailMapPictures(
                                held = { held.value },
                                load = {
                                    loads += it
                                    ground()
                                }
                            ),
                            following = following.value,
                            position = position,
                            heading = heading,
                            onDismissCue = onDismissCue,
                            elapsedRealtimeMillis = ::elapsedRealtimeMillis,
                            camera = camera
                        )
                    }
                }
            }
        }
    }

    private fun mapNode() = composeRule.onNodeWithTag(WatchTestTags.TRAIL_MAP)

    /** How many of the map's pixels are of [color], to within what the edges of a mark blur. */
    private fun pixelsOf(color: Color): Int {
        val pixels = mapNode().captureToImage().toPixelMap()
        return (0 until pixels.width).sumOf { x -> (0 until pixels.height).count { y -> pixels[x, y] == color } }
    }

    @Test
    fun aTrailWithoutPicturesShowsItsLineOnBlackAndCreditsNobody() {
        show()

        mapNode().assertContentDescriptionEquals("Map of Ridge")
        composeRule.onNodeWithTag(WatchTestTags.MAP_CREDIT).assertDoesNotExist()
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertDoesNotExist()
        assertThat(pixelsOf(Color.Black)).isGreaterThan(0)
        assertThat(pixelsOf(GROUND)).isEqualTo(0)
    }

    @Test
    fun picturesAreDrawnAsTheyArriveWithTheirCredit() {
        show()
        assertThat(loads).isEmpty()

        held.value = map.squares.toSet()
        composeRule.waitForIdle()

        // Only those under the screen are read.
        assertThat(loads).containsExactlyElementsIn(map.overview)
        assertThat(pixelsOf(GROUND)).isGreaterThan(1_000)
        composeRule.onNodeWithTag(WatchTestTags.MAP_CREDIT).assertExists()
        composeRule.onNodeWithContentDescription("© OpenStreetMap, ESA WorldCover").assertExists()
    }

    @Test
    fun theButtonGoesToTheHikerAndADragLooksAround() {
        following.value = reading(isOnTrail = true)
        position.value = hikerAt(46.009)
        held.value = map.squares.toSet()
        show()

        composeRule.onNodeWithTag(WatchTestTags.MAP_ACTION)
            .assertContentDescriptionEquals("Follow your location")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertThat(camera.look).isEqualTo(TrailMapLook.CLOSE_UP)
        assertThat(map.detail).containsAtLeastElementsIn(loads - map.overview.toSet())
        composeRule.onNodeWithTag(WatchTestTags.MAP_ACTION).assertContentDescriptionEquals("Show the whole trail")

        mapNode().performTouchInput {
            down(center)
            moveBy(Offset(-80f, 0f))
            up()
        }
        composeRule.waitForIdle()
        assertThat(camera.look).isEqualTo(TrailMapLook.MOVED)
        composeRule.onNodeWithTag(WatchTestTags.MAP_ACTION).assertContentDescriptionEquals("Follow your location")
    }

    /** From the left edge a drag is the system's: it closes the screen, and must not move the map. */
    @Test
    fun aSwipeFromTheEdgeIsLeftToGoBack() {
        camera.perform(TrailMapAction.ZOOM_IN)
        show()

        mapNode().performTouchInput {
            down(Offset(4f, centerY))
            moveBy(Offset(120f, 0f))
            up()
        }

        composeRule.waitForIdle()
        assertThat(camera.look).isEqualTo(TrailMapLook.CLOSE_UP)
    }

    @Test
    fun talkBackHearsWhatTheMapShowsOfTheHiker() {
        following.value = reading(isOnTrail = null)
        show()
        mapNode().assertContentDescriptionEquals("Map of Ridge\nFinding your location…")
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertTextEquals("Finding your location…")

        following.value = reading(isOnTrail = true)
        position.value = hikerAt(46.005)
        heading.value = 91.0
        composeRule.waitForIdle()
        mapNode().assertContentDescriptionEquals("Map of Ridge\nOn the trail\n1.5 kilometers left\nFacing: east")
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertDoesNotExist()

        following.value = reading(isOnTrail = false)
        position.value = hikerAt(46.005, longitude = 8.002, offTrailMeters = 154.0)
        composeRule.waitForIdle()
        mapNode().assertContentDescriptionEquals(
            "Map of Ridge\nOff the trail\nNearest point of the trail: 154 meters, west\nFacing: east"
        )
        unit = DistanceUnit.IMPERIAL
        composeRule.waitForIdle()
        mapNode().assertContentDescriptionEquals(
            "Map of Ridge\nOff the trail\nNearest point of the trail: 505 feet, west\nFacing: east"
        )
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertTextEquals("Off the trail").assertIsDisplayed()

        following.value = reading(isOnTrail = true, hasReachedEnd = true)
        composeRule.waitForIdle()
        mapNode().assertContentDescriptionEquals("Map of Ridge\nYou reached the end of the trail.")
    }

    @Test
    fun aJunctionAheadIsWarnedOfOverTheMap() {
        val cue = JunctionCue(junctionIndex = 0, JunctionManeuver.KEEP_LEFT, 140.0)
        following.value = reading(isOnTrail = false).copy(cue = ShownJunctionCue(id = 1, cue = cue))
        show()

        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE).assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "fr-w192dp-h192dp-round-watch-xhdpi")
    fun aLongJunctionNoticeAndFollowLocationCanBeTappedSeparately() {
        val cue = JunctionCue(junctionIndex = 0, JunctionManeuver.SHARP_RIGHT, 140.0)
        following.value = reading(isOnTrail = true).copy(cue = ShownJunctionCue(id = 1, cue = cue))
        position.value = hikerAt(46.009)
        val dismissed = mutableListOf<Int>()
        show(fontScale = 1.24f) { dismissed += it }

        val notice = composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val action = composeRule.onNodeWithTag(WatchTestTags.MAP_ACTION)
            .assertContentDescriptionEquals("Suivre votre position")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        action.performTouchInput { click(center) }
        composeRule.waitForIdle()
        assertThat(camera.look).isEqualTo(TrailMapLook.CLOSE_UP)
        assertThat(dismissed).isEmpty()
        assertThat(notice.fetchSemanticsNode().boundsInRoot.bottom)
            .isAtMost(action.fetchSemanticsNode().boundsInRoot.top)

        val words = composeRule.onNodeWithText("tournez fortement à droite", substring = true, useUnmergedTree = true)
        assertThat(layoutOf(words).hasVisualOverflow).isFalse()
        notice.performTouchInput { click(center) }
        composeRule.waitForIdle()
        assertThat(dismissed).containsExactly(1)
        assertThat(camera.look).isEqualTo(TrailMapLook.CLOSE_UP)
    }

    /** With the wrist down only black, thin lines, and the hiker moving once a minute. */
    @Test
    fun ambientDrawsNoGroundAndMovesTheHikerOnlyAtItsTick() {
        following.value = reading(isOnTrail = true)
        position.value = hikerAt(46.002)
        held.value = map.squares.toSet()
        show()
        composeRule.waitForIdle()
        val litGround = pixelsOf(GROUND)

        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        assertThat(litGround).isGreaterThan(0)
        assertThat(pixelsOf(GROUND)).isEqualTo(0)
        composeRule.onNodeWithTag(WatchTestTags.MAP_ACTION).assertDoesNotExist()
        composeRule.onNodeWithTag(WatchTestTags.MAP_CREDIT).assertDoesNotExist()
        val before = mapNode().captureToImage().toPixelMap()

        position.value = hikerAt(46.016)
        composeRule.waitForIdle()
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isEqualTo(before.buffer)

        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isNotEqualTo(before.buffer)
    }

    /** Color says nothing there, and only the tick may light the screen again. */
    @Test
    fun withTheWristDownALostHikerIsMarkedAsLostFromTheNextTickAndNoBrighter() {
        following.value = reading(isOnTrail = true)
        position.value = hikerAt(46.009)
        show()
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        val fresh = mapNode().captureToImage().toPixelMap()
        fun lit(pixels: PixelMap) = pixels.buffer.count { Color(it).luminance() > 0f }

        composeRule.mainClock.advanceTimeBy(31_000)
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isEqualTo(fresh.buffer)

        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        val lost = mapNode().captureToImage().toPixelMap()
        assertThat(lost.buffer).isNotEqualTo(fresh.buffer)
        assertThat(lit(lost)).isAtMost(lit(fresh))

        position.value = hikerAt(46.009)
        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isEqualTo(fresh.buffer)
    }

    @Test
    fun aHikerWhoseSignalIsLostIsDrawnGrayAfterHalfAMinute() {
        composeRule.mainClock.autoAdvance = false
        following.value = reading(isOnTrail = true)
        position.value = hikerAt(46.009)
        show()
        composeRule.mainClock.advanceTimeByFrame()
        val fresh = mapNode().captureToImage().toPixelMap().buffer

        composeRule.mainClock.advanceTimeBy(29_000)
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isEqualTo(fresh)
        composeRule.mainClock.advanceTimeBy(2_000)
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isNotEqualTo(fresh)
        // TalkBack is not told of the old place as if it were the hiker's now.
        mapNode().assertContentDescriptionEquals("Map of Ridge\nFinding your location…")

        position.value = hikerAt(46.009)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(100)
        assertThat(mapNode().captureToImage().toPixelMap().buffer).isEqualTo(fresh)
        mapNode().assertContentDescriptionEquals("Map of Ridge\nOn the trail\n1.5 kilometers left")
    }

    /** What the old position said goes with it, and so does a turn that has been behind the hiker since. */
    @Test
    fun aLostSignalIsSaidOverTheMapInPlaceOfWhatTheLastFixSaid() {
        val cue = JunctionCue(junctionIndex = 0, JunctionManeuver.KEEP_LEFT, 140.0)
        following.value = reading(isOnTrail = false).copy(cue = ShownJunctionCue(id = 1, cue = cue))
        position.value = hikerAt(46.009, longitude = 8.002, offTrailMeters = 154.0)
        show()
        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE).assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(31_000)
        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE).assertDoesNotExist()
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertTextEquals("Finding your location…")

        following.value = reading(isOnTrail = false)
        position.value = hikerAt(46.009, longitude = 8.002, offTrailMeters = 154.0)
        composeRule.onNodeWithTag(WatchTestTags.MAP_STATUS).assertTextEquals("Off the trail")
    }

    private companion object {
        const val STARTED = 5_000_000L
        val GROUND = Color(0xFF204030)
    }
}
