package app.openhikes.wear.tile

import android.content.Context
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.tiles.tile
import androidx.wear.tiles.tooling.preview.Preview as TilePreview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import androidx.wear.tooling.preview.devices.WearDevices
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.wear.WatchScreenshotFixtures
import app.openhikes.wear.WatchTilePreviews
import app.openhikes.wear.record.WatchRecordingState
import com.android.tools.screenshot.PreviewTest

/*
 * The tile is ProtoLayout, so these are tile previews, not composables: the screenshot engine
 * renders each through the tiles tooling's renderer, as Android Studio's tile preview does.
 */

@PreviewTest
@WatchTilePreviews
fun phoneRecordingTileRecordingPreview(context: Context): TilePreviewData =
    phoneRecordingTilePreview(context, WatchScreenshotFixtures.phoneHike(WatchPhoneRecordingState.RECORDING))

@PreviewTest
@WatchTilePreviews
fun phoneRecordingTilePausedPreview(context: Context): TilePreviewData =
    phoneRecordingTilePreview(context, WatchScreenshotFixtures.phoneHike(WatchPhoneRecordingState.PAUSED))

@PreviewTest
@WatchTilePreviews
fun phoneRecordingTileOutOfReachPreview(context: Context): TilePreviewData =
    phoneRecordingTilePreview(context, WatchScreenshotFixtures.phoneOutOfReach)

@PreviewTest
@WatchTilePreviews
fun watchRecordingTileRecordingPreview(context: Context): TilePreviewData =
    watchRecordingTilePreview(context, WatchScreenshotFixtures.watchWalk())

@PreviewTest
@WatchTilePreviews
fun watchRecordingTilePausedPreview(context: Context): TilePreviewData =
    watchRecordingTilePreview(context, WatchScreenshotFixtures.watchWalk(isPaused = true))

@PreviewTest
@WatchTilePreviews
fun watchRecordingTileAutoPausedPreview(context: Context): TilePreviewData =
    watchRecordingTilePreview(context, WatchScreenshotFixtures.watchWalk(isPaused = true).copy(isAutoPaused = true))

/**
 * The longest name the tile shows on a small watch at the default font size, by its estimate
 * (`TileDetailLine`): the whole line in two lines.
 */
@PreviewTest
@TilePreview(name = "Small Round", device = WearDevices.SMALL_ROUND)
fun watchRecordingTileNameJustFitsPreview(context: Context): TilePreviewData = watchRecordingTilePreview(
    context,
    WatchScreenshotFixtures.watchWalk(trailName = WatchScreenshotFixtures.LONGEST_TILE_NAME)
)

/**
 * One letter more, and the tile shows the distance alone. The renderer would still have fitted the
 * name in two lines, here and in every face the estimate was measured in, with room to spare: the
 * estimate leaves it out because it allows for a watch's font wider than these.
 */
@PreviewTest
@TilePreview(name = "Small Round", device = WearDevices.SMALL_ROUND)
fun watchRecordingTileNameJustDoesNotFitPreview(context: Context): TilePreviewData = watchRecordingTilePreview(
    context,
    WatchScreenshotFixtures.watchWalk(trailName = WatchScreenshotFixtures.LONGEST_TILE_NAME + "s")
)

@PreviewTest
@WatchTilePreviews
fun watchInterruptedTilePreview(context: Context): TilePreviewData = TilePreviewData { request ->
    val content = PhoneRecordingTileContent.waitingOnHiker(
        resources = context.resources,
        watch = WatchRecordingState.Interrupted(
            distanceMeters = 5_230.0,
            stoppedAtEpochMillis = WatchScreenshotFixtures.NOW_EPOCH_MILLIS
        ),
        distanceUnit = DistanceUnit.METRIC
    )
    val layout = materialScope(context, request.deviceConfiguration, defaultColorScheme = PineTileColorScheme) {
        phoneRecordingTileLayout(content = content, openApp = clickable(id = "open"), primary = null)
    }
    tile(timeline = Timeline.fromLayoutElement(layout))
}

/**
 * The tile as [PhoneRecordingTileService] builds it for [state], in the service's Material 3 scope:
 * dynamic colors allowed, which a preview has none of, so it shows the pine palette.
 */
private fun phoneRecordingTilePreview(context: Context, state: WatchPhoneLinkState) = TilePreviewData { request ->
    val content = PhoneRecordingTileContent.from(
        resources = context.resources,
        state = state,
        distanceUnit = DistanceUnit.METRIC,
        nowMonotonicMillis = WatchScreenshotFixtures.NOW_MONOTONIC_MILLIS
    )
    val layout = materialScope(context, request.deviceConfiguration, defaultColorScheme = PineTileColorScheme) {
        phoneRecordingTileLayout(
            content = content,
            openApp = clickable(id = "open"),
            primary = content.primaryAction?.let { clickable(id = "primary") }
        )
    }
    tile(timeline = Timeline.fromLayoutElement(layout))
}

/** The tile showing the watch's own walk, which outranks anything the phone records. */
private fun watchRecordingTilePreview(context: Context, walk: WatchRecordingState.Active) = TilePreviewData { request ->
    val content = PhoneRecordingTileContent.fromWatch(
        resources = context.resources,
        active = walk,
        distanceUnit = DistanceUnit.METRIC,
        nowEpochMillis = WatchScreenshotFixtures.NOW_EPOCH_MILLIS
    )
    val layout = materialScope(context, request.deviceConfiguration, defaultColorScheme = PineTileColorScheme) {
        phoneRecordingTileLayout(
            content = content,
            openApp = clickable(id = "open"),
            primary = content.primaryAction?.let { clickable(id = "primary") }
        )
    }
    tile(timeline = Timeline.fromLayoutElement(layout))
}
