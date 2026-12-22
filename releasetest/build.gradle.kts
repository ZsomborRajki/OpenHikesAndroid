plugins {
    id("openhikes.android.test")
    id("openhikes.lint")
    // The closed network's server key and chain, made for each build with the anchor only the
    // app's benchmarkRelease trusts.
    id("openhikes.release.journey")
}

android {
    namespace = "app.openhikes.releasetest"
    targetProjectPath = ":app"

    buildTypes {
        // Matches :app's release-like build type, the only one these journeys drive.
        create("benchmarkRelease") {
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    // The journeys' own copies of the app's test tags and map look (no class of the app's may be
    // on this APK's classpath), and the decisions they make that need no device, in plain Kotlin.
    // This module runs no unit tests, so :core:map's compile both folders: they check each copy
    // and test the decisions. src/device holds the steps that drive the app, which
    // :baselineprofile compiles too.
    sourceSets.named("main") {
        kotlin.directories += "src/appContract/kotlin"
        kotlin.directories += "src/journeyRules/kotlin"
        kotlin.directories += "src/device/kotlin"
    }
}

androidComponents {
    beforeVariants { variant ->
        variant.enable = variant.buildType == "benchmarkRelease"
    }
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.junit4)
    implementation(libs.truth)

    // UiAutomator asks for an older kotlinx-coroutines; keep the catalog's one version.
    constraints {
        implementation(libs.kotlinx.coroutines.core)
    }
}
