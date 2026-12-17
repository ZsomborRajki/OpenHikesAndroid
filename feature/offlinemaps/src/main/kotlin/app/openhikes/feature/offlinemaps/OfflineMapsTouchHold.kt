package app.openhikes.feature.offlinemaps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** Keeps [fingersDown] true while any finger or button is pressed anywhere on the screen. */
internal fun Modifier.watchFingers(fingersDown: MutableState<Boolean>): Modifier = pointerInput(fingersDown) {
    awaitPointerEventScope {
        while (true) {
            // The initial pass sees every touch before the list or a button takes it, and takes nothing.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            fingersDown.value = event.changes.any { it.pressed }
        }
    }
}

/** [latest], except that while [touched] holds, the value from before the touch stays. */
@Composable
internal fun <T : Any> heldWhileTouched(latest: T, touched: State<Boolean>): T {
    var shown by remember { mutableStateOf(latest) }
    val currentLatest by rememberUpdatedState(latest)
    LaunchedEffect(touched) {
        snapshotFlow { if (touched.value) null else currentLatest }
            .collect { value -> if (value != null) shown = value }
    }
    return shown
}
