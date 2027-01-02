plugins {
    id("openhikes.android.library.compose")
    id("openhikes.hilt")
    id("openhikes.lint")
    id("openhikes.android.screenshot")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.openhikes.core.map"

    // The renderer's instrumented tests need no Hilt graph, and :core:testing-android, which
    // holds the shared runner, depends on this module.
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    @Suppress("UnstableApiUsage")
    testOptions {
        screenshotTests.named("screenshotTest") {
            dependencies {
                implementation.add(projects.core.testing)
            }
        }
    }

    // The release journey's copies of the app's tags and map look, which
    // ReleaseJourneyContractTest checks against the app's own, and the journey's device-free
    // decisions (ErrorDialogDecisionTest): :releasetest runs no unit tests of its own.
    sourceSets.named("test") {
        kotlin.directories += "../../releasetest/src/appContract/kotlin"
        kotlin.directories += "../../releasetest/src/journeyRules/kotlin"
    }
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.designsystem)
    implementation(projects.core.network)
    implementation(projects.core.ui)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.startup.runtime)
    implementation(libs.maplibre.compose)
    runtimeOnly(libs.maplibre.compose.runtime.vulkan.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(projects.core.location)
    testImplementation(projects.core.testing)
    testImplementation(libs.junit4)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.truth)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.runner)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.test.espresso.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
