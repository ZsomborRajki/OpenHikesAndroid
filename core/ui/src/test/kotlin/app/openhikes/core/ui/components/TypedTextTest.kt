package app.openhikes.core.ui.components

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TypedTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var ownerText by mutableStateOf("")
    private val told = mutableListOf<String>()
    private lateinit var typed: TypedText

    @Test
    fun lettersTypedBeforeTheOwnerAnswersAllStay() {
        showField()

        "liechtenstein".forEach { letter -> type(letter.toString()) }

        field().assertTextEquals("liechtenstein")
        assertThat(told.last()).isEqualTo("liechtenstein")
    }

    @Test
    fun lateAnswersLeaveTheFieldAlone() {
        showField()
        type("v")
        type("a")
        type("d")

        answer("v")
        field().assertTextEquals("vad")
        type("u")
        answer("va")
        answer("vadu")

        field().assertTextEquals("vadu")
        assertThat(told).containsExactly("v", "va", "vad", "vadu").inOrder()
    }

    @Test
    fun anOwnerThatSkipsTextsStillSettlesThem() {
        showField()
        type("a")
        type("b")
        type("c")
        answer("abc")

        answer("ab")

        field().assertTextEquals("ab")
    }

    @Test
    fun aTextTheOwnerSetsByItselfReplacesTheTypedOne() {
        ownerText = "lake"
        showField()
        type("s")
        answer("lakes")

        answer("")
        field().assertTextEquals("")

        type("x")
        field().assertTextEquals("x")
    }

    @Test
    fun aClearedFieldStaysEmptyWhileOlderAnswersComeIn() {
        showField()
        type("a")
        type("b")

        composeRule.runOnIdle { typed.clear() }
        field().assertTextEquals("")
        answer("a")
        answer("ab")
        answer("")

        field().assertTextEquals("")
        assertThat(told).containsExactly("a", "ab").inOrder()
    }

    private fun showField() = composeRule.setContent {
        typed = rememberTypedText(ownerText = ownerText, onTextChange = { told += it })
        BasicTextField(
            value = typed.value,
            onValueChange = typed::onValueChange,
            modifier = Modifier.testTag(FIELD)
        )
    }

    private fun field() = composeRule.onNodeWithTag(FIELD)

    private fun type(text: String) = field().performTextInput(text)

    private fun answer(text: String) = composeRule.runOnIdle { ownerText = text }

    private companion object {
        const val FIELD = "field"
    }
}
