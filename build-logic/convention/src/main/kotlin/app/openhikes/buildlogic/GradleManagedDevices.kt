package app.openhikes.buildlogic

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.ManagedVirtualDevice
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * Defines the managed devices for instrumented tests and runs each test in its
 * own process through the AndroidX Test Orchestrator.
 *
 * In one shared instrumentation process, app and MapLibre memory piled up
 * across journeys until a late test hit the 192 MB app heap limit, and that
 * single crash aborted every test after it.
 */
@Suppress("UnstableApiUsage")
internal fun Project.configureGradleManagedDevices(commonExtension: CommonExtension) {
    commonExtension.defaultConfig.testInstrumentationRunnerArguments["clearPackageData"] = "true"
    commonExtension.testOptions.execution = "ANDROIDX_TEST_ORCHESTRATOR"
    commonExtension.testOptions.managedDevices {
        val phone = localDevices.create("pixelPhoneApi36") {
            device = "Pixel 8"
            sdkVersion = 36
            systemImageSource = "google"
            pageAlignment = ManagedVirtualDevice.PageAlignment.FORCE_16KB_PAGES
        }
        val tablet = localDevices.create("pixelTabletApi36") {
            device = "Pixel Tablet"
            sdkVersion = 36
            systemImageSource = "google"
            pageAlignment = ManagedVirtualDevice.PageAlignment.FORCE_16KB_PAGES
        }
        groups.create("allDevices") {
            targetDevices.add(phone)
            targetDevices.add(tablet)
        }
    }
    dependencies {
        add("androidTestUtil", libs.findLibrary("androidx-test-orchestrator").get())
    }
}
