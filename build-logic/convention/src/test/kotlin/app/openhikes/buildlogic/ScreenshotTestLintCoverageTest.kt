package app.openhikes.buildlogic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScreenshotTestLintCoverageTest {
    private val suite = setOf("src/screenshotTest")
    private val preview = "src/screenshotTest/kotlin/app/openhikes/MapScreenshotTest.kt"
    private val fixtures = "src/screenshotTest/kotlin/app/openhikes/fixtures/Fixtures.kt"
    private val files = setOf(preview, fixtures)

    @Test
    fun `every file read by both tools passes`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = suite,
            kotlinFiles = files,
            reads = listOf(ktlint(files), detekt(files)),
        )

        assertThat(gaps).isEmpty()
    }

    @Test
    fun `a module with no screenshot-test Kotlin passes without any task`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = emptySet(),
            kotlinFiles = emptySet(),
            reads = listOf(LintToolReads("ktlint", emptySet(), emptySet()), LintToolReads("detekt", emptySet(), emptySet())),
        )

        assertThat(gaps).isEmpty()
    }

    @Test
    fun `a tool with no task reads none of the files`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = suite,
            kotlinFiles = files,
            reads = listOf(ktlint(files), LintToolReads("detekt", emptySet(), emptySet())),
        )

        assertThat(gaps).containsExactly(
            "detekt has no task for these sources, so it reads none of:\n    $preview\n    $fixtures",
        )
    }

    @Test
    fun `a task that reads nothing is named with every file`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = suite,
            kotlinFiles = files,
            reads = listOf(ktlint(emptySet()), detekt(files)),
        )

        assertThat(gaps).containsExactly(
            "ktlint (runKtlintCheckOverScreenshotTestSourceSet) does not read:\n    $preview\n    $fixtures",
        )
    }

    @Test
    fun `a file one task misses is named for that tool alone`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = suite,
            kotlinFiles = files,
            reads = listOf(ktlint(files), detekt(setOf(preview))),
        )

        assertThat(gaps).containsExactly("detekt (detektDebugScreenshotTest) does not read:\n    $fixtures")
    }

    @Test
    fun `files read but outside every registered suite fail`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = emptySet(),
            kotlinFiles = setOf(preview),
            reads = listOf(ktlint(setOf(preview)), detekt(setOf(preview))),
        )

        assertThat(gaps).containsExactly("no screenshot suite is registered for:\n    $preview")
    }

    @Test
    fun `a suite folder matches only whole folder names`() {
        val elsewhere = "src/screenshotTestOld/kotlin/Old.kt"
        val gaps = screenshotTestLintGaps(
            suiteFolders = suite,
            kotlinFiles = setOf(elsewhere),
            reads = listOf(ktlint(setOf(elsewhere)), detekt(setOf(elsewhere))),
        )

        assertThat(gaps).containsExactly("no screenshot suite is registered for:\n    $elsewhere")
    }

    @Test
    fun `files a task reads beyond the screenshot tests are not gaps`() {
        val gaps = screenshotTestLintGaps(
            suiteFolders = suite,
            kotlinFiles = setOf(preview),
            reads = listOf(ktlint(files), detekt(files + "src/main/kotlin/Main.kt")),
        )

        assertThat(gaps).isEmpty()
    }

    private fun ktlint(files: Set<String>) = LintToolReads("ktlint", setOf("runKtlintCheckOverScreenshotTestSourceSet"), files)

    private fun detekt(files: Set<String>) = LintToolReads("detekt", setOf("detektDebugScreenshotTest"), files)
}
