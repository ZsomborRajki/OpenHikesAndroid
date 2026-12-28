package app.openhikes.core.ui.components

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

/**
 * The text of a field that a view model, its owner, keeps as well.
 *
 * A field that shows the owner's text as it comes back through the screen's state goes back to the
 * text before a key press until that state is built, and the next letter is typed into the old text.
 * So the field owns what is typed in it: hand it [state] and [report], which tells the owner of each
 * keystroke in the same call. Undo and redo bypass that transformation and settle separately.
 *
 * A change the owner makes, such as a search cleared from the map, takes precedence over an undo
 * still waiting to settle. Use [replace] for a choice that can repeat the text the owner already
 * holds, since the field cannot observe a write of the same value. See [rememberTypedText].
 */
@Stable
class TypedText internal constructor(
    val state: TextFieldState,
    private val ownerText: () -> String,
    private val onTextChange: (String) -> Unit
) {
    /** For the field's `inputTransformation`. It changes nothing in the text. */
    val report = InputTransformation { tellOwner(asCharSequence().toString()) }

    /** Whether the field is empty, for a clear button: it changes far less often than the text. */
    val isEmpty: Boolean by derivedStateOf { state.text.isEmpty() }

    /** What the owner was told last, or gave the field last. */
    private var sharedText = state.text.toString()

    /** Empties the field and tells the owner. */
    fun clear() {
        state.clearText()
        tellOwner("")
    }

    /** A choice such as a search result replaces even a pending undo of that very text. */
    fun replace(text: String) {
        setFieldText(text)
        onTextChange(text)
    }

    /** Reconcile pending undo or redo before an action that reads the owner's text immediately. */
    fun settle() {
        val kept = ownerText()
        if (kept != sharedText) {
            setFieldText(kept)
        } else {
            // Undo and redo bypass [report]. Forward them only if the owner hasn't moved on.
            tellOwner(state.text.toString())
        }
    }

    private fun setFieldText(text: String) {
        sharedText = text
        if (state.text.toString() != text) state.setTextAndPlaceCursorAtEnd(text)
    }

    private fun tellOwner(text: String) {
        // [report] also runs for a moved cursor.
        if (text == sharedText) return
        sharedText = text
        onTextChange(text)
    }
}

/**
 * The [TypedText] of a field. Its text, cursor and undo history survive the activity's recreation,
 * a history too long to save ([TypedTextSaver]) excepted.
 *
 * [ownerText] must read what the owner holds at that moment, never a state built from it later, which
 * would pass for a change the owner made: use [collectAsCurrentValue] on the flow that [onTextChange]
 * writes to.
 */
@Composable
fun rememberTypedText(ownerText: () -> String, onTextChange: (String) -> Unit): TypedText {
    val currentOwnerText by rememberUpdatedState(ownerText)
    val currentOnTextChange by rememberUpdatedState(onTextChange)
    val state = rememberSaveable(saver = TypedTextSaver) {
        TextFieldState(Snapshot.withoutReadObservation(ownerText))
    }
    val typed = remember(state) { TypedText(state, { currentOwnerText() }, { currentOnTextChange(it) }) }
    LaunchedEffect(typed) {
        // An array never equals the one before, so a text that changed and changed back is looked at too.
        snapshotFlow { arrayOf(state.text, currentOwnerText()) }.collect { typed.settle() }
    }
    return typed
}

/**
 * Saves a field for the activity's recreation without letting a long pasted text into the saved state,
 * which Android takes in one transaction of at most about a megabyte and ends the app over a larger
 * one. A field over [MAX_SAVED_CHARACTERS] goes without its undo history, which repeats every text
 * pasted or replaced. If its text alone is longer, nothing is saved, and the field starts again from
 * what the owner holds: all of it after a rotation, and after a new start as much as the owner keeps.
 */
private object TypedTextSaver : Saver<TextFieldState, Any> {
    /** Room for the longest text the app stores, a hike's or a place's note, and an edit or two of it. */
    private const val MAX_SAVED_CHARACTERS = 16_384

    override fun SaverScope.save(value: TextFieldState): Any? =
        saveIfShort(value) ?: saveIfShort(TextFieldState(value.text.toString(), value.selection))

    override fun restore(value: Any): TextFieldState? = TextFieldState.Saver.restore(value)

    private fun SaverScope.saveIfShort(field: TextFieldState): Any? =
        with(TextFieldState.Saver) { save(field) }?.takeIf { saved -> charactersIn(saved) <= MAX_SAVED_CHARACTERS }

    private fun charactersIn(saved: Any?): Int = when (saved) {
        is CharSequence -> saved.length
        is Iterable<*> -> saved.sumOf(::charactersIn)
        else -> 0
    }
}

/**
 * Reads the value this flow holds at that moment. Unlike a plain read of [StateFlow.value], whoever
 * reads it in composition or a snapshot is run again when the value changes; unlike the state such a
 * flow is collected into, it is never a moment behind.
 */
@Composable
fun <T> StateFlow<T>.collectAsCurrentValue(): () -> T {
    val collected = collectAsStateWithLifecycle()
    return remember(this) { { collected.value.let { value } } }
}
