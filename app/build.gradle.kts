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

/**
 * A value the build reads from outside the repository: a Gradle property (`-P` or
 * `~/.gradle/gradle.properties`), then an environment variable, then the gitignored
 * `secrets.properties` / `local.properties`. Empty when none sets it.
 */
fun readBuildSecret(key: String): String = providers.gradleProperty(key).orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: providers.environmentVariable(key).orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: readLocalSecret(key)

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
        // Hikes other hikers published, read from the iOS app's public CloudKit database. The token
        // is a read-only CloudKit Web Services API token, the kind Apple makes for clients that
        // ship it; with no token, or no report address, the app lists the curated trails alone.
        buildConfigField("String", "CLOUDKIT_API_TOKEN", readBuildSecret("CLOUDKIT_API_TOKEN").asBuildConfigString())
        buildConfigField(
            "String",
            "CLOUDKIT_ENVIRONMENT",
            readBuildSecret("CLOUDKIT_ENVIRONMENT").ifEmpty { "production" }.asBuildConfigString()
        )
        buildConfigField(
            "String",
            "COMMUNITY_REPORT_ADDRESS",
            readBuildSecret("COMMUNITY_REPORT_ADDRESS").asBuildConfigString()
        )
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("String", "STADIA_API_KEY", readLocalSecret("STADIA_API_KEY").asBuildConfigString())
            buildConfigField(
                "String",
                "THUNDERFOREST_API_KEY",
                readLocalSecret("THUNDERFOREST_API_KEY").asBuildConfigString()
            )
        }
        release {
            // Distributed APKs never embed private local developer map keys.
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

// Static launcher shortcuts name their target package, which differs between debug and release.
androidComponents {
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
    ksp(libs.androidx.hilt.compiler)

    testImplementation(projects.core.testing)
    testImplementation(projects.core.testingAndroid)
    testImplementation(libs.androidx.glance.testing)
    testImplementation(libs.androidx.glance.appwidget.testing)
    testImplementation(libs.robolectric)
    androidTestImplementation(projects.core.testingAndroid)
}
