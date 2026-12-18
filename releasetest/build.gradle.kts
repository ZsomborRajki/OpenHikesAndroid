plugins {
    id("openhikes.android.test")
    id("openhikes.lint")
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
}

androidComponents {
    beforeVariants { variant ->
        variant.enable = variant.buildType == "benchmarkRelease"
    }
}

dependencies {
    // Test tags only: they are compile-time constants, so none of :core:ui ships in the test APK.
    compileOnly(projects.core.ui)

    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.junit4)
    implementation(libs.truth)
}
