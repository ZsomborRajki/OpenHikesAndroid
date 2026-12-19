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
        versionCode = 1
        versionName = "0.1.0"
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
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(projects.core.testing)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    // The tile renderer a watch draws tiles with, for the unit test that inflates the tile and reads
    // back what TalkBack is given (PhoneRecordingTileTalkBackTest; unit tests run on debug only). A
    // debug dependency, as a test one cannot be: a unit test of an app module sees only the
    // resources of the app's own dependencies, and the renderer does not inflate without its own.
    // Nothing in the app uses it, and the release build never has it.
    debugImplementation(libs.androidx.wear.tiles.renderer)
}
