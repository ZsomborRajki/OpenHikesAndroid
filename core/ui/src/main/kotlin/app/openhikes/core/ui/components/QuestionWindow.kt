package app.openhikes.core.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * A question or card the hiker has to answer or close before going on (the name asked for after
 * Stop, the Trail Maker's trail name, stop search and the warning a save stops with), shown in a
 * dialog window of its own over the whole app: the map, its chrome and the sheet or side panel
 * alike.
 *
 * Why a window and not a scrim and card drawn in the screen, as these once were (#393): a card
 * drawn in the screen shares the screen's window and its one focus system, so a hardware
 * keyboard, Tab or the arrow keys moved focus out of it to the map chrome behind, and a typed
 * space then pressed whatever it reached (in the sighting, a weather badge the map had then). That
 * scrim covered only the sheet or side panel it was drawn in, never the map beside it, and nothing drawn in a
 * sheet entry can hide the shell's chrome from TalkBack or Switch Access. A dialog window holds
 * keyboard focus while it is up, so a key it does not use goes nowhere, focus moves only among
 * its own controls, and the platform keeps accessibility services in it.
 *
 * What the in-screen version gave survives the window. The question's state is the caller's (a
 * view model's), so it outlasts rotation, unfolding and a resize from sheet to side panel, and
 * the window comes back with what was typed in it. Back, predictive back included, calls
 * [onDismissRequest], and so does a tap anywhere outside [content], as a tap on the old scrim did,
 * while a tap on [content] itself does nothing. That tap is caught here rather than left to the
 * platform: the window spans the app with [margin] around [content] at [contentAlignment], since a
 * window sized to its content by the platform's default width keeps re-measuring a card whose
 * buttons wrap to its width. The window keeps out of the system bars and moves above the keyboard.
 *
 * [focusOnOpen], when given, is focused as the window opens, so a name field takes typed text
 * without a tap first. The window is a Compose root of its own, so its test tags are exposed as
 * resource ids here as the shell's are, for the minified release journey.
 */
@Composable
fun QuestionWindow(
    onDismissRequest: () -> Unit,
    margin: PaddingValues,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.Center,
    focusOnOpen: FocusRequester? = null,
    content: @Composable () -> Unit
) {
    val dismiss by rememberUpdatedState(onDismissRequest)
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .semantics { testTagsAsResourceId = true }
                // Not clickable: the scrim is no control for focus or a screen reader to land on.
                .pointerInput(Unit) { detectTapGestures { dismiss() } }
                .padding(margin),
            contentAlignment = contentAlignment
        ) {
            // A tap that lands on the card is used up here, so it never reaches the scrim's.
            Box(modifier = Modifier.pointerInput(Unit) { detectTapGestures { } }) {
                content()
            }
        }
        if (focusOnOpen != null) {
            // Inside the window's own composition, where the control it focuses is attached.
            LaunchedEffect(focusOnOpen) { focusOnOpen.requestFocus() }
        }
    }
}
