package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TestStepLocatorTest {
    private val runner = listOf(
        frame("jdk.internal.reflect.DirectMethodHandleAccessor", "invoke", "DirectMethodHandleAccessor.java", 103),
        frame("java.lang.reflect.Method", "invoke", "Method.java", 580),
        frame("org.junit.runners.model.FrameworkMethod$1", "runReflectiveCall", "FrameworkMethod.java", 59),
        frame("org.junit.internal.runners.statements.InvokeMethod", "evaluate", "InvokeMethod.java", 17),
        frame(
            "org.robolectric.RobolectricTestRunner\$HelperTestRunner$1",
            "evaluate",
            "RobolectricTestRunner.java",
            489
        )
    )

    @Test
    fun theStepIsTheLineOfTheTestMethodThatJunitCalled() {
        val stack = listOf(
            frame("androidx.compose.runtime.Recomposer", "composeInitial", "Recomposer.kt", 1300),
            frame(TEST, "walkedLineShowsTimeLeft", FILE, 120)
        ) + runner

        assertThat(TestStepLocator.locate(stack.toTypedArray()))
            .isEqualTo(TestStepFrame(TEST, "walkedLineShowsTimeLeft", FILE, 120))
    }

    @Test
    fun aHelperTheTestCallsStaysOneStepAtTheLineThatCallsIt() {
        val stack = listOf(
            frame(
                "androidx.compose.ui.test.junit4.AndroidComposeTestRule",
                "waitForIdle",
                "AndroidComposeTestRule.kt",
                90
            ),
            frame(TEST, "walkAlong\$lambda$0", FILE, 262),
            frame(TEST, "walkAlong", FILE, 260),
            frame(TEST, "walkedLineShowsTimeLeft", FILE, 143)
        ) + runner

        assertThat(TestStepLocator.locate(stack.toTypedArray())?.line).isEqualTo(143)
    }

    @Test
    fun aLambdaWrittenInTheTestMethodGivesItsOwnLine() {
        val stack = listOf(
            frame("androidx.compose.runtime.Recomposer", "composeInitial", "Recomposer.kt", 1300),
            frame("androidx.activity.compose.ComponentActivityKt", "setContent", "ComponentActivity.kt", 60),
            frame(TEST, "walkedLineShowsTimeLeft\$lambda$2", FILE, 131),
            frame("androidx.test.core.app.ActivityScenario", "onActivity", "ActivityScenario.java", 780),
            frame(TEST, "walkedLineShowsTimeLeft", FILE, 128)
        ) + runner

        assertThat(TestStepLocator.locate(stack.toTypedArray()))
            .isEqualTo(TestStepFrame(TEST, "walkedLineShowsTimeLeft", FILE, 131))
    }

    @Test
    fun aContentLambdaWrittenInTheTestIsNotTheStatementThatComposedIt() {
        val stack = listOf(
            frame(TEST, "walkedLineShowsTimeLeft\$lambda$4", FILE, 152),
            frame("androidx.compose.runtime.internal.ComposableLambdaImpl", "invoke", "ComposableLambda.kt", 121),
            frame("androidx.compose.runtime.Recomposer", "performRecompose", "Recomposer.kt", 1400),
            frame(
                "androidx.compose.ui.test.junit4.AndroidComposeTestRule",
                "waitForIdle",
                "AndroidComposeTestRule.kt",
                90
            ),
            frame(TEST, "walkedLineShowsTimeLeft", FILE, 160)
        ) + runner

        assertThat(TestStepLocator.locate(stack.toTypedArray())?.line).isEqualTo(160)
    }

    @Test
    fun aSuspendingLambdaOfTheTestMethodGivesItsOwnLine() {
        val stack = listOf(
            frame("androidx.compose.runtime.Recomposer", "composeInitial", "Recomposer.kt", 1300),
            frame("androidx.activity.compose.ComponentActivityKt", "setContent", "ComponentActivity.kt", 60),
            frame("$TEST\$walkedLineShowsTimeLeft$1", "invokeSuspend", FILE, 137),
            frame("kotlinx.coroutines.BlockingCoroutine", "joinBlocking", "Builders.kt", 95),
            frame(TEST, "walkedLineShowsTimeLeft", FILE, 126)
        ) + runner

        assertThat(TestStepLocator.locate(stack.toTypedArray())?.line).isEqualTo(137)
    }

    @Test
    fun aSetUpMethodIsFoundTheSameWay() {
        val stack = listOf(frame(TEST, "setUp", FILE, 96)) + runner

        assertThat(TestStepLocator.locate(stack.toTypedArray())?.methodName).isEqualTo("setUp")
    }

    @Test
    fun compositionARuleCausedHasNoStep() {
        val stack = listOf(
            frame("androidx.compose.runtime.Recomposer", "composeInitial", "Recomposer.kt", 1300),
            frame("androidx.test.core.app.ActivityScenario", "launch", "ActivityScenario.java", 205),
            frame(
                "androidx.compose.ui.test.junit4.AndroidComposeTestRule\$apply$1",
                "evaluate",
                "AndroidComposeTestRule.kt",
                60
            ),
            frame("org.junit.rules.RunRules", "evaluate", "RunRules.java", 20)
        )

        assertThat(TestStepLocator.locate(stack.toTypedArray())).isNull()
    }

    private fun frame(className: String, method: String, file: String, line: Int) =
        StackTraceElement(className, method, file, line)

    private companion object {
        const val TEST = "app.openhikes.WalkTimeLeftJourneyTest"
        const val FILE = "WalkTimeLeftJourneyTest.kt"
    }
}
