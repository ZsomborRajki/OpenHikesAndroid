package app.openhikes.core.testing.android.recomposition

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.testing.recomposition.RecompositionKind
import app.openhikes.core.testing.recomposition.RecompositionTraceRow
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TraceSessionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var session: TraceSession

    @Before
    fun setUp() {
        session = TraceSession(folder.root, PACKAGE)
        session.beginTest()
    }

    @After
    fun tearDown() {
        session.close()
    }

    @Test
    fun whatAStatementComposedIsRecordedAgainstItsLine() {
        val ticks = mutableIntStateOf(0)
        val setContentLine = lineHere() + 1
        composeRule.setContent { TracedScreen(ticks, title = "Watzmann") }

        val rows = traced()

        assertThat(rows.map { it.kind }.toSet()).containsExactly(RecompositionKind.COMPOSED)
        assertThat(rows.map { it.line }.toSet()).containsExactly(setContentLine)
        assertThat(rows.map { it.simpleName() }).containsAtLeast("TracedScreen", "TracedTitle", "TracedTicker")
        val row = rows.first()
        assertThat(row.testClass).isEqualTo(TraceSessionTest::class.java.name)
        assertThat(row.testMethod).isEqualTo("whatAStatementComposedIsRecordedAgainstItsLine")
        assertThat(row.stepMethod).isEqualTo("whatAStatementComposedIsRecordedAgainstItsLine")
        assertThat(row.fileName).isEqualTo("app/openhikes/core/testing/android/recomposition/TraceSessionTest.kt")
    }

    @Test
    fun aStateChangeRunsOnlyTheComposableThatReadsItAndNamesTheState() {
        val ticks = mutableIntStateOf(0)
        composeRule.setContent { TracedScreen(ticks, title = "Watzmann") }
        composeRule.waitForIdle()

        ticks.intValue = 1
        val idleLine = lineHere() + 1
        composeRule.waitForIdle()

        val step = traced().filter { it.line == idleLine }
        assertThat(step.map { it.simpleName() }).containsExactly("TracedTicker")
        assertThat(step.single().kind).isEqualTo(RecompositionKind.INVALIDATED)
        assertThat(step.single().cause).isEqualTo("State<Int>")
        assertThat(step.single().runs).isEqualTo(1)
    }

    @Test
    fun aComposableItsParentCouldNotSkipIsRecordedUnderThatParent() {
        val count = mutableIntStateOf(0)
        val showExtra = mutableStateOf(false)
        composeRule.setContent { TracedParent(count, showExtra) }
        composeRule.waitForIdle()

        count.intValue = 1
        val idleLine = lineHere() + 1
        composeRule.waitForIdle()

        val step = traced().filter { it.line == idleLine }.associateBy { it.simpleName() }
        assertThat(step.keys).containsExactly("TracedParent", "TracedChild")
        assertThat(step.getValue("TracedParent").kind).isEqualTo(RecompositionKind.INVALIDATED)
        assertThat(step.getValue("TracedChild").kind).isEqualTo(RecompositionKind.PARENT)
        assertThat(step.getValue("TracedChild").cause).startsWith("under $PACKAGE" + "TracedParent (")
        assertThat(step.getValue("TracedChild").arguments).isEqualTo("1")
    }

    @Test
    fun newContentUnderAParentThatRanAgainIsComposedDefaultArgumentsIncluded() {
        val count = mutableIntStateOf(0)
        val showExtra = mutableStateOf(false)
        composeRule.setContent { TracedParent(count, showExtra) }
        composeRule.waitForIdle()

        showExtra.value = true
        val idleLine = lineHere() + 1
        composeRule.waitForIdle()

        val step = traced().filter { it.line == idleLine }.associate { it.simpleName() to it.kind }
        assertThat(step).containsExactly(
            "TracedParent",
            RecompositionKind.INVALIDATED,
            "TracedExtra",
            RecompositionKind.COMPOSED,
            "tracedDefaultLabel",
            RecompositionKind.COMPOSED
        )
    }

    @Test
    fun aContentLambdaItsParentRebuiltRunsUnderTheParentWhoseStateChanged() {
        val count = mutableIntStateOf(0)
        composeRule.setContent { TracedFrame(count) }
        composeRule.waitForIdle()

        count.intValue = 1
        val idleLine = lineHere() + 1
        composeRule.waitForIdle()

        val step = traced().filter { it.line == idleLine }.associateBy { it.simpleName() }
        assertThat(step.keys).containsExactly("TracedFrame", "TracedFrame.<anonymous>")
        assertThat(step.getValue("TracedFrame").cause).isEqualTo("State<Int>")
        assertThat(step.getValue("TracedFrame.<anonymous>").kind).isEqualTo(RecompositionKind.INVALIDATED)
        assertThat(step.getValue("TracedFrame.<anonymous>").cause).startsWith(
            "invalidate() under $PACKAGE" + "TracedFrame ("
        )
    }

    @Test
    fun eachTestIsWrittenAsItsOwnRun() {
        composeRule.setContent { TracedTitle("Watzmann") }
        composeRule.waitForIdle()
        session.beginTest()

        assertThat(readRows().map { it.testRun }.toSet()).containsExactly(1)
    }

    private fun traced(): List<RecompositionTraceRow> {
        composeRule.waitForIdle()
        session.close()
        return readRows()
    }

    private fun readRows(): List<RecompositionTraceRow> = folder.root.listFiles().orEmpty()
        .flatMap { it.readLines() }
        .mapNotNull(RecompositionTraceRow::decode)

    private fun RecompositionTraceRow.simpleName(): String = composable.removePrefix(PACKAGE).substringBefore(" (")

    private fun lineHere(): Int = Throwable().stackTrace[1].lineNumber

    private companion object {
        const val PACKAGE = "app.openhikes.core.testing.android.recomposition."
    }
}

@Composable
private fun TracedScreen(ticks: IntState, title: String) {
    Column {
        TracedTitle(title)
        TracedTicker(ticks)
    }
}

@Composable
private fun TracedTitle(title: String) {
    BasicText(title)
}

@Composable
private fun TracedTicker(ticks: IntState) {
    BasicText("${ticks.intValue} ticks")
}

@Composable
private fun TracedParent(count: IntState, showExtra: State<Boolean>) {
    Column {
        TracedChild(count.intValue)
        TracedTitle("Watzmann")
        if (showExtra.value) TracedExtra()
    }
}

@Composable
private fun TracedFrame(count: IntState) {
    val shown = count.intValue
    TracedSlot { BasicText("$shown") }
}

@Composable
private fun TracedSlot(content: @Composable () -> Unit) {
    Column { content() }
}

@Composable
private fun TracedChild(count: Int) {
    BasicText("$count")
}

@Composable
private fun TracedExtra(label: String = tracedDefaultLabel()) {
    BasicText(label)
}

@Composable
private fun tracedDefaultLabel(): String = remember { "Extra" }
