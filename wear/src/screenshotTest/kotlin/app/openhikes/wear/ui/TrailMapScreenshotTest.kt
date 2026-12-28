package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientModeManager
import androidx.wear.compose.foundation.LocalAmbientModeManager
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.WatchScreenPreviews
import app.openhikes.wear.WatchScreenshotFixtures
import app.openhikes.wear.WatchScreenshotHost
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.awaitCancellation

/** A kept trail's map as it opens: the whole trail, with a stretch crossed in a pause. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailMapWholeTrailPreview() {
    MapPreview(look = TrailMapLook.WHOLE_TRAIL, following = null, position = null)
}

/** The longest turn notice and Follow your location must both fit. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailMapJunctionPreview() {
    val cue = JunctionCue(junctionIndex = 0, JunctionManeuver.SHARP_RIGHT, 140.0)
    MapPreview(
        look = TrailMapLook.WHOLE_TRAIL,
        following = WatchScreenshotFixtures.following(MAP_TRAIL, ShownJunctionCue(id = 1, cue = cue)),
        position = hiker(longitude = 12.81, offTrailMeters = 0.0)
    )
}

/** Close up on a hiker who has left the trail, with the way back to it. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailMapOffTrailPreview() {
    val following = WatchScreenshotFixtures.following(MAP_TRAIL)
    MapPreview(
        look = TrailMapLook.CLOSE_UP,
        following = following.copy(reading = following.reading.copy(isOnTrail = false)),
        position = hiker(longitude = 12.8112, offTrailMeters = 90.0)
    )
}

/** No fix for a minute: the hiker is gray, faces nowhere, and is being found again. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailMapLocationLostPreview() {
    MapPreview(
        look = TrailMapLook.CLOSE_UP,
        following = WatchScreenshotFixtures.following(MAP_TRAIL),
        position = hiker(longitude = 12.81, offTrailMeters = 0.0, secondsAgo = 60)
    )
}

/** The wrist down on the trail: thin lines on black, and nothing to tap. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailMapAmbientPreview() {
    AmbientMapPreview(secondsAgo = 0)
}

/** The same place a minute after the last fix: where the hiker was, no longer where they are. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailMapAmbientLocationLostPreview() {
    AmbientMapPreview(secondsAgo = 60)
}

@Composable
private fun AmbientMapPreview(secondsAgo: Int) {
    CompositionLocalProvider(LocalAmbientModeManager provides WristDown) {
        MapPreview(
            look = TrailMapLook.WHOLE_TRAIL,
            following = WatchScreenshotFixtures.following(MAP_TRAIL),
            position = hiker(longitude = 12.81, offTrailMeters = 0.0, secondsAgo = secondsAgo)
        )
    }
}

@Composable
private fun MapPreview(look: TrailMapLook, following: TrailFollowState?, position: WatchFollowPosition?) {
    val map = WatchTrailMap(MAP_TRAIL)
    WatchScreenshotHost {
        TrailMapScreen(
            title = MAP_TRAIL.title,
            distanceUnit = DistanceUnit.METRIC,
            map = map,
            pictures = TrailMapPictures(held = { map.squares.toSet() }, load = ::ground),
            following = following,
            position = remember { mutableStateOf(position) },
            heading = remember { mutableStateOf(if (position == null) null else 270.0) },
            onDismissCue = {},
            elapsedRealtimeMillis = WatchScreenshotFixtures::elapsedRealtimeMillis,
            camera = remember { TrailMapCamera(map, look) }
        )
    }
}

private fun hiker(longitude: Double, offTrailMeters: Double, secondsAgo: Int = 0) = WatchScreenshotFixtures.hiker(
    at = GeoCoordinate(47.721, longitude),
    secondsAgo = secondsAgo,
    nearestOnTrail = GeoCoordinate(47.721, 12.81),
    offTrailMeters = offTrailMeters
)

/** A map picture's stand-in: woods with a meadow, all level edges and nothing see-through. */
private fun ground(square: TileAddress): ImageBitmap {
    val side = WatchTrailMap.PICTURE_PIXELS
    val picture = ImageBitmap(side, side)
    val canvas = Canvas(picture)
    fun fill(left: Int, top: Int, right: Int, bottom: Int, color: Long) = canvas.drawRect(
        left.toFloat(),
        top.toFloat(),
        right.toFloat(),
        bottom.toFloat(),
        Paint().apply { this.color = Color(color) }
    )
    fill(0, 0, side, side, if ((square.x + square.y) % 2 == 0) WOODS else WOODS_BESIDE)
    fill(side / 4, side / 4, side / 2, side / 2, MEADOW)
    return picture
}

/** Legs due north, south, east, and west, so that the line's edges are level too. */
private val MAP_TRAIL = WatchTrail(
    hikeId = "thumsee-loop",
    title = "Thumsee Loop",
    points = listOf(
        GeoCoordinate(47.715, 12.81),
        GeoCoordinate(47.725, 12.81),
        GeoCoordinate(47.725, 12.825),
        GeoCoordinate(47.719, 12.825),
        GeoCoordinate(47.719, 12.832),
        GeoCoordinate(47.713, 12.832)
    ),
    pauseIndices = listOf(3),
    junctions = emptyList(),
    lengthMeters = 4_830.0,
    toleranceMeters = 2.0,
    sentAtEpochMillis = 1L
)

private object WristDown : AmbientModeManager {
    override val currentAmbientMode: AmbientMode =
        AmbientMode.Ambient(isBurnInProtectionRequired = false, isLowBitAmbientSupported = false)

    override suspend fun withAmbientTick(block: () -> Unit): Nothing = awaitCancellation()
}

private const val WOODS = 0xFF18261C
private const val WOODS_BESIDE = 0xFF1B2A20
private const val MEADOW = 0xFF26352A
