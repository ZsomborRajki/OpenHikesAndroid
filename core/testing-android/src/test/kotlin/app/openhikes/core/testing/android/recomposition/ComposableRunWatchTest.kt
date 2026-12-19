package app.openhikes.core.testing.android.recomposition

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ComposableRunWatchTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun itNotesTheComposablesThatRunWhileItIsOpenAndNotTheOnesComposeSkips() {
        val steps = mutableIntStateOf(0)
        composeRule.setContent { WatchedScreen(steps) }
        composeRule.waitForIdle()

        val watch = ComposableRunWatch.open(PACKAGE)
        steps.intValue = 1
        composeRule.waitForIdle()
        watch.close()

        assertThat(watch.runs.map { it.removePrefix(PACKAGE).substringBefore(" (") }).containsExactly("WatchedSteps")
    }

    @Test
    fun itNotesNothingFromAnotherPackageOrOnceClosed() {
        val steps = mutableIntStateOf(0)
        val elsewhere = ComposableRunWatch.open("app.openhikes.shell.")
        val watch = ComposableRunWatch.open(PACKAGE)
        composeRule.setContent { WatchedScreen(steps) }
        composeRule.waitForIdle()
        watch.close()
        val whileOpen = watch.runs

        steps.intValue = 1
        composeRule.waitForIdle()
        elsewhere.close()

        assertThat(whileOpen).isNotEmpty()
        assertThat(watch.runs).isEqualTo(whileOpen)
        assertThat(elsewhere.runs).isEmpty()
    }

    @Test
    fun twoWatchesOpenAtOnceBothHear() {
        val steps = mutableIntStateOf(0)
        val first = ComposableRunWatch.open(PACKAGE)
        val second = ComposableRunWatch.open(PACKAGE)
        composeRule.setContent { WatchedScreen(steps) }
        composeRule.waitForIdle()
        first.close()
        second.close()

        assertThat(first.runs).isNotEmpty()
        assertThat(second.runs).isEqualTo(first.runs)
    }

    private companion object {
        const val PACKAGE = "app.openhikes.core.testing.android.recomposition."
    }
}

@Composable
private fun WatchedScreen(steps: IntState) {
    Column {
        BasicText("Watzmann")
        WatchedSteps(steps)
    }
}

@Composable
private fun WatchedSteps(steps: IntState) {
    BasicText("${steps.intValue} steps")
}
