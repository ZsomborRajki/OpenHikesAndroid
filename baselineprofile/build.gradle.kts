plugins {
    id("openhikes.android.test")
    id("openhikes.lint")
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "app.openhikes.baselineprofile"
    targetProjectPath = ":app"

    // The steps that drive the app, and what they read of it, are the minified release journey's:
    // see releasetest/build.gradle.kts.
    sourceSets.named("main") {
        kotlin.directories += "../releasetest/src/appContract/kotlin"
        kotlin.directories += "../releasetest/src/journeyRules/kotlin"
        kotlin.directories += "../releasetest/src/device/kotlin"
    }
}

// The plugin gives this module the two builds of :app it drives: nonMinifiedRelease, which
// BaselineProfileGenerator records the profile from, and benchmarkRelease, which FirstMinutesBenchmark
// measures.
baselineProfile {
    managedDevices += "pixelPhoneApi36"
    useConnectedDevices = false
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.junit4)

    // UiAutomator asks for an older kotlinx-coroutines; keep the catalog's one version.
    constraints {
        implementation(libs.kotlinx.coroutines.core)
    }
}
