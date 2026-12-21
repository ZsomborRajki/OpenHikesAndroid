package app.openhikes.buildlogic

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * Applies the Compose compiler, told which types of modules it does not compile are stable.
 *
 * The plugin hands the compiler the file's path and does not watch what is in it: without the
 * input below, an edit leaves every module up to date, and the build cache serves the old classes.
 */
internal fun Project.configureComposeCompiler() {
    pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
    val stability = rootProject.layout.projectDirectory.file("config/compose/stability.conf")
    extensions.configure<ComposeCompilerGradlePluginExtension> {
        stabilityConfigurationFiles.add(stability)
    }
    tasks.withType<KotlinCompile>().configureEach {
        inputs.file(stability).withPropertyName("composeStability").withPathSensitivity(PathSensitivity.NONE)
    }
}

internal fun Project.configureAndroidCompose(commonExtension: CommonExtension) {
    configureComposeCompiler()

    commonExtension.buildFeatures.compose = true

    val bom = libs.findLibrary("androidx-compose-bom").get()
    dependencies {
        add("implementation", platform(bom))
        add("androidTestImplementation", platform(bom))
        add("testImplementation", platform(bom))
        add("implementation", libs.findLibrary("androidx-compose-ui").get())
        add("implementation", libs.findLibrary("androidx-compose-ui-tooling-preview").get())
        add("implementation", libs.findLibrary("androidx-compose-material3").get())
        add("debugImplementation", libs.findLibrary("androidx-compose-ui-tooling").get())
        add("debugImplementation", libs.findLibrary("androidx-compose-ui-test-manifest").get())
    }
}
