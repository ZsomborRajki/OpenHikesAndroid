package app.openhikes.core.ui.components

import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalView
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Gives keyboard focus, and TalkBack's place, back to a control that opened something in place of
 * the screen it is on, once that closes: a photo tile that opened the full-screen viewer, or a row
 * whose card took the place of its list.
 *
 * The control leaves composition while the other screen covers it, and its focus goes with it, so
 * without this a hiker on a keyboard, a D-pad or TalkBack would start again from the top of the
 * screen. Whether the control had focus as it opened the other screen is saved, so the control
 * takes focus back when it is composed again, and only then. A control opened by touch leaves focus
 * where it was.
 *
 * TalkBack has no focus an app can ask for, but it follows the keyboard's. So while it explores by
 * touch, a row of a list counts as focused when it is opened, and takes the keyboard's focus as it
 * comes back, which a control that is only clicked otherwise refuses on a touch screen. A single
 * control does not: what covers it covers the whole screen, and when that closes TalkBack chooses
 * its place itself, whatever has the keyboard's focus.
 *
 * Put [modifier] before the control's own focusable or clickable modifier, and call [opening] from
 * its click.
 */
@Stable
class FocusReturn internal constructor(
    private val key: String,
    private val opened: FocusReturnKey,
    private val leadsTalkBack: Boolean,
    private val view: View
) {
    private val requester = FocusRequester()
    private val viewport = BringIntoViewRequester()
    private var focused = false
    private var takesFocusOnTouchScreen = false
    private val isTalkBackLed get() = leadsTalkBack && view.isExploredByTouch()

    /** Follows the control's focus, and takes it back after the other screen closes. */
    val modifier: Modifier = Modifier
        .bringIntoViewRequester(viewport)
        .focusRequester(requester)
        .focusProperties { if (takesFocusOnTouchScreen) canFocus = true }
        .onFocusChanged { state ->
            focused = state.isFocused
            if (!focused) takesFocusOnTouchScreen = false
        }

    /** The control is opening the other screen. */
    fun opening() {
        opened.value = key.takeIf { focused || isTalkBackLed }
    }

    internal suspend fun restore() {
        if (opened.value != key) return
        opened.value = null
        if (isTalkBackLed) {
            // TalkBack is told of a focus that moves to a control it knows of, not of a control
            // that comes with it. It learns of those on screen in a message Compose has queued.
            viewport.bringIntoView()
            view.awaitQueuedMessages()
            takesFocusOnTouchScreen = true
        }
        if (!requester.requestFocus()) takesFocusOnTouchScreen = false
    }
}

private fun View.isExploredByTouch(): Boolean =
    context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

private suspend fun View.awaitQueuedMessages() = suspendCancellableCoroutine { continuation ->
    val message = Runnable { continuation.resume(Unit) }
    post(message)
    continuation.invokeOnCancellation { removeCallbacks(message) }
}

/** Which control focus goes back to, saved with the screen it is remembered on. */
@Stable
class FocusReturnKey internal constructor(state: MutableState<String?>) {
    internal var value by state

    /** Focus goes back to no control. */
    fun clear() {
        value = null
    }
}

@Composable
fun rememberFocusReturnKey(): FocusReturnKey {
    val state = rememberSaveable { mutableStateOf<String?>(null) }
    return remember(state) { FocusReturnKey(state) }
}

/** A [FocusReturn] for one control, saved with the screen it is on. */
@Composable
fun rememberFocusReturn(): FocusReturn =
    rememberFocusReturn(SINGLE_CONTROL, rememberFocusReturnKey(), leadsTalkBack = false)

/**
 * A [FocusReturn] for the row [key] of a list that leaves composition, saved state and all, while
 * something it opened is shown. Remember [opened] above the list, one for all of its rows, and clear
 * it when the row that was opened is no longer listed as the list comes back.
 */
@Composable
fun rememberRowFocusReturn(key: String, opened: FocusReturnKey): FocusReturn =
    rememberFocusReturn(key, opened, leadsTalkBack = true)

@Composable
private fun rememberFocusReturn(key: String, opened: FocusReturnKey, leadsTalkBack: Boolean): FocusReturn {
    val view = LocalView.current
    val focusReturn = remember(key, opened, view) { FocusReturn(key, opened, leadsTalkBack, view) }
    LaunchedEffect(focusReturn) { focusReturn.restore() }
    return focusReturn
}

private const val SINGLE_CONTROL = "control"
