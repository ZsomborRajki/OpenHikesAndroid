package app.openhikes.wear.tile

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tile
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.time.Duration.Companion.minutes

/**
 * The tile beside the watch face: the hike the phone is recording, with Pause or Resume.
 *
 * A tap on the button arrives as the next tile request; [TileClickTokens] turns it into one press.
 * Every request also asks the phone for its reading when the last ask is a minute old, which opens
 * the phone's watching lease for a glance at the tile. While the clock runs, the tile asks to be
 * redrawn each minute, which is all its minute-precision clock needs. It takes the watch's dynamic
 * colors, or the app's pine palette ([PineTileColorScheme]) on a watch without them.
 */
@AndroidEntryPoint
class PhoneRecordingTileService :
    Material3TileService(
        // Every argument is passed, null being the service's own scope: a call that leaves one to
        // its default goes through a constructor Hilt's generated base class does not have, and the
        // system fails to create the tile (NoSuchMethodError; PhoneRecordingTileServiceTest).
        allowDynamicTheme = true,
        defaultColorScheme = PineTileColorScheme,
        serviceScope = null
    ) {
    @Inject
    lateinit var repository: PhoneRecordingRepository

    @Inject
    lateinit var clickTokens: TileClickTokens

    @Inject
    lateinit var clock: OpenHikesClock

    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val clicked = requestParams.currentState.lastClickableId
        val press = clickTokens.consume(clicked)
        when {
            press != null -> repository.press(press.action, press.recordingToken)
            // Drawn by an earlier process: what the button meant is gone, so the tile says so and
            // redraws with buttons for what the phone is doing now.
            clickTokens.isUnmatchedPress(clicked) -> repository.staleTap()
        }
        repository.requestReadingIfQuiet()
        val content = PhoneRecordingTileContent.from(resources, repository.state.value, clock.monotonicMillis())
        val primary = content.primaryAction?.let { action ->
            clickable(action = loadAction(), id = clickTokens.issue(action, repository.currentRecordingToken()))
        }
        val layout = phoneRecordingTileLayout(content = content, openApp = openApp(), primary = primary)
        return tile(
            timeline = Timeline.fromLayoutElement(layout),
            freshness = if (content.isClockRunning) 1.minutes else null
        )
    }

    private fun openApp(): Clickable = clickable(
        action = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .addKeyToExtraMapping(
                        MainActivity.EXTRA_OPEN_PHONE,
                        ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build()
                    )
                    .build()
            )
            .build(),
        id = OPEN_APP_ID
    )

    private companion object {
        const val OPEN_APP_ID = "open"
    }
}
