import com.android.build.api.variant.BuildConfigField
import com.android.build.api.variant.ResValue
import java.util.Properties

plugins {
    id("openhikes.android.application.compose")
    id("openhikes.android.screenshot")
    id("openhikes.hilt")
    id("openhikes.lint")
    alias(libs.plugins.kotlin.serialization)
}

fun readLocalSecret(key: String): String {
    val candidates = listOf(rootProject.file("secrets.properties"), rootProject.file("local.properties"))
    for (file in candidates) {
        if (!file.isFile) continue
        val props = Properties()
        file.inputStream().use { props.load(it) }
        val value = props.getProperty(key)?.trim()
        if (!value.isNullOrEmpty()) return value
    }
    return ""
}

/*
 * The Stadia and Thunderforest keys (OpenHikes Pro's billed maps), by the owner's decision on
 * issue #95: they reach the Google Play build from CI secrets and ship in it, as on iOS.
 *
 * - Only the build that makes the Play bundle carries them: a Gradle run whose only tasks are
 *   `bundleRelease` (and `clean`). Any other run, including assembleRelease, every test task and
 *   the release-like benchmark build, gets empty keys whatever the environment holds. Asking for
 *   the bundle together with anything else fails, so tests can never run against a keyed build.
 * - On CI (`CI` set), the bundle reads the `STADIA_API_KEY` / `THUNDERFOREST_API_KEY` Gradle
 *   property or environment variable only; files in the checkout never override the secret.
 * - On a developer's machine, the bundle reads the same names from `secrets.properties` /
 *   `local.properties` first, for testing a local Play build with their own keys.
 * - Debug builds read only those local files, never the environment or Gradle properties, so a
 *   CI that exported the secrets still runs every test keyless.
 *
 * Nothing here prints a key; a build without keys compiles, runs, and draws the free maps.
 */
val requestedTasks = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
val buildsPlayBundle = "bundleRelease" in requestedTasks
check(!buildsPlayBundle || requestedTasks.all { it == "bundleRelease" || it == "clean" }) {
    "The Play bundle carries the map provider keys, so build it on its own: ./gradlew :app:bundleRelease"
}
val runsOnCi = providers.environmentVariable("CI").isPresent

fun readPlayBundleMapProviderKey(key: String): String {
    if (!buildsPlayBundle) return ""
    val fromCi = providers.gradleProperty(key).orNull?.trim().orEmpty()
        .ifEmpty { providers.environmentVariable(key).orNull?.trim().orEmpty() }
    return if (runsOnCi) fromCi else readLocalSecret(key).ifEmpty { fromCi }
}

fun String.asBuildConfigString(): String {
    val escaped = replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

android {
    namespace = "app.openhikes"

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    defaultConfig {
        applicationId = "app.openhikes"
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "app.openhikes.core.testing.android.OpenHikesTestRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // Only a developer's own gitignored keys, so CI's tests run keyless whatever it exports.
            buildConfigField("String", "STADIA_API_KEY", readLocalSecret("STADIA_API_KEY").asBuildConfigString())
            buildConfigField(
                "String",
                "THUNDERFOREST_API_KEY",
                readLocalSecret("THUNDERFOREST_API_KEY").asBuildConfigString()
            )
        }
        release {
            // Empty here, so a build type copied from release starts keyless; the release variant
            // alone gets the Play bundle's keys below.
            buildConfigField("String", "STADIA_API_KEY", "\"\"")
            buildConfigField("String", "THUNDERFOREST_API_KEY", "\"\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    bundle {
        language {
            // Spoken cues can switch to a fallback voice dialect (for example pt-BR vs pt-PT), so keep all catalogs.
            enableSplit = false
        }
    }
}

androidComponents {
    // The Play bundle's keys go to the release variant alone (see readPlayBundleMapProviderKey).
    onVariants(selector().withBuildType("release")) { variant ->
        for (key in listOf("STADIA_API_KEY", "THUNDERFOREST_API_KEY")) {
            variant.buildConfigFields?.put(
                key,
                BuildConfigField("String", readPlayBundleMapProviderKey(key).asBuildConfigString(), null)
            )
        }
    }
    // Static launcher shortcuts name their target package, which differs between debug and release.
    onVariants { variant ->
        variant.resValues.put(
            variant.makeResValueKey("string", "shortcut_target_package"),
            variant.applicationId.map { ResValue(it, "Package the static launcher shortcuts open") }
        )
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.ui)
    implementation(projects.core.data)
    implementation(projects.core.database)
    implementation(projects.core.location)
    implementation(projects.core.map)
    implementation(projects.core.network)
    implementation(projects.core.wearable)
    implementation(projects.feature.community)
    implementation(projects.feature.hikes)
    implementation(projects.feature.map)
    implementation(projects.feature.offlinemaps)
    implementation(projects.feature.photos)
    implementation(projects.feature.places)
    implementation(projects.feature.recording)
    implementation(projects.feature.routeedit)
    implementation(projects.feature.settings)
    implementation(projects.feature.trailmaker)
    implementation(projects.feature.walks)
    implementation(projects.feature.weather)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.layout)
    implementation(libs.androidx.compose.material3.adaptive.navigation3)
    implementation(libs.androidx.window.core)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.play.review)
    implementation(libs.play.billing.ktx)
    ksp(libs.androidx.hilt.compiler)

    testImplementation(projects.core.testing)
    testImplementation(projects.core.testingAndroid)
    testImplementation(libs.androidx.glance.testing)
    testImplementation(libs.androidx.glance.appwidget.testing)
    testImplementation(libs.robolectric)
    androidTestImplementation(projects.core.testingAndroid)
}
