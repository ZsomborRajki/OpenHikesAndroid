package app.openhikes.core.ui.components

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The owner here holds each text at once, as a view model does. The [answer] is the copy that comes
 * back through a screen's state, late and only when a test says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TypedTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val owner = MutableStateFlow("")
    private var answer by mutableStateOf("")
    private val told = mutableListOf<String>()
    private lateinit var typed: TypedText
    private lateinit var view: View
    private lateinit var saveable: SaveableStateRegistry

    @Test
    fun lettersTypedBeforeTheOwnerAnswersAllStay() {
        composeRule.setContent { Field() }

        "liechtenstein".forEach { letter -> type(letter.toString()) }

        field().assertTextEquals("liechtenstein")
        assertThat(owner.value).isEqualTo("liechtenstein")
    }

    @Test
    fun lateAnswersLeaveTheFieldAloneEvenWhenATextWasTypedTwice() {
        composeRule.setContent { Field() }
        listOf("f", "fr", "f", "fi").forEach { text -> field().performTextReplacement(text) }

        listOf("f", "fr", "f").forEach { text ->
            answer = text
            field().assertTextEquals("fi")
        }
        type("n")
        answer = "fi"

        field().assertTextEquals("fin")
        assertThat(told).containsExactly("f", "fr", "f", "fi", "fin").inOrder()
    }

    @Test
    fun theOwnerKnowsEachEditInTheSameCall() {
        composeRule.setContent { Field() }
        val actions = field().fetchSemanticsNode().config

        composeRule.runOnUiThread {
            actions[SemanticsActions.InsertTextAtCursor].action?.invoke(AnnotatedString("x"))
            assertThat(owner.value).isEqualTo("x")
            // Taken back before anything is drawn, so the field never showed the letter.
            actions[SemanticsActions.SetText].action?.invoke(AnnotatedString(""))
            assertThat(owner.value).isEmpty()
        }

        field().assertTextEquals("")
    }

    @Test
    fun movingTheCursorTellsTheOwnerNothing() {
        composeRule.setContent { Field() }
        type("ridge")

        field().performTextInputSelection(TextRange(2))

        assertThat(told).containsExactly("ridge")
    }

    @Test
    fun aChangeTheOwnerMakesIsTakenAlthoughItNeverAnsweredTheTyping() {
        composeRule.setContent { Field() }
        type("France")

        // The answer was empty and stays so: what was typed and cleared again never came back.
        composeRule.runOnIdle { owner.value = "" }

        field().assertTextEquals("")
        assertThat(told).containsExactly("France")
    }

    @Test
    fun aChangeTheOwnerMakesInTheSameMomentIsTaken() {
        composeRule.setContent { Field() }
        val insert = field().fetchSemanticsNode().config[SemanticsActions.InsertTextAtCursor]

        composeRule.runOnUiThread {
            insert.action?.invoke(AnnotatedString("France"))
            owner.value = ""
        }

        field().assertTextEquals("")
    }

    @Test
    fun aTextTheOwnerSetsIsTakenAlthoughItWasTypedEarlier() {
        composeRule.setContent { Field() }
        type("Hut")
        type("s")

        composeRule.runOnIdle { owner.value = "Hut" }

        field().assertTextEquals("Hut")
        type("!")
        field().assertTextEquals("Hut!")
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun anOwnerClearAfterUndoWinsBeforeTheFieldReportsIt() {
        owner.value = "A"
        composeRule.setContent { Field() }
        type("B")

        composeRule.runOnIdle {
            typed.state.undoState.undo()
            assertThat(typed.state.text.toString()).isEqualTo("A")
            owner.value = ""
        }

        field().assertTextEquals("")
        assertThat(owner.value).isEmpty()
        assertThat(told).containsExactly("AB")
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun anOwnerChangeMatchingUndoKeepsTheCursorAndDoesNotEcho() {
        owner.value = "AB"
        composeRule.setContent { Field() }
        field().performTextInputSelection(TextRange(1))
        type("x")

        composeRule.runOnIdle {
            typed.state.undoState.undo()
            owner.value = "AB"
        }

        field().assertTextEquals("AB")
        assertThat(typed.state.selection).isEqualTo(TextRange(1))
        assertThat(told).containsExactly("AxB")
        composeRule.runOnIdle { typed.state.undoState.redo() }
        field().assertTextEquals("AxB")
        assertThat(owner.value).isEqualTo("AxB")
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun undoAndRedoTellTheOwner() {
        composeRule.setContent { Field() }
        type("ridge")

        composeRule.runOnIdle { typed.state.undoState.undo() }
        field().assertTextEquals("")
        assertThat(owner.value).isEmpty()

        composeRule.runOnIdle { typed.state.undoState.redo() }
        field().assertTextEquals("ridge")
        assertThat(owner.value).isEqualTo("ridge")
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun recreationKeepsTheCursorTheUndoHistoryAndLettersNotAnsweredYet() {
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { Field() }
        type("Thumsee")
        field().performTextInputSelection(TextRange(4))

        recreation.emulateSavedInstanceStateRestore()

        field().assertTextEquals("Thumsee")
        assertThat(typed.state.selection).isEqualTo(TextRange(4))
        type("-")
        field().assertTextEquals("Thum-see")
        composeRule.runOnIdle { repeat(2) { typed.state.undoState.undo() } }
        field().assertTextEquals("")
    }

    /** Android ends an app whose saved state is too large, so a long text is left to its owner alone. */
    @Test
    fun aLongTextIsNotSavedAndComesBackFromTheOwner() {
        val pasted = "Schön, aber steil. ".repeat(20_000)
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { Field() }
        type(pasted)

        assertThat(savedCharacters()).isLessThan(SAVED_CHARACTERS)
        recreation.emulateSavedInstanceStateRestore()

        field().assertTextEquals(pasted)
        assertThat(told).containsExactly(pasted)
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun aLongUndoHistoryIsNotSavedAndTheTextKeepsItsCursor() {
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { Field() }
        type("Schön, aber steil. ".repeat(20_000))
        field().performTextReplacement("Thumsee")
        field().performTextInputSelection(TextRange(4))
        assertThat(typed.state.undoState.canUndo).isTrue()

        assertThat(savedCharacters()).isLessThan(SAVED_CHARACTERS)
        recreation.emulateSavedInstanceStateRestore()

        field().assertTextEquals("Thumsee")
        assertThat(typed.state.selection).isEqualTo(TextRange(4))
        assertThat(typed.state.undoState.canUndo).isFalse()
    }

    @Test
    fun recreationWithAnOwnerThatStartedOverShowsWhatTheOwnerHolds() {
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { Field() }
        type("France")

        // The process died, and the view model with it.
        owner.value = ""
        recreation.emulateSavedInstanceStateRestore()

        field().assertTextEquals("")
    }

    @Test
    fun aWordBeingComposedSurvivesLateAnswers() {
        composeRule.setContent { Field() }
        val keyboard = keyboard()

        composeRule.runOnUiThread { keyboard.setComposingText("Fr", 1) }
        answer = "F"
        composeRule.waitForIdle()
        composeRule.runOnUiThread { keyboard.setComposingText("Fra", 1) }
        answer = "Fr"
        composeRule.waitForIdle()

        field().assertTextEquals("Fra")
        assertThat(typed.state.composition).isEqualTo(TextRange(0, 3))
        assertThat(told).containsExactly("Fr", "Fra").inOrder()
    }

    @Test
    fun clearingDropsTheWordBeingComposed() {
        composeRule.setContent { Field() }
        composeRule.runOnUiThread { keyboard().setComposingText("Fra", 1) }

        composeRule.runOnIdle { typed.clear() }

        field().assertTextEquals("")
        assertThat(typed.state.composition).isNull()
        assertThat(typed.isEmpty).isTrue()
        assertThat(owner.value).isEmpty()
        composeRule.runOnUiThread { keyboard().setComposingText("Au", 1) }
        field().assertTextEquals("Au")
    }

    @Test
    fun lettersDeletedAndTypedAgainWithoutAPauseStayInOrder() {
        composeRule.setContent { Field() }
        val keyboard = keyboard()

        listOf("f", "fr", "f", "", "f", "fi").forEach { word ->
            composeRule.runOnUiThread { keyboard.setComposingText(word, 1) }
        }
        listOf("f", "fr", "f", "").forEach { text ->
            answer = text
            composeRule.waitForIdle()
        }

        field().assertTextEquals("fi")
        assertThat(owner.value).isEqualTo("fi")
    }

    @Test
    fun aSuggestionReplacesTheWordAndTypingGoesOnAtTheCursor() {
        composeRule.setContent { Field() }
        val keyboard = keyboard()

        composeRule.runOnUiThread { keyboard.setComposingText("ital", 1) }
        composeRule.runOnUiThread { keyboard.commitText("italy", 1) }
        answer = "ital"
        composeRule.waitForIdle()
        composeRule.runOnUiThread { keyboard.setSelection(3, 3) }
        composeRule.runOnUiThread { keyboard.commitText("x", 1) }
        answer = "italy"
        composeRule.waitForIdle()
        composeRule.runOnUiThread { keyboard.commitText("y", 1) }

        field().assertTextEquals("itaxyly")
        assertThat(owner.value).isEqualTo("itaxyly")
    }

    @Test
    fun aFlowIsReadAtOnceAndReadAgainWhenItChanges() {
        val flow = MutableStateFlow("a")
        lateinit var read: () -> String
        var shown = ""
        composeRule.setContent {
            read = flow.collectAsCurrentValue()
            shown = read()
        }

        composeRule.runOnUiThread {
            flow.value = "b"
            assertThat(read()).isEqualTo("b")
        }

        composeRule.runOnIdle { assertThat(shown).isEqualTo("b") }
    }

    @Composable
    private fun Field() {
        view = LocalView.current
        saveable = requireNotNull(LocalSaveableStateRegistry.current)
        val current = owner.collectAsCurrentValue()
        typed = rememberTypedText(
            ownerText = { answer.let { current() } },
            onTextChange = { text ->
                owner.value = text
                told += text
            }
        )
        BasicTextField(
            state = typed.state,
            inputTransformation = typed.report,
            modifier = Modifier.testTag(FIELD)
        )
    }

    /** How much text an activity being saved now would keep of the field. */
    private fun savedCharacters(): Int = composeRule.runOnIdle { charactersIn(saveable.performSave().values) }

    private fun charactersIn(saved: Any?): Int = when (saved) {
        is CharSequence -> saved.length
        is Iterable<*> -> saved.sumOf(::charactersIn)
        else -> 0
    }

    private fun field() = composeRule.onNodeWithTag(FIELD)

    private fun type(text: String) = field().performTextInput(text)

    /** The on-screen keyboard's own way into the focused field. */
    private fun keyboard(): InputConnection {
        field().performClick()
        return composeRule.runOnIdle { requireNotNull(view.onCreateInputConnection(EditorInfo())) }
    }

    private companion object {
        const val FIELD = "field"

        /** Far less than the megabyte or so that Android shares among everything the app saves. */
        const val SAVED_CHARACTERS = 20_000
    }
}
