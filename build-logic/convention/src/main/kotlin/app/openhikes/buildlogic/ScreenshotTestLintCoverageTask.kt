package app.openhikes.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

/**
 * Fails when ktlint or detekt would not read every Kotlin file of the module's screenshot tests:
 * the way both once passed while reading none of them (#348).
 *
 * It lists the `.kt` files on disk under `src/screenshotTest` and each suite's folder, and compares
 * them with the files the tasks that read them take: ktlint's `runKtlintCheckOverScreenshotTestSourceSet`
 * (its `ktlintScreenshotTestSourceSetCheck` only reports what that one found) and each suite's
 * `detekt<Variant><Suite>`. It fails naming the module, the tool and the files not read: when a
 * tool has no task for those sources, when a task misses a file, and when files sit outside every
 * registered suite. `ktlintCheck` and `detektAll` depend on it, so CI's `verify` runs it.
 *
 * Nothing can skip it. Every file input is [Internal], so none can leave it NO-SOURCE, as a source
 * task with no files would be, and none adds a dependency: it reads the lint tasks' sources without
 * running them or what generates their sources, so it stays a file listing that compiles nothing.
 * It declares no outputs, so it is never up to date or taken from the build cache and runs each time
 * it is asked for; it costs a directory walk. A module with no screenshot-test Kotlin passes.
 */
@DisableCachingByDefault(because = "It only lists files, which is cheaper than caching, and must run whenever lint does.")
abstract class ScreenshotTestLintCoverageTask : DefaultTask() {
    /** The module's path, as the failure names it. */
    @get:Input
    abstract val modulePath: Property<String>

    /** `src/<suite>` of each screenshot suite the module declares. */
    @get:Input
    abstract val suiteFolders: SetProperty<String>

    /** The module directory, which every listed path is relative to. */
    @get:Internal
    abstract val moduleDirectory: DirectoryProperty

    /** ktlint's tasks that read the screenshot-test sources. */
    @get:Internal
    abstract val ktlintTasks: SetProperty<String>

    /** The files [ktlintTasks] read. */
    @get:Internal
    abstract val ktlintSources: ConfigurableFileCollection

    /** detekt's tasks that read the screenshot-test sources. */
    @get:Internal
    abstract val detektTasks: SetProperty<String>

    /** The files [detektTasks] read. */
    @get:Internal
    abstract val detektSources: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val moduleDir = moduleDirectory.get().asFile
        val folders = suiteFolders.get() + DEFAULT_SCREENSHOT_TEST_FOLDER
        val kotlinFiles = folders
            .map(moduleDir::resolve)
            .flatMap { folder -> folder.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .map { it.relativeTo(moduleDir).invariantSeparatorsPath }
            .toSet()
        val reads = listOf(
            LintToolReads("ktlint", ktlintTasks.get(), ktlintSources.relativeTo(moduleDir)),
            LintToolReads("detekt", detektTasks.get(), detektSources.relativeTo(moduleDir)),
        )
        val gaps = screenshotTestLintGaps(suiteFolders.get(), kotlinFiles, reads)
        if (gaps.isNotEmpty()) {
            throw GradleException(
                "Screenshot-test sources of ${modulePath.get()} are not all linted:\n" +
                    gaps.joinToString("\n") { "- $it" } + "\n" + WHAT_TO_DO,
            )
        }
        if (kotlinFiles.isEmpty()) {
            logger.info("{} has no screenshot-test Kotlin", modulePath.get())
        } else {
            logger.info("{}: ktlint and detekt read all {} screenshot-test Kotlin files", modulePath.get(), kotlinFiles.size)
        }
    }

    private fun ConfigurableFileCollection.relativeTo(moduleDir: File): Set<String> =
        files.mapTo(mutableSetOf()) { it.relativeTo(moduleDir).invariantSeparatorsPath }

    internal companion object {
        /** Where AGP's default screenshot suite keeps its sources, checked even when no suite is declared. */
        const val DEFAULT_SCREENSHOT_TEST_FOLDER = "src/screenshotTest"

        /** Appended to every failure: the ways a file goes unread, and the fix for each. */
        const val WHAT_TO_DO =
            "To fix: screenshot-test Kotlin belongs in src/<suite>/kotlin (src/screenshotTest/kotlin), " +
                "in a module that applies openhikes.android.screenshot; move a file that is elsewhere. " +
                "If the files already are there, the wiring in LintConventionPlugin.lintTestSuiteSources " +
                "(build-logic) no longer reaches them, usually after an AGP, ktlint or detekt update; " +
                "its KDoc says what each tool needs."
    }
}
