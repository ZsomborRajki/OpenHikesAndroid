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
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.time.Duration.Companion.minutes

/**
 * The tile beside the watch face: the hike this watch records, or else the one the phone records,
 * with Pause or Resume, or a walk of the watch's that waits on the hiker ([PhoneRecordingTileContent]
 * says which).
 *
 * A tap on the button arrives as the next tile request; [TileClickTokens] turns it into one press,
 * on the walk it was drawn for: a press drawn for the watch's walk acts on that walk only.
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
    lateinit var recorder: WatchRecorder

    @Inject
    lateinit var units: WatchDistanceUnitSource

    @Inject
    lateinit var clock: HikeClock

    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val clicked = requestParams.currentState.lastClickableId
        val press = clickTokens.consume(clicked)
        when {
            press != null && press.recordingToken?.startsWith(WATCH_TOKEN_PREFIX) == true ->
                pressWatch(press.action, press.recordingToken.removePrefix(WATCH_TOKEN_PREFIX))
            press != null -> repository.press(press.action, press.recordingToken)
            // Drawn by an earlier process: what the button meant is gone, so the tile says so and
            // redraws with buttons for what the phone is doing now.
            clickTokens.isUnmatchedPress(clicked) -> repository.staleTap()
        }
        repository.requestReadingIfQuiet()
        // In a process just started for the tile, the journal the last one left is read first, so
        // a walk interrupted when the app died shows here rather than nothing.
        recorder.load().join()
        // Nor is a hike shown in the wrong unit first: the tile is drawn once for each ask.
        val distanceUnit = units.settled()
        val content = PhoneRecordingTileContent.from(
            resources = resources,
            watch = recorder.state.value,
            state = repository.state.value,
            distanceUnit = distanceUnit,
            nowMonotonicMillis = clock.monotonicMillis(),
            nowEpochMillis = clock.nowEpochMillis()
        )
        val primary = content.primaryAction?.let { action ->
            val token = content.watchWalkId?.let { WATCH_TOKEN_PREFIX + it } ?: repository.currentRecordingToken()
            clickable(action = loadAction(), id = clickTokens.issue(action, token))
        }
        val layout = phoneRecordingTileLayout(
            content = content,
            openApp = openApp(
                if (content.opensWatchWalk) MainActivity.EXTRA_OPEN_RECORD else MainActivity.EXTRA_OPEN_PHONE
            ),
            primary = primary
        )
        return tile(
            timeline = Timeline.fromLayoutElement(layout),
            freshness = if (content.isClockRunning) 1.minutes else null
        )
    }

    /**
     * A press drawn for the watch's walk [walkId]: nothing once that walk is no longer recording.
     * Waits for the journal to take it, so the tile drawn next shows the walk as it now is.
     */
    private suspend fun pressWatch(action: WatchRecordingAction, walkId: String) {
        val active = recorder.state.value as? WatchRecordingState.Active
        if (active?.walkId != walkId) return
        when (action) {
            WatchRecordingAction.PAUSE -> recorder.pause().join()
            // Location ended, the service is gone, or the storage is full: that is for the app, so a
            // Resume drawn before does nothing.
            WatchRecordingAction.RESUME -> if (!active.resumesInApp) recorder.resume().join()
            // Stop asks first, in the app; the tile never offers it.
            WatchRecordingAction.STOP -> Unit
        }
    }

    /** Opens the app on the screen [extra] asks for: the watch's walk or the phone's hike. */
    private fun openApp(extra: String): Clickable = clickable(
        action = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .addKeyToExtraMapping(
                        extra,
                        ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build()
                    )
                    .build()
            )
            .build(),
        id = OPEN_APP_ID
    )

    private companion object {
        const val OPEN_APP_ID = "open"
        const val WATCH_TOKEN_PREFIX = "watch:"
    }
}
