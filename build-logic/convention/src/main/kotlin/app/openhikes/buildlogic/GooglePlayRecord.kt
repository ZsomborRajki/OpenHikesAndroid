package app.openhikes.buildlogic

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.process.CommandLineArgumentProvider

/** The task that runs an application module's `GooglePlayRecordTest`, and nothing else. */
internal const val GOOGLE_PLAY_RECORD_TASK = "testGooglePlayRecord"

private const val GOOGLE_PLAY_RECORD_TEST = "*.GooglePlayRecordTest"

/**
 * Runs an application module's `GooglePlayRecordTest` in a test task of its own,
 * [GOOGLE_PLAY_RECORD_TASK], with the two files it compares as that task's inputs: the manifest
 * Google Play reads (the release variant's merged manifest, every library's entries included) and
 * `docs/google-play.md`, the record of what the Play Console is told.
 *
 * Only that task reads them. Every unit-test task of the module leaves the class out and depends on
 * the task instead, so `testDebugUnitTest` still runs the check, but an edit to the record, which
 * is mostly listing text, never touches the unit-test tasks' inputs and costs them no cache hit
 * (`:app`'s Robolectric journeys take a quarter of an hour on CI). The task borrows the debug unit
 * tests' compiled classes and classpath, which the record does not change either.
 */
internal fun Project.configureGooglePlayRecordTests() {
    val androidComponents = extensions.getByType<ApplicationAndroidComponentsExtension>()
    val record = layout.settingsDirectory.file("docs/google-play.md")
    val recordTest = tasks.register<Test>(GOOGLE_PLAY_RECORD_TASK) {
        group = "verification"
        description = "Checks docs/google-play.md's inventory against the release build's merged manifest."
        val debugUnitTest = tasks.named<Test>("testDebugUnitTest").get()
        testClassesDirs = debugUnitTest.testClassesDirs
        classpath = debugUnitTest.classpath
        useJUnit()
        filter.includeTestsMatching(GOOGLE_PLAY_RECORD_TEST)
    }
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        recordTest.configure {
            jvmArgumentProviders.add(GooglePlayRecordFiles(manifest, record))
        }
    }
    tasks.withType<Test>().configureEach {
        if (name.endsWith("UnitTest")) {
            filter.excludeTestsMatching(GOOGLE_PLAY_RECORD_TEST)
            dependsOn(recordTest)
        }
    }
}

/** The `-D` properties `PlayManifestInventory.releaseBuildDifferences` (`:core:testing`) reads. */
internal class GooglePlayRecordFiles(
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val releaseMergedManifest: Provider<RegularFile>,
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val record: RegularFile
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Dopenhikes.releaseMergedManifest=${releaseMergedManifest.get().asFile.absolutePath}",
        "-Dopenhikes.googlePlayRecord=${record.asFile.absolutePath}"
    )
}
