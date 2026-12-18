package app.openhikes.buildlogic

import com.android.build.api.dsl.TestExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * A test-only module (`com.android.test`) that drives an installed app from outside it, the way a
 * hiker would, on the same managed devices as every other module.
 *
 * Its APK instruments itself rather than the app, so a test can stop the app's process and start
 * it again (the app keeps no test hooks, and a relaunch must not end the test), and so the app
 * under test can be a minified build: nothing in the test APK links against the app's classes.
 * It runs no Test Orchestrator: clearing package data would clear the test APK's, not the app's.
 */
class AndroidTestConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.test")

            extensions.configure<TestExtension> {
                configureKotlinAndroid(this)
                defaultConfig.targetSdk = libs.findVersion("targetSdk").get().requiredVersion.toInt()
                defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                experimentalProperties["android.experimental.self-instrumenting"] = true
                defineManagedDevices(this)
            }
        }
    }
}
