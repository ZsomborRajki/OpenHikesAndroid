package app.openhikes.feature.trailmaker

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.drop

/**
 * The text of a field that owns what is typed in it, starts with [initialText] and reports every change
 * to [onTextChange]. Text that goes out to the view model and comes back through its flow is late, and
 * a field that shows it puts the next letter into old text, losing those typed meanwhile.
 *
 * The report follows the change by a moment, so a button that acts on the text hands it over itself.
 */
@Composable
internal fun rememberReportingTextState(initialText: String, onTextChange: (String) -> Unit): TextFieldState {
    val textState = rememberTextFieldState(initialText = initialText)
    val latestOnTextChange by rememberUpdatedState(onTextChange)
    LaunchedEffect(textState) {
        snapshotFlow { textState.text.toString() }
            .drop(1)
            .collect { text -> latestOnTextChange(text) }
    }
    return textState
}
