package app.openhikes.wear.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import app.openhikes.core.model.WatchMapPlacement
import app.openhikes.core.model.WatchMapPoint
import app.openhikes.core.model.WatchMapWindow
import app.openhikes.core.model.WatchTrailMap

/** What a trail's map shows. */
internal enum class TrailMapLook {
    /** All of the trail. */
    WHOLE_TRAIL,

    /** Close up on the hiker, moving with them; on the trail's start while nobody follows it. */
    CLOSE_UP,

    /** Close up on where the hiker dragged the map to. */
    MOVED
}

/** What the map's one button does next. */
internal enum class TrailMapAction {
    FOLLOW_LOCATION,
    ZOOM_IN,
    SHOW_WHOLE_TRAIL
}

/**
 * What a trail's map shows and how its button and a drag change it. It opens on the whole trail, as
 * on the Apple Watch: where the trail goes comes before where the hiker is on it.
 */
@Stable
internal class TrailMapCamera(
    private val map: WatchTrailMap,
    look: TrailMapLook = TrailMapLook.WHOLE_TRAIL,
    movedTo: WatchMapPoint? = null
) {
    var look: TrailMapLook by mutableStateOf(look)
        private set
    private var movedTo: WatchMapPoint? by mutableStateOf(movedTo)

    fun window(hiker: WatchMapPoint?): WatchMapWindow = when (look) {
        TrailMapLook.WHOLE_TRAIL -> map.overviewWindow
        TrailMapLook.CLOSE_UP -> closeUp(hiker)
        TrailMapLook.MOVED -> closeUp(movedTo ?: hiker)
    }

    /** The pictures under a screen that shows [window] out to [reach] times its radius. */
    fun placements(window: WatchMapWindow, reach: Double): List<WatchMapPlacement> =
        map.placementsIn(window.copy(radius = window.radius * reach), isCloseUp = look != TrailMapLook.WHOLE_TRAIL)

    fun action(hasHiker: Boolean): TrailMapAction = when {
        look == TrailMapLook.CLOSE_UP -> TrailMapAction.SHOW_WHOLE_TRAIL
        hasHiker -> TrailMapAction.FOLLOW_LOCATION
        look == TrailMapLook.WHOLE_TRAIL -> TrailMapAction.ZOOM_IN
        else -> TrailMapAction.SHOW_WHOLE_TRAIL
    }

    fun perform(action: TrailMapAction) {
        movedTo = null
        look = when (action) {
            TrailMapAction.FOLLOW_LOCATION, TrailMapAction.ZOOM_IN -> TrailMapLook.CLOSE_UP
            TrailMapAction.SHOW_WHOLE_TRAIL -> TrailMapLook.WHOLE_TRAIL
        }
    }

    /**
     * The finger moved the ground by [x] and [y], in world units. Close up only, and never past the
     * trail's own surroundings, where there is nothing to see.
     */
    fun drag(hiker: WatchMapPoint?, x: Double, y: Double) {
        if (look == TrailMapLook.WHOLE_TRAIL) return
        val from = window(hiker).center
        val (middle, reach) = map.overviewWindow
        movedTo = WatchMapPoint(
            x = (from.x - x).coerceIn(middle.x - reach, middle.x + reach),
            y = (from.y - y).coerceIn(middle.y - reach, middle.y + reach)
        )
        look = TrailMapLook.MOVED
    }

    private fun closeUp(center: WatchMapPoint?) =
        WatchMapWindow(center ?: map.points.firstOrNull() ?: map.overviewWindow.center, map.closeUpRadius)

    companion object {
        fun saver(map: WatchTrailMap): Saver<TrailMapCamera, Any> = listSaver(
            save = { camera -> listOf(camera.look.name) + camera.movedTo?.let { listOf(it.x, it.y) }.orEmpty() },
            restore = { saved ->
                TrailMapCamera(
                    map = map,
                    look = TrailMapLook.valueOf(saved.first() as String),
                    movedTo = saved.drop(1).takeIf { it.size == 2 }
                        ?.let { (x, y) -> WatchMapPoint(x as Double, y as Double) }
                )
            }
        )
    }
}
