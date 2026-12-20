package app.openhikes.buildlogic

import com.android.build.api.dsl.TestExtension
import org.gradle.api.GradleException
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
 *
 * It runs on Gradle Managed Devices only. On a phone plugged in for `connectedCheck`, a journey
 * would install the app under its release ID (replacing a debug-signed install and its hikes, as
 * AGP uninstalls the tested APKs afterwards), turn location on, replace GPS for every app, and turn
 * the radios off. So the connected-device anchors leave this module out, and asking for one of its
 * connected-device runs by name fails before anything builds, unless [CONNECTED_DEVICES_PROPERTY]
 * is set to `true`.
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
                defineReleaseBoundaryManagedDevices(this)
            }

            if (providers.gradleProperty(CONNECTED_DEVICES_PROPERTY).orNull?.toBoolean() != true) {
                keepOffConnectedDevices()
            }
        }
    }

    private fun Project.keepOffConnectedDevices() {
        // AGP hangs each variant's connected run off these anchors while it creates the variants,
        // in an afterEvaluate it registered when it was applied; this one runs after it.
        afterEvaluate {
            tasks.named { name -> name in CONNECTED_ANCHORS }.configureEach {
                setDependsOn(emptyList<Any>())
            }
        }
        gradle.taskGraph.whenReady {
            val connectedRuns = allTasks.filter { task ->
                task.project == this@keepOffConnectedDevices &&
                    task.name !in CONNECTED_ANCHORS &&
                    CONNECTED_RUN.matches(task.name)
            }
            if (connectedRuns.isNotEmpty()) {
                throw GradleException(
                    "${connectedRuns.joinToString { it.path }} would run on a connected device. $path runs on " +
                        "Gradle Managed Devices only: on a phone it installs the app under its release ID " +
                        "(replacing a debug-signed install and its hikes), turns location on, replaces GPS for " +
                        "every app, and turns the radios off. Run " +
                        "$path:pixelPhoneApi36BenchmarkReleaseAndroidTest instead, or pass " +
                        "-P$CONNECTED_DEVICES_PROPERTY=true to run it on a connected device anyway."
                )
            }
        }
    }

    private companion object {
        const val CONNECTED_DEVICES_PROPERTY = "openhikes.releasetest.connectedDevices"
        val CONNECTED_ANCHORS = setOf("connectedCheck", "connectedAndroidTest")
        val CONNECTED_RUN = Regex("connected\\w*AndroidTest")
    }
}
