package app.openhikes.core.ui.components

import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.first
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
    private val view: View,
    private val inputMode: InputModeManager
) {
    private val requester = FocusRequester()
    private var focused = false
    private var isVisible by mutableStateOf(false)
    private var takesFocusOnTouchScreen = false
        set(value) {
            if (field != value) opened.isFocusForTalkBack = value
            field = value
        }
    private val isTalkBackLed get() = leadsTalkBack && view.isExploredByTouch()

    /** Follows the control's focus, and takes it back after the other screen closes. */
    val modifier: Modifier = Modifier
        .onGloballyPositioned { isVisible = !it.boundsInWindow().isEmpty }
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
        if (isTalkBackLed) {
            // At the sheet’s peek the list can be composed with no height. Keep the return pending
            // until the row is visible, even if it leaves composition while the sheet is down.
            snapshotFlow { isVisible || opened.value != key }.first { it }
            // TalkBack is told of a focus that moves to a control it knows of, not of a control
            // that comes with it. It learns of those on screen in a message Compose has queued.
            view.awaitQueuedMessages()
            if (opened.value != key) return
            takesFocusOnTouchScreen = inputMode.inputMode == InputMode.Touch
        }
        opened.value = null
        if (!requester.requestFocus()) takesFocusOnTouchScreen = false
    }

    internal fun onGone() {
        takesFocusOnTouchScreen = false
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

    /** A row has focus on a touch screen, where it takes none by itself, for TalkBack to follow it there. */
    internal var isFocusForTalkBack = false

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
 *
 * The list has all of that row in view by the time it is first drawn. TalkBack is not told of focus
 * on a row it cannot see, and a row that is out of view or cut off scrolls into it as it takes focus,
 * which a sheet the list is in would take for the hiker's scrolling and rise. Put the list in a
 * [RowFocusReturnList] for the same reason.
 */
@Composable
fun rememberRowFocusReturn(key: String, opened: FocusReturnKey): FocusReturn =
    rememberFocusReturn(key, opened, leadsTalkBack = true)

@Composable
private fun rememberFocusReturn(key: String, opened: FocusReturnKey, leadsTalkBack: Boolean): FocusReturn {
    val view = LocalView.current
    val inputMode = LocalInputModeManager.current
    val focusReturn = remember(key, opened, view, inputMode) {
        FocusReturn(key, opened, leadsTalkBack, view, inputMode)
    }
    LaunchedEffect(focusReturn) { focusReturn.restore() }
    DisposableEffect(focusReturn) { onDispose { focusReturn.onGone() } }
    return focusReturn
}

/**
 * Holds the list whose rows give focus back through [opened].
 *
 * A list scrolls to keep what has focus in view as it gets shorter, and a sheet the list is in takes
 * that for the hiker's scrolling and rises. A row that has focus only so that TalkBack went there
 * would keep the hiker from ever lowering the sheet past it, so the list lets that row go out of
 * view. TalkBack scrolls to what it reads by itself. Focus from a keyboard is followed as anywhere.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowFocusReturnList(opened: FocusReturnKey, content: @Composable () -> Unit) {
    val platformSpec = LocalBringIntoViewSpec.current
    val spec = remember(opened, platformSpec) { RowFocusReturnSpec(opened, platformSpec) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

private class RowFocusReturnSpec(private val opened: FocusReturnKey, private val platformSpec: BringIntoViewSpec) :
    BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (opened.isFocusForTalkBack) 0f else platformSpec.calculateScrollDistance(offset, size, containerSize)
}

private const val SINGLE_CONTROL = "control"
