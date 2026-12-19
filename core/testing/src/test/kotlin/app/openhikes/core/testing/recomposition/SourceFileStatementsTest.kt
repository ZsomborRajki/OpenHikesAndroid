package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceFileStatementsTest {
    @get:Rule
    val module = TemporaryFolder()

    private val source = listOf(
        "    @Test",
        "    fun fixesMoveTheFigure() {",
        "        locationFeed.emit(fix)",
        "        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TIME_LEFT)",
        "            .assertExists()",
        "            .performClick()",
        "    }"
    )

    @Test
    fun aStatementOnOneLineIsThatLineWithoutItsIndent() {
        assertThat(SourceFileStatements.statementAt(source, 3)).isEqualTo("locationFeed.emit(fix)")
    }

    @Test
    fun theLineOfACallInAChainIsJoinedToTheLinesTheChainStartsOn() {
        assertThat(SourceFileStatements.statementAt(source, 6))
            .isEqualTo("composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TIME_LEFT).assertExists().performClick()")
    }

    @Test
    fun aLongStatementIsCutShort() {
        val long = listOf("val reading = " + "a".repeat(200))

        val statement = SourceFileStatements.statementAt(long, 1)

        assertThat(statement).hasLength(110)
        assertThat(statement).endsWith("…")
    }

    @Test
    fun aLineTheFileDoesNotHaveIsNoStatement() {
        assertThat(SourceFileStatements.statementAt(source, 0)).isNull()
        assertThat(SourceFileStatements.statementAt(source, 8)).isNull()
    }

    @Test
    fun statementsAreReadFromTheUnitTestSourcesOfTheModule() {
        val file = File(module.root, "src/test/kotlin/app/openhikes/WalkJourneyTest.kt")
        file.parentFile.mkdirs()
        file.writeText(source.joinToString("\n"))
        val statements = SourceFileStatements()

        assertThat(statements.statement(module.root.path, "app/openhikes/WalkJourneyTest.kt", 3))
            .isEqualTo("locationFeed.emit(fix)")
        assertThat(statements.statement(module.root.path, "app/openhikes/Missing.kt", 3)).isNull()
        assertThat(statements.statement(module.root.path, "", 0)).isNull()
    }
}
