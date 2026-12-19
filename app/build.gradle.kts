import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuildConfigField
import com.android.build.api.variant.ResValue
import java.util.Properties

plugins {
    id("openhikes.android.application.compose")
    id("openhikes.android.screenshot")
    id("openhikes.hilt")
    id("openhikes.lint")
    // benchmarkRelease alone trusts the release journey's per-build test certificate.
    id("openhikes.release.journey")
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
 *   `bundleRelease` (and `clean`), named in full. Any other run, including assembleRelease, every
 *   test task and the release-like benchmark build, gets empty keys whatever the environment holds.
 *   Asking for the bundle together with anything else fails, so tests never run against a keyed build.
 *   `:wear:bundleRelease` names the watch's bundle alone, which has no map, so it needs no keys.
 * - A release bundle without both keys can never be made: asking for it without them fails, and
 *   `VerifyPlayBundleKeysTask` stands between the bundle and everything that takes it, failing a
 *   bundle built any other way (an abbreviation such as `bR`, or a task that depends on the bundle,
 *   such as a Play publishing plugin's upload). Subscribers never pay for maps a build cannot draw.
 * - On CI (`CI` set), the bundle reads the `STADIA_API_KEY` / `THUNDERFOREST_API_KEY` Gradle
 *   property or environment variable only; files in the checkout never override the secret. It must
 *   run with `--no-build-cache`, so no output carrying the keys lands in a cache another job restores.
 * - On a developer's machine, the bundle reads the same names from `secrets.properties` /
 *   `local.properties` first, for testing a local Play build with their own keys.
 * - Debug builds read only those local files, never the environment or Gradle properties, so a
 *   CI that exported the secrets still runs every test keyless.
 *
 * Nothing here prints a key; a build without keys compiles, runs, and draws the free maps.
 */
val requestedTaskPaths = gradle.startParameter.taskNames
val requestedTasks = requestedTaskPaths.map { it.substringAfterLast(':') }
// A bare `bundleRelease` runs in every module that has one, this one included; a path names one module.
val buildsPlayBundle = requestedTaskPaths.any {
    it == "bundleRelease" || it.removePrefix(":") == "${path.removePrefix(":")}:bundleRelease"
}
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

val playBundleKeyNames = listOf("STADIA_API_KEY", "THUNDERFOREST_API_KEY")
val playBundleKeys = playBundleKeyNames.associateWith(::readPlayBundleMapProviderKey)
if (buildsPlayBundle) {
    val missing = playBundleKeys.filterValues { it.isEmpty() }.keys
    check(missing.isEmpty()) {
        "The Play bundle sells OpenHikes Pro's billed maps, but this build has no ${missing.joinToString()}. " +
            "Set them as CI secrets (or in secrets.properties locally); a bundle without them is never built."
    }
    check(!runsOnCi || !gradle.startParameter.isBuildCacheEnabled) {
        "On CI the Play bundle carries the map provider keys: build it with --no-build-cache, " +
            "so nothing carrying them is stored in a cache another job can restore."
    }
}

/**
 * Takes the release bundle on its way to everything that uses it (`bundleRelease`, a Play
 * publishing task), and fails unless this run injected the map provider keys: a release bundle is
 * only ever made by `bundleRelease` asked for on its own, with both keys. Any other way of building
 * it (an abbreviated task name, a task that depends on the bundle) would ship it keyless.
 */
@DisableCachingByDefault(because = "It checks how this run was asked for, and only copies the bundle")
abstract class VerifyPlayBundleKeysTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bundle: RegularFileProperty

    @get:OutputFile
    abstract val verifiedBundle: RegularFileProperty

    @get:Input
    abstract val carriesMapProviderKeys: Property<Boolean>

    @TaskAction
    fun verify() {
        if (!carriesMapProviderKeys.get()) {
            throw GradleException(
                "This release bundle carries no map provider keys: it was not built by " +
                    "./gradlew :app:bundleRelease on its own. Build it that way (with the keys), " +
                    "then upload the file it writes in a separate step."
            )
        }
        bundle.get().asFile.copyTo(verifiedBundle.get().asFile, overwrite = true)
    }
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
        // Version name and code come from the release tag and run number (build-logic's ReleaseVersions).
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
        // The release build exactly as R8 and resource shrinking leave it, signed with the debug
        // key so a managed device can install it; :releasetest drives it. Release takes the upload
        // key only when the release workflow provides one (build-logic's UploadSigning), and this
        // build type keeps the debug key whatever release gets. The name is the one the AndroidX
        // Baseline Profile plugin gives this build type, so that plugin adopts it rather than
        // adding a second one.
        create("benchmarkRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    // The release-only stubs (no launch test hooks) belong in the release-like build too.
    sourceSets.named("benchmarkRelease") {
        kotlin.directories += "src/release/kotlin"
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
        for ((key, value) in playBundleKeys) {
            variant.buildConfigFields?.put(key, BuildConfigField("String", value.asBuildConfigString(), null))
        }
        val verify = tasks.register<VerifyPlayBundleKeysTask>("verifyReleasePlayBundleKeys") {
            carriesMapProviderKeys.set(buildsPlayBundle)
        }
        variant.artifacts.use(verify)
            .wiredWithFiles(VerifyPlayBundleKeysTask::bundle, VerifyPlayBundleKeysTask::verifiedBundle)
            .toTransform(SingleArtifact.BUNDLE)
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
    // A journey that stands its own library in for the app's builds the Room databases itself.
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
    androidTestImplementation(projects.core.testingAndroid)
}
