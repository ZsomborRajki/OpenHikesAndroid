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

    // The journeys' own copies of the app's test tags and map look: no class of the app's may be
    // on this APK's classpath. :core:map's unit tests compile the same folder and check each copy.
    sourceSets.named("main") {
        kotlin.directories += "src/appContract/kotlin"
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
