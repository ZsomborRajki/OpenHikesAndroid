import org.gradle.work.DisableCachingByDefault

plugins {
    id("openhikes.android.application.compose")
    id("openhikes.android.screenshot")
    id("openhikes.hilt")
    id("openhikes.lint")
    // benchmarkRelease alone trusts the release journey's per-build test certificate.
    id("openhikes.release.journey")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "app.openhikes"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "app.openhikes"
        // Version name and code come from the release tag and run number (build-logic's ReleaseVersions).
        testInstrumentationRunner = "app.openhikes.core.testing.android.OpenHikesTestRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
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
        // Baseline Profile plugin gives this build type, so that plugin adopts it, and makes it
        // profileable for :baselineprofile's benchmarks, rather than adding a second one.
        create("benchmarkRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            // compare.py must never target the release package for removal.
            providers.gradleProperty("openhikes.comparisonId").orNull?.let {
                applicationIdSuffix = ".comparison$it"
            }
            manifestPlaceholders["comparisonMajor"] =
                providers.gradleProperty("openhikes.comparisonMajor").getOrElse("0")
        }
        // The release build with R8 off, which the Baseline Profile plugin sees to:
        // :baselineprofile records the profile from it, under the names in the source. Declared
        // here only so that it, too, never takes the upload key.
        create("nonMinifiedRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    // The release-only stubs (no launch test hooks) belong in the release-like build too.
    sourceSets.named("benchmarkRelease") {
        kotlin.directories += "src/release/kotlin"
    }

    lint {
        // Reads the resources of every module together, so one that nothing uses any more fails the
        // build. A library's own lint cannot tell: it does not see the modules that use it.
        checkDependencies = true
    }

    bundle {
        language {
            // Spoken cues can switch to a fallback voice dialect (for example pt-BR vs pt-PT), so keep all catalogs.
            enableSplit = false
        }
    }
}

baselineProfile {
    // The profile is checked in under src/release/generated/baselineProfiles, and only
    // :app:generateReleaseBaselineProfile writes it (:baselineprofile): no build records one.
    // baselineprofile/compare.py builds the app once without it, for the numbers to beat.
    if (providers.gradleProperty("openhikes.withoutBaselineProfile").isPresent) {
        baselineProfileOutputDir = "generated/withoutBaselineProfiles"
    }
}

// TranslationCatalogTest reads the raw catalogs one or two directories below the root,
// including Wear, whose resources never enter the phone APK. BaselineProfileTest reads
// the checked-in release profile even when the tests run against debug.
tasks.withType<Test>().configureEach {
    if (name.endsWith("UnitTest")) {
        inputs.files(
            rootProject.fileTree(".") {
                exclude(".*/**")
                include("*/src/main/res/values*/strings.xml", "*/*/src/main/res/values*/strings.xml")
                include("app/src/main/AndroidManifest.xml", "app/src/main/res/xml/locales_config.xml")
            }
        ).withPropertyName("translationCatalogs")
            .withPathSensitivity(PathSensitivity.RELATIVE)
            .ignoreEmptyDirectories()
        inputs.file("src/release/generated/baselineProfiles/baseline-prof.txt")
            .withPropertyName("checkedInBaselineProfile")
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

androidComponents {
    // The Baseline Profile plugin points benchmarkRelease at release's manifest; put back its own,
    // which trusts the release journey's test certificate.
    finalizeDsl { extension ->
        extension.sourceSets.getByName("benchmarkRelease").manifest.srcFile("src/benchmarkRelease/AndroidManifest.xml")
    }
    onVariants { variant ->
        val name = variant.name.replaceFirstChar(Char::uppercaseChar)
        val target = tasks.register<GenerateShortcutTarget>("generate${name}ShortcutTarget") {
            applicationId.set(variant.applicationId)
        }
        checkNotNull(variant.sources.res).addGeneratedSourceDirectory(target, GenerateShortcutTarget::outputDirectory)
    }
}

// Android can take a string resource ID literally as the shortcut's targetPackage. AAPT expands
// a macro to the actual package at link time. AGP's resValue writes <item type="macro">, which
// its resource merger rejects, so emit the <macro> tag directly.
@DisableCachingByDefault(because = "Writes one small XML file")
abstract class GenerateShortcutTarget : DefaultTask() {
    @get:Input
    abstract val applicationId: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val output = outputDirectory.file("values/shortcut_target.xml").get().asFile
        output.parentFile.mkdirs()
        output.writeText(
            """<resources><macro name="shortcut_target_package">${applicationId.get()}</macro></resources>"""
        )
    }
}

dependencies {
    baselineProfile(projects.baselineprofile)

    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.ui)
    implementation(projects.core.data)
    implementation(projects.core.datastore)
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
    // A journey that stands its own library in for the app's builds the Room databases itself.
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
    androidTestImplementation(projects.core.testingAndroid)
}
