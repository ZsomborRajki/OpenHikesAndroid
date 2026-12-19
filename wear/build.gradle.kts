plugins {
    id("openhikes.android.wear.application")
    id("openhikes.hilt")
    id("openhikes.lint")
    id("openhikes.android.screenshot")
}

android {
    namespace = "app.openhikes.wear"

    defaultConfig {
        // The Data Layer only connects apps that share a package name and signing key.
        applicationId = "app.openhikes"
        // Version name and code come from the release tag and run number (build-logic's ReleaseVersions).
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    // The tile is ProtoLayout, not Compose: the screenshot engine renders its tile previews through
    // the tiles tooling, which only the screenshot suite needs.
    @Suppress("UnstableApiUsage")
    testOptions {
        screenshotTests.named("screenshotTest") {
            dependencies {
                implementation.add(libs.androidx.wear.tiles.tooling.preview)
                implementation.add(libs.androidx.wear.tiles.tooling)
            }
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.wearable)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.wear.ongoing)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.protolayout.expression)
    implementation(libs.androidx.wear.protolayout.material3)
    implementation(libs.androidx.wear.tiles)
    // The bounded background retry of a walk the phone has not stored yet (WatchWalkBackgroundRetry).
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(projects.core.testing)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
}
