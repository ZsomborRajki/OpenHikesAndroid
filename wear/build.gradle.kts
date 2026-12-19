plugins {
    id("openhikes.android.wear.application")
    id("openhikes.hilt")
    id("openhikes.lint")
    id("openhikes.android.screenshot")
}

// The languages the apps ship, the one list of them (TranslationCatalogTest holds every module's
// strings to it).
val localesConfig: File = rootProject.file("app/src/main/res/xml/locales_config.xml")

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

    // The APK carries the shipped languages' resources and no others. The libraries bring about
    // eighty, and Android picks a language from a watch's list by the resources the APK has: with
    // Japanese in it, a watch set to Japanese, then German, takes the app's words from the default,
    // English, where German is shipped and listed. Filtered, it takes German, for every word and
    // figure (WatchLanguageTest).
    androidResources {
        localeFilters += shippedLocaleFilters(localesConfig)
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
    // The tile renderer a watch draws tiles with, for the unit test that inflates the tile and reads
    // back what TalkBack is given (PhoneRecordingTileTalkBackTest; unit tests run on debug only). A
    // debug dependency, as a test one cannot be: a unit test of an app module sees only the
    // resources of the app's own dependencies, and the renderer does not inflate without its own.
    // Nothing in the app uses it, and the release build never has it. The debug APK gains with it
    // Guava, androidx.wear:wear and a few older support libraries, and one line in its manifest
    // (`uses-library com.google.android.wearable`, not required), which release does not have.
    debugImplementation(libs.androidx.wear.tiles.renderer)
}

// WatchLanguageTest reads the locales the app declares, so a locale added there runs it again rather
// than passing from the build cache.
tasks.withType<Test>().configureEach {
    inputs.file(localesConfig)
        .withPropertyName("localesConfig")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

/**
 * The resource qualifiers of the locales [config] (a `locales_config.xml`) lists, `pt-BR` as
 * `pt-rBR`, so that a language added there is packaged without a second list to keep in step.
 */
fun shippedLocaleFilters(config: File): List<String> = Regex("""<locale\s+android:name="([^"]+)"""")
    .findAll(config.readText())
    .map { match ->
        val (language, region) = match.groupValues[1].split('-').let { it.first() to it.getOrNull(1) }
        if (region == null) language else "$language-r$region"
    }
    .toList()
    .also { check(it.isNotEmpty()) { "$config lists no locale" } }
