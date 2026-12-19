package app.openhikes.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * Gives keyboard focus back to a control that opened a screen over the whole window, such as a
 * photo tile opening the full-screen viewer, once that screen closes.
 *
 * The screen the control is on leaves composition while the other screen covers it, and its
 * focus goes with it, so without this a hiker on a keyboard or a D-pad would start again from the
 * top of the screen. Whether the control had focus as it opened the other screen is saved with
 * the screen's own state, so the control takes focus back when it is composed again, and only
 * then. A control opened by touch leaves focus where it was.
 *
 * Put [modifier] before the control's own focusable or clickable modifier, and call [opening] from
 * its click.
 */
@Stable
class FocusReturn internal constructor(private val returnsFocus: MutableState<Boolean>) {
    private val requester = FocusRequester()
    private var focused = false

    /** Follows the control's focus, and takes it back after the other screen closes. */
    val modifier: Modifier = Modifier
        .focusRequester(requester)
        .onFocusChanged { state -> focused = state.isFocused }

    /** The control is opening the other screen. */
    fun opening() {
        returnsFocus.value = focused
    }

    internal fun restore() {
        if (!returnsFocus.value) return
        returnsFocus.value = false
        requester.requestFocus()
    }
}

/** A [FocusReturn] for one control, saved with the screen it is on. */
@Composable
fun rememberFocusReturn(): FocusReturn {
    val returnsFocus = rememberSaveable { mutableStateOf(false) }
    val focusReturn = remember(returnsFocus) { FocusReturn(returnsFocus) }
    LaunchedEffect(focusReturn) { focusReturn.restore() }
    return focusReturn
}
