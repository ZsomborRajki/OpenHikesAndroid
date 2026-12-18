package app.openhikes.core.ui.photo

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Page Up and Page Down turn the page, and Escape closes the viewer, wherever focus is in it.
 * Returns whether [event] was one of them.
 */
internal fun handleViewerKey(event: KeyEvent, turnBy: (Int) -> Unit, onClose: () -> Unit): Boolean {
    val action: (() -> Unit)? = when (event.key) {
        Key.PageUp -> { -> turnBy(-1) }
        Key.PageDown -> { -> turnBy(1) }
        Key.Escape -> onClose
        else -> null
    }
    return action.runOnKeyDown(event)
}

/**
 * The arrow keys turn the page while the photo has focus, the way they point in the reading
 * direction, as they do in the iOS app. On the bars they move focus between the buttons as usual.
 * Returns whether [event] was one of them.
 */
internal fun handlePhotoKey(event: KeyEvent, rightToLeft: Boolean, turnBy: (Int) -> Unit): Boolean {
    val forward = if (rightToLeft) -1 else 1
    val action: (() -> Unit)? = when (event.key) {
        Key.DirectionRight -> { -> turnBy(forward) }
        Key.DirectionLeft -> { -> turnBy(-forward) }
        else -> null
    }
    return action.runOnKeyDown(event)
}

/** Runs on the key going down, and takes its release too, so neither moves focus. */
private fun (() -> Unit)?.runOnKeyDown(event: KeyEvent): Boolean {
    if (this != null && event.type == KeyEventType.KeyDown) invoke()
    return this != null
}
