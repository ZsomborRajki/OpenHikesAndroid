package app.openhikes.core.testing.android.recomposition

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import app.openhikes.core.testing.recomposition.RecompositionTrace
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Against the real compiler and runtime, whose change bits [differingArguments] reads. */
@RunWith(RobolectricTestRunner::class)
class DifferingArgumentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val heard = CopyOnWriteArrayList<Pair<String, String>>()
    private val listener = object : ComposableTraceHub.Listener {
        override fun composableStarted(name: String, dirty1: Int, dirty2: Int) {
            heard += name to differingArguments(dirty1, dirty2)
        }

        override fun composableEnded() = Unit
    }
    private val count = mutableIntStateOf(0)

    @Before
    fun setUp() = ComposableTraceHub.add(listener)

    @After
    fun tearDown() = ComposableTraceHub.remove(listener)

    @Test
    fun theArgumentThatChangedIsNamedByItsPosition() {
        composeRule.setContent { Labelled("Watzmann", count.intValue, "m") }

        assertThat(afterAChange("Labelled")).isEqualTo("2")
    }

    @Test
    fun aReceiverIsCountedFirst() {
        composeRule.setContent { "Watzmann".LabelledReceiver(count.intValue) }

        assertThat(afterAChange("LabelledReceiver")).isEqualTo("2")
    }

    @Test
    fun anObjectOfAnUnstableTypeDiffersHoweverEqualItIs() {
        composeRule.setContent { Renamed(Peak("Watzmann" + "${count.intValue}".take(0))) }

        assertThat(afterAChange("Renamed")).isEqualTo("1")
    }

    @Test
    fun anEqualListIsSkipped() {
        composeRule.setContent { Listed("Tops", List(2) { "Watzmann" + "${count.intValue}".take(0) }) }
        composeRule.waitForIdle()
        heard.clear()

        count.intValue++
        composeRule.waitForIdle()

        // The content lambda ran and built the list anew, and the compiler compares a list by equality.
        assertThat(heard).isNotEmpty()
        assertThat(heard.none { (name, _) -> ".Listed (" in name }).isTrue()
    }

    @Test
    fun anArgumentPastTheTenthIsInTheSecondWord() {
        composeRule.setContent { Twelve(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, count.intValue) }

        assertThat(afterAChange("Twelve")).isEqualTo("12")
    }

    @Test
    fun aCompositionLocalRunsAComposableAgainWithTheArgumentsItHad() {
        composeRule.setContent {
            val direction = if (count.intValue == 0) LayoutDirection.Ltr else LayoutDirection.Rtl
            CompositionLocalProvider(LocalLayoutDirection provides direction) { Labelled("Watzmann", 1, "m") }
        }

        assertThat(afterAChange("Labelled")).isEqualTo(RecompositionTrace.NO_ARGUMENT)
    }

    @Test
    fun nothingIsSaidOfArgumentsTheCompilerDoesNotTrack() {
        assertThat(differingArguments(-1, -1)).isEmpty()
    }

    private fun afterAChange(composable: String): String {
        composeRule.waitForIdle()
        heard.clear()
        count.intValue++
        composeRule.waitForIdle()
        return heard.single { (name, _) -> name.substringBefore(" (").endsWith(".$composable") }.second
    }
}

@Composable
private fun Labelled(name: String, figure: Int, unit: String) {
    BasicText("$name $figure $unit")
}

@Composable
private fun String.LabelledReceiver(figure: Int) {
    BasicText("$this $figure")
}

@Composable
private fun Listed(title: String, names: List<String>) {
    BasicText(title + names.joinToString())
}

@Suppress("LongParameterList")
@Composable
private fun Twelve(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int, j: Int, k: Int, l: Int) {
    BasicText("${a + b + c + d + e + f + g + h + i + j + k + l}")
}

/** A property that can be set is what makes a type unstable to the compiler. */
private class Peak(var name: String) {
    override fun equals(other: Any?): Boolean = other is Peak && other.name == name

    override fun hashCode(): Int = name.hashCode()
}

@Composable
private fun Renamed(peak: Peak) {
    BasicText(peak.name)
}
