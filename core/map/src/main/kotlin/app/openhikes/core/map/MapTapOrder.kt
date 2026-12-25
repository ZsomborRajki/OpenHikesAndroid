package app.openhikes.core.map

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * MapLibre holds a tap for a possible double tap. Once a marker has answered, ignore any older
 * map tap that arrives late. Android stamps both touches in uptime, even when the main thread
 * handles them much later. Keyboard and accessibility actions have no touch to time.
 */
class MapTapOrder(private val uptimeMillis: () -> Long = SystemClock::uptimeMillis) {
    private var lastMarkerTap = 0L
    internal var touchUp: Long? = null

    fun onMarkerTapped() {
        lastMarkerTap = maxOf(lastMarkerTap, touchUp ?: uptimeMillis())
    }

    internal fun isOvertaken(mapTappedAt: Long): Boolean = mapTappedAt < lastMarkerTap
}

internal val LocalMapTapOrder = staticCompositionLocalOf<MapTapOrder?> { null }

/** Observe the up event while the marker handles it. Canceled touches and pans never count as taps. */
internal fun Modifier.observeMarkerTouches(order: MapTapOrder): Modifier = pointerInput(order) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            order.touchUp = event.changes.firstOrNull { it.changedToUpIgnoreConsumed() }?.uptimeMillis
            try {
                awaitPointerEvent(PointerEventPass.Final)
            } finally {
                order.touchUp = null
            }
        }
    }
}

@Composable
internal fun markerClick(onClick: () -> Unit): () -> Unit {
    val order = LocalMapTapOrder.current
    return {
        order?.onMarkerTapped()
        onClick()
    }
}
