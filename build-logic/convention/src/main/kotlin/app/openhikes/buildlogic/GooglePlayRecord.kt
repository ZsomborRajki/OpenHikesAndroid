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
import org.gradle.kotlin.dsl.withType
import org.gradle.process.CommandLineArgumentProvider

/**
 * Gives an application module's unit tests the two files its `GooglePlayRecordTest` compares: the
 * manifest Google Play reads (the release variant's merged manifest, every library's entries
 * included) and `docs/google-play.md`, the record of what the Play Console is told. Both are task
 * inputs, so the test reruns when either changes, and the release manifest is merged first.
 */
internal fun Project.configureGooglePlayRecordTests() {
    val androidComponents = extensions.getByType<ApplicationAndroidComponentsExtension>()
    val record = layout.settingsDirectory.file("docs/google-play.md")
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        tasks.withType<Test>().configureEach {
            if (name.endsWith("UnitTest")) {
                jvmArgumentProviders.add(GooglePlayRecordFiles(manifest, record))
            }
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
