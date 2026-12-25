package app.openhikes.feature.places

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.then
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.ui.components.rememberTypedText

/** The same name and note limits apply to adding a place and editing one. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlaceTextField(
    text: () -> String,
    onChange: (String) -> Unit,
    tag: String,
    namePlaceholder: String? = null
) {
    val typed = rememberTypedText(ownerText = text, onTextChange = onChange)
    val isName = namePlaceholder != null
    val bound = if (isName) TextBound.TITLE else TextBound.NOTES
    var limited by remember { mutableStateOf(false) }
    val transformation = remember(typed, bound) {
        InputTransformation {
            if (changes.changeCount == 0) return@InputTransformation
            // A UTF-16 unit holds at most one cluster and costs at most three UTF-8 bytes.
            val end = if (length <= bound.characters) {
                length
            } else {
                BoundedText.prefixLength(asCharSequence().toString(), bound)
            }
            limited = end < length
            if (limited) {
                // Truncate a paste at the end. Reject an oversized insertion in the middle rather
                // than silently dropping the hiker’s existing words after the cursor.
                if (changes.changeCount == 1 && changes.getRange(0).end == length) {
                    replace(end, length, "")
                } else {
                    revertAllChanges()
                }
            }
        }.then(typed.report)
    }
    OutlinedTextField(
        state = typed.state,
        inputTransformation = transformation,
        label = { Text(stringResource(if (isName) R.string.places_field_name else R.string.places_field_note)) },
        placeholder = { Text(namePlaceholder ?: stringResource(R.string.places_field_note_placeholder)) },
        lineLimits = if (isName) TextFieldLineLimits.SingleLine else PlaceNoteLineLimits,
        supportingText = if (limited) {
            { Text(stringResource(R.string.places_text_limit)) }
        } else {
            null
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(tag)
    )
}
