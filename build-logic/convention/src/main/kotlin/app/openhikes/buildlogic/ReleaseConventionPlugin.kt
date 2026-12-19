package app.openhikes.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Applied to the root project: registers `releaseVersions`, which writes the version name and
 * both version codes this build was asked for ([ReleaseVersions]) to `build/release/versions.json`.
 *
 * The release workflow runs it first, so a malformed tag stops the run before anything builds,
 * and its bundle check compares each bundle's manifest against this file.
 */
class ReleaseConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            val version = requestedReleaseVersion()
            tasks.register("releaseVersions", WriteReleaseVersionsTask::class.java) {
                group = "release"
                description = "Writes the version name and the phone's and watch's version codes this build was asked for."
                versionName.set(version.name)
                phoneVersionCode.set(version.phoneVersionCode)
                watchVersionCode.set(version.watchVersionCode)
                output.set(layout.buildDirectory.file("release/versions.json"))
            }
        }
    }
}

@DisableCachingByDefault(because = "Writes three numbers; nothing to gain from a cache")
abstract class WriteReleaseVersionsTask : DefaultTask() {
    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val phoneVersionCode: Property<Int>

    @get:Input
    abstract val watchVersionCode: Property<Int>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun write() {
        // The name is checked against a pattern of digits, dots, hyphens and lower-case letters
        // (ReleaseVersions), so it needs no JSON escaping.
        val json = """
            |{
            |  "versionName": "${versionName.get()}",
            |  "phoneVersionCode": ${phoneVersionCode.get()},
            |  "watchVersionCode": ${watchVersionCode.get()}
            |}
            |
        """.trimMargin()
        output.get().asFile.apply { parentFile.mkdirs() }.writeText(json)
        logger.lifecycle(
            "Version ${versionName.get()}: phone ${phoneVersionCode.get()}, watch ${watchVersionCode.get()}"
        )
    }
}
