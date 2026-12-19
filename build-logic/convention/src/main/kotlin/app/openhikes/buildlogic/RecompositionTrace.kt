package app.openhikes.buildlogic

import java.io.File
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register

/**
 * `-Popenhikes.recompositionTrace` turns the recomposition trace on for the unit tests of a build;
 * given a value, it is the folder the trace goes to instead of `build/recomposition-trace`.
 */
private const val TRACE_PROPERTY = "openhikes.recompositionTrace"

/**
 * `-Popenhikes.recompositionTrace.baseline=<recompositions.tsv>[,<another>]` compares the report
 * against earlier runs: one file each, separated by commas.
 */
private const val BASELINE_PROPERTY = "openhikes.recompositionTrace.baseline"

/** What `RecompositionTraceRecorder` in `:core:testing-android` reads in the test JVM. */
private const val DIRECTORY_SYSTEM_PROPERTY = "openhikes.recompositionTrace.dir"
private const val REPORT_PROJECT = ":core:testing"
private const val PREPARE_TASK = "recompositionTracePrepare"
private const val REPORT_TASK = "recompositionTraceReport"
private const val REPORT_MAIN = "app.openhikes.core.testing.recomposition.RecompositionTraceReportMainKt"

private fun Project.recompositionTraceDirectory(): File {
    val named = providers.gradleProperty(TRACE_PROPERTY).orNull.orEmpty()
    if (named.isNotBlank()) return rootDir.resolve(named)
    return rootProject.layout.buildDirectory.dir("recomposition-trace").get().asFile
}

/**
 * With the trace asked for, makes a unit-test task record it: the tests always run, since a
 * cached or up-to-date result would record nothing, and the report is written once they are done,
 * pass or fail. Without it the task is left exactly as it was.
 */
internal fun Project.configureRecompositionTrace(test: Test) {
    if (!providers.gradleProperty(TRACE_PROPERTY).isPresent) return
    test.systemProperty(DIRECTORY_SYSTEM_PROPERTY, recompositionTraceDirectory().resolve("raw").absolutePath)
    test.outputs.upToDateWhen { false }
    test.outputs.cacheIf { false }
    test.dependsOn("$REPORT_PROJECT:$PREPARE_TASK")
    test.finalizedBy("$REPORT_PROJECT:$REPORT_TASK")
}

/**
 * Gives `:core:testing`, which holds the report's code, the tasks that clear the last trace and
 * write the report. `recompositionTraceReport` can also be run by itself to report a trace again,
 * for instance against a baseline.
 */
class RecompositionTraceConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            val directory = recompositionTraceDirectory()
            // Resolved out here: inside the task's block, `extensions` would be the task's own.
            val sourceSets = extensions.getByType<SourceSetContainer>()
            val prepare = tasks.register<Delete>(PREPARE_TASK) {
                description = "Clears the raw recomposition trace of the last run."
                delete(directory.resolve("raw"))
            }
            tasks.register<JavaExec>(REPORT_TASK) {
                group = "verification"
                description = "Writes report.md and recompositions.tsv from a recomposition trace."
                classpath = sourceSets.getByName("main").runtimeClasspath
                mainClass.set(REPORT_MAIN)
                args("--trace", directory.absolutePath)
                val baselines = providers.gradleProperty(BASELINE_PROPERTY).orNull.orEmpty()
                    .split(',').filter(String::isNotBlank)
                if (baselines.isNotEmpty()) {
                    args("--baseline", baselines.joinToString(",") { rootDir.resolve(it.trim()).absolutePath })
                }
                mustRunAfter(prepare)
            }
        }
    }
}
