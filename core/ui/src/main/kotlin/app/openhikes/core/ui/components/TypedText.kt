package app.openhikes.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * The text of a field whose owner, such as a view model, answers a key press late.
 *
 * A view model that builds a whole screen's state hands the typed text back only once that state is
 * built. A field that shows the owner's text goes back to the text before the key press until then,
 * and the next letter is typed into that: letters are lost, or land in the wrong order. So the field
 * shows [value], which holds every letter at once, and the owner is told of each change.
 *
 * The owner's answers are recognized as what was typed here and leave the field alone. Any other
 * text from the owner is a change of its own, such as a search cleared from another button, and the
 * field takes it.
 */
@Stable
class TypedText internal constructor(private var ownerText: String, private val report: (String) -> Unit) {
    var value: TextFieldValue by mutableStateOf(atEnd(ownerText))
        private set

    /** The texts the owner was told of and has not answered yet, oldest first. */
    private val unanswered = ArrayDeque<String>()

    /** For the field's `onValueChange`. */
    fun onValueChange(typed: TextFieldValue) {
        val isNewText = typed.text != value.text
        value = typed
        if (isNewText) {
            unanswered += typed.text
            report(typed.text)
        }
    }

    /** Empties the field at once, for a button whose click tells the owner by itself. */
    fun clear() {
        value = atEnd("")
        unanswered += ""
    }

    internal fun onOwnerText(text: String) {
        if (text == ownerText) return
        ownerText = text
        // An owner may skip texts it was told of in quick succession, so an answer settles all before it.
        val answered = unanswered.lastIndexOf(text)
        if (answered >= 0) {
            repeat(answered + 1) { unanswered.removeFirst() }
        } else {
            unanswered.clear()
            if (text != value.text) value = atEnd(text)
        }
    }

    private companion object {
        fun atEnd(text: String) = TextFieldValue(text, TextRange(text.length))
    }
}

/** The [TypedText] of a field whose text is [ownerText] to its owner, told of changes by [onTextChange]. */
@Composable
fun rememberTypedText(ownerText: String, onTextChange: (String) -> Unit): TypedText {
    val report by rememberUpdatedState(onTextChange)
    val typed = remember { TypedText(ownerText) { report(it) } }
    SideEffect { typed.onOwnerText(ownerText) }
    return typed
}
