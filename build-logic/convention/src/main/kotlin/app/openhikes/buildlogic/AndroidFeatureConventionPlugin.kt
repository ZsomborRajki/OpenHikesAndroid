package app.openhikes.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            with(pluginManager) {
                apply("openhikes.android.library.compose")
                apply("openhikes.hilt")
                apply("openhikes.lint")
                apply("org.jetbrains.kotlin.plugin.serialization")
            }

            dependencies {
                add("implementation", project(":core:designsystem"))
                add("implementation", project(":core:ui"))
                add("implementation", project(":core:model"))

                add("implementation", libs.findLibrary("androidx-activity-compose").get())
                add("implementation", libs.findLibrary("androidx-lifecycle-runtime-compose").get())
                add("implementation", libs.findLibrary("androidx-lifecycle-viewmodel-compose").get())
                add("implementation", libs.findLibrary("androidx-hilt-lifecycle-viewmodel-compose").get())
                add("implementation", libs.findLibrary("androidx-navigation3-runtime").get())
                add("implementation", libs.findLibrary("kotlinx-coroutines-android").get())
                add("implementation", libs.findLibrary("kotlinx-serialization-json").get())

                add("testImplementation", project(":core:testing"))
                add("testImplementation", project(":core:testing-android"))
                // The app's NavDisplay is the shell's, in :app. Features only build one of their own in tests.
                add("testImplementation", libs.findLibrary("androidx-lifecycle-viewmodel-navigation3").get())
                add("testImplementation", libs.findLibrary("androidx-navigation3-ui").get())
                add("testImplementation", libs.findLibrary("robolectric").get())
                add("androidTestImplementation", project(":core:testing"))
                add("androidTestImplementation", project(":core:testing-android"))
            }
        }
    }
}
